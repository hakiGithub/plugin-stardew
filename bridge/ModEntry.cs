using System;
using System.Net;
using System.Threading;
using System.Threading.Tasks;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace GamePlatform.StardewBridge;

/// <summary>
/// Mod entry point.
///
/// Lifecycle:
///   Entry              → read API_KEY; if empty, log an error and DO NOT start (fail closed).
///                        Otherwise wire GameThreadDispatcher, GameActions, PlatformEndpoints.
///   GameLaunched       → (re)start the HttpListener. Upstream also starts its API here
///                        (ApiService.OnGameLaunched), because the game's networking stack and
///                        SMAPI's event pipeline are fully up by then.
///   UpdateTicked       → publish the read-only snapshot (throttled to ~1 Hz wall clock).
///   SaveLoaded         → publish a snapshot immediately, so a status read right after a load
///                        never sees the pre-load state.
///   Dispose()          → stops the listener and disarms the dispatcher. SMAPI calls it when
///                        the mod is unloaded/reloaded; there is no "unloading" event.
///   ReturningToTitle   → stops the listener as well (nothing left to control).
///
/// Deliberately NOT referenced: JunimoServer.dll. See README "与上游版本绑定关系".
/// </summary>
public sealed class ModEntry : Mod
{
    private const string ApiKeyEnvVar = "API_KEY";

    /// <summary>
    /// Optional override for the listen prefix, e.g. <c>http://127.0.0.1:8081/</c>. Only loopback
    /// addresses are accepted; anything else is refused so a mis-set env var cannot expose the
    /// server to the network without the operator noticing.
    /// </summary>
    private const string ListenPrefixEnvVar = "BRIDGE_LISTEN_PREFIX";

    /// <summary>Minimum wall-clock gap between snapshot captures (per-tick work is not free).</summary>
    private static readonly TimeSpan SnapshotInterval = TimeSpan.FromSeconds(1);

    private GameThreadDispatcher? _dispatcher;
    private GameActions? _actions;
    private PlatformEndpoints? _endpoints;

    private HttpListener? _listener;
    private CancellationTokenSource? _listenerCts;

    private DateTime _lastSnapshotUtc = DateTime.MinValue;
    private bool _startAttempted;
    private bool _configurationRejected;

    public override void Entry(IModHelper helper)
    {
        var apiKey = Environment.GetEnvironmentVariable(ApiKeyEnvVar);

        if (string.IsNullOrWhiteSpace(apiKey))
        {
            // FAIL CLOSED. Upstream treats an empty key as "authentication disabled" and keeps
            // serving (Env.cs:110-116, ApiService.cs:1924-1928); for a platform bridge that would
            // mean an unauthenticated kick/ban/save/restore API on every deployment. We refuse to
            // listen instead. Log at Error because the operator must fix this, and never echo or
            // truncate the key value itself.
            _configurationRejected = true;
            Monitor.Log(
                $"Refusing to start: environment variable {ApiKeyEnvVar} is missing or empty. "
                    + "The bridge WILL NOT listen on " + ResolveListenPrefix() + ". "
                    + "Set a long random API_KEY and restart the server.",
                LogLevel.Error
            );
            return;
        }

        _dispatcher = new GameThreadDispatcher(helper, Monitor);
        _actions = new GameActions(helper, Monitor, _dispatcher);
        _endpoints = new PlatformEndpoints(_actions, Monitor, apiKey);

        _dispatcher.Start();

        helper.Events.GameLoop.GameLaunched += OnGameLaunched;
        helper.Events.GameLoop.SaveLoaded += OnSaveLoaded;
        helper.Events.GameLoop.UpdateTicked += OnUpdateTicked;
        helper.Events.GameLoop.ReturningToTitle += OnReturningToTitle;

        Monitor.Log(
            $"Loaded. Endpoints will bind to {ResolveListenPrefix()} on GameLaunched "
                + $"(bearer auth enforced; key length {apiKey.Trim().Length}).",
            LogLevel.Info
        );
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Listener lifecycle
    // ════════════════════════════════════════════════════════════════════════════════════════

    private void OnGameLaunched(object? sender, GameLaunchedEventArgs e)
    {
        if (_configurationRejected || _startAttempted)
        {
            return;
        }

        _startAttempted = true;
        StartListener();
    }

    private void StartListener()
    {
        var prefix = ResolveListenPrefix();

        if (!IsLoopbackPrefix(prefix))
        {
            _configurationRejected = true;
            Monitor.Log(
                $"Refusing to start: {ListenPrefixEnvVar}='{prefix}' is not a loopback prefix. "
                    + "Only http://127.0.0.1:<port>/ or http://localhost:<port>/ are allowed.",
                LogLevel.Error
            );
            return;
        }

        try
        {
            _listener = new HttpListener();
            _listener.Prefixes.Add(prefix);
            _listener.Start();

            _listenerCts = new CancellationTokenSource();
            var token = _listenerCts.Token;
            // Fire-and-forget: the loop owns its own cancellation and exits with the listener.
            _ = Task.Run(() => AcceptLoopAsync(_listener, token));

            Monitor.Log($"HTTP bridge listening on {prefix}", LogLevel.Info);
        }
        catch (HttpListenerException ex)
        {
            // Most common cause: another process owns the port (JunimoServer's API defaults to
            // 8080; the bridge must use a different one). Port conflicts are operator-fixable.
            Monitor.Log(
                $"Failed to bind {prefix}: {ex.Message} (error code {ex.ErrorCode}). "
                    + "Is the port already in use?",
                LogLevel.Error
            );
            StopListener();
        }
        catch (Exception ex)
        {
            Monitor.Log($"Failed to start HTTP bridge on {prefix}: {ex}", LogLevel.Error);
            StopListener();
        }
    }

    /// <summary>
    /// Accept loop. One <see cref="HandleAsync"/> task per connection so a slow request (a save
    /// can take a minute) never blocks the next one; the game-thread dispatcher is what actually
    /// serialises mutations.
    /// </summary>
    private async Task AcceptLoopAsync(HttpListener listener, CancellationToken token)
    {
        while (!token.IsCancellationRequested && listener.IsListening)
        {
            HttpListenerContext context;
            try
            {
                context = await listener.GetContextAsync().ConfigureAwait(false);
            }
            catch (HttpListenerException) when (token.IsCancellationRequested)
            {
                break; // Stop() closes the listener; that surfaces as an HttpListenerException.
            }
            catch (ObjectDisposedException)
            {
                break;
            }
            catch (InvalidOperationException)
            {
                break; // Listener stopped underneath us.
            }
            catch (Exception ex)
            {
                Monitor.Log($"[bridge] accept failed: {ex.Message}", LogLevel.Warn);
                continue;
            }

            // Fire and forget deliberately: the handler owns its own error handling and its
            // response.Close() in a finally block.
            _ = Task.Run(
                async () =>
                {
                    try
                    {
                        await _endpoints!.HandleAsync(context, token).ConfigureAwait(false);
                    }
                    catch (Exception ex)
                    {
                        Monitor.Log($"[bridge] unhandled handler failure: {ex}", LogLevel.Warn);
                        try
                        {
                            context.Response.StatusCode = 500;
                            context.Response.Close();
                        }
                        catch
                        {
                            // Peer gone.
                        }
                    }
                },
                CancellationToken.None
            );
        }
    }

    private void StopListener()
    {
        try
        {
            _listenerCts?.Cancel();
        }
        catch
        {
            // Already disposed.
        }

        try
        {
            if (_listener?.IsListening == true)
            {
                _listener.Stop();
            }
        }
        catch (ObjectDisposedException)
        {
            // Already stopped.
        }

        try
        {
            _listener?.Close();
        }
        catch
        {
            // Already closed.
        }

        _listener = null;

        try
        {
            _listenerCts?.Dispose();
        }
        catch
        {
            // Already disposed.
        }

        _listenerCts = null;
    }

    private static string ResolveListenPrefix()
    {
        var configured = Environment.GetEnvironmentVariable(ListenPrefixEnvVar);
        if (!string.IsNullOrWhiteSpace(configured))
        {
            var value = configured!.Trim();
            return value.EndsWith("/", StringComparison.Ordinal) ? value : value + "/";
        }

        return PlatformEndpoints.ListenPrefix;
    }

    /// <summary>
    /// Accepts only 127.0.0.1 / [::1] / localhost hosts. The task requires loopback binding, and
    /// an env var is exactly the kind of thing that gets copy-pasted into a container as
    /// http://+:8081/ — so we check rather than trust it.
    /// </summary>
    private static bool IsLoopbackPrefix(string prefix)
    {
        if (!Uri.TryCreate(prefix, UriKind.Absolute, out var uri))
        {
            return false;
        }

        if (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps)
        {
            return false;
        }

        return uri.Host switch
        {
            "127.0.0.1" => true,
            "localhost" => true,
            "::1" => true,
            "[::1]" => true,
            _ => false,
        };
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Snapshot pump
    // ════════════════════════════════════════════════════════════════════════════════════════

    private void OnUpdateTicked(object? sender, UpdateTickedEventArgs e)
    {
        if (_actions == null)
        {
            return;
        }

        var now = DateTime.UtcNow;
        if ((now - _lastSnapshotUtc) < SnapshotInterval)
        {
            return;
        }

        _lastSnapshotUtc = now;
        CaptureSnapshot();
    }

    private void OnSaveLoaded(object? sender, SaveLoadedEventArgs e)
    {
        _lastSnapshotUtc = DateTime.MinValue;
        CaptureSnapshot();
    }

    private void CaptureSnapshot()
    {
        try
        {
            // Runs on the game thread (UpdateTicked / SaveLoaded), which is where enumerating
            // Game1.getOnlineFarmers() is safe.
            _actions?.CaptureSnapshotOnGameThread();
        }
        catch (Exception ex)
        {
            Monitor.Log($"[bridge] snapshot failed: {ex.Message}", LogLevel.Trace);
        }
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Shutdown
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Stopping on ReturningToTitle keeps the listener from serving a world that no longer exists.
    /// We do NOT restart it automatically: the next GameLaunched (i.e. next process start) is the
    /// documented restart point. A request that arrives while stopped gets connection-refused,
    /// which is the honest signal to the platform.
    /// </summary>
    private void OnReturningToTitle(object? sender, ReturningToTitleEventArgs e)
    {
        Monitor.Log(
            "Returning to title; stopping HTTP bridge (it restarts on the next game launch).",
            LogLevel.Info
        );
        StopListener();
    }

    /// <summary>Called by SMAPI when the mod is being unloaded/reloaded.</summary>
    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            StopListener();

            try
            {
                // Detaches the UpdateTicked pump and fails everything still queued, so no HTTP
                // caller is left hanging on a dispatcher nobody drains anymore.
                if (Helper != null)
                {
                    Helper.Events.GameLoop.UpdateTicked -= OnUpdateTicked;
                    Helper.Events.GameLoop.GameLaunched -= OnGameLaunched;
                    Helper.Events.GameLoop.SaveLoaded -= OnSaveLoaded;
                    Helper.Events.GameLoop.ReturningToTitle -= OnReturningToTitle;
                }
            }
            catch
            {
                // Event bus already torn down.
            }

            _dispatcher?.Dispose();
            _dispatcher = null;
        }

        base.Dispose(disposing);
    }
}
