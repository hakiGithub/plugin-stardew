using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Threading;
using System.Threading.Tasks;
using StardewModdingAPI;

namespace GamePlatform.StardewBridge;

/// <summary>
/// Routing + HTTP plumbing for the bridge.
///
/// Contract (kept identical for every endpoint so a client can treat errors uniformly):
///   success → 200 <c>{"success":true, ...endpoint fields...}</c>
///   failure → &lt;status&gt; <c>{"success":false,"message":"..."} </c> (+ optional "code")
///
/// Auth: every request must carry <c>Authorization: Bearer &lt;API_KEY&gt;</c>. There is no
/// public endpoint and no "auth disabled" mode — if API_KEY is empty the listener never starts
/// (see ModEntry). That is stricter than upstream, where an empty key disables auth entirely
/// (JunimoServer Env.cs:110-116 / ApiService.cs:1924-1945).
/// </summary>
public sealed class PlatformEndpoints
{
    /// <summary>Bind address and port. Loopback only — never 0.0.0.0 / "+".</summary>
    public const string ListenPrefix = "http://127.0.0.1:8081/";

    /// <summary>Largest request body we will read. Every documented body is a few hundred bytes.</summary>
    private const int MaxBodyBytes = 64 * 1024;

    /// <summary>Guard against a client that opens a connection and then stalls.</summary>
    private static readonly TimeSpan RequestReadTimeout = TimeSpan.FromSeconds(15);

    private readonly GameActions _actions;
    private readonly IMonitor _monitor;
    private readonly string _apiKey;

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
        WriteIndented = false,
    };

    public PlatformEndpoints(GameActions actions, IMonitor monitor, string apiKey)
    {
        _actions = actions ?? throw new ArgumentNullException(nameof(actions));
        _monitor = monitor ?? throw new ArgumentNullException(nameof(monitor));
        _apiKey = apiKey ?? throw new ArgumentNullException(nameof(apiKey));
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Entry point
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Handles one request. Never throws: a failure is turned into a JSON error response, because
    /// an unhandled exception here would take down the accept loop.
    /// </summary>
    public async Task HandleAsync(HttpListenerContext context, CancellationToken stopping)
    {
        var request = context.Request;
        var response = context.Response;

        var method = (request.HttpMethod ?? "GET").ToUpperInvariant();
        var path = request.Url?.AbsolutePath ?? "/";

        try
        {
            // ── Auth first, before routing, before reading the body ───────────────────────
            if (!IsAuthorized(request))
            {
                // Log the rejection WITHOUT the presented credential: a brute-force probe must
                // not leave the attempted key in the log file.
                _monitor.Log(
                    $"[bridge] 401 {method} {path} from {request.RemoteEndPoint?.Address} (bad or missing bearer token)",
                    LogLevel.Warn
                );
                await WriteErrorAsync(response, 401, "Unauthorized. Provide 'Authorization: Bearer <API_KEY>'.");
                return;
            }

            switch (method, path)
            {
                case ("POST", "/platform/kick"):
                {
                    var body = await ReadJsonAsync<KickRequest>(request, stopping);
                    var result = await _actions.KickAsync(body?.PlayerName ?? "", stopping);
                    await WriteResultAsync(response, result, () => new Dictionary<string, object?> { ["kicked"] = body?.PlayerName });
                    break;
                }

                case ("POST", "/platform/ban"):
                {
                    var body = await ReadJsonAsync<KickRequest>(request, stopping);
                    var result = await _actions.BanAsync(body?.PlayerName ?? "", stopping);
                    await WriteResultAsync(response, result, () => new Dictionary<string, object?> { ["banned"] = body?.PlayerName });
                    break;
                }

                case ("POST", "/platform/unban"):
                {
                    var body = await ReadJsonAsync<KickRequest>(request, stopping);
                    var result = await _actions.UnbanAsync(body?.PlayerName ?? "", stopping);
                    await WriteResultAsync(response, result, () => new Dictionary<string, object?> { ["unbanned"] = body?.PlayerName });
                    break;
                }

                case ("POST", "/platform/event"):
                {
                    var body = await ReadJsonAsync<EventRequest>(request, stopping);
                    var result = await _actions.EventAsync(body?.EventName, stopping);
                    if (!result.Success)
                    {
                        await WriteErrorAsync(response, result.FailureStatus, result.Error ?? "event failed");
                        return;
                    }

                    await WriteJsonAsync(
                        response,
                        200,
                        new
                        {
                            success = true,
                            state = result.State,
                            message = result.Message,
                        }
                    );
                    break;
                }

                case ("POST", "/platform/save"):
                {
                    var body = await ReadJsonAsync<SaveRequest>(request, stopping);
                    var result = await _actions.SaveAsync(body?.Force ?? false, stopping);
                    await WriteResultAsync(response, result, () => new Dictionary<string, object?> { ["saved"] = true });
                    break;
                }

                case ("POST", "/platform/backup"):
                {
                    var created = await _actions.CreateBackupAsync(stopping);
                    if (!created.Success)
                    {
                        await WriteErrorAsync(response, created.FailureStatus, created.Error ?? "backup failed");
                        return;
                    }

                    await WriteJsonAsync(
                        response,
                        200,
                        new
                        {
                            success = true,
                            fileName = created.FileName,
                            serverDirectory = created.ServerSaveDirectory,
                            playerDirectory = created.PlayerSaveDirectory,
                        }
                    );
                    break;
                }

                case ("GET", "/platform/backup"):
                {
                    // Read from disk only — no game thread needed, so this never blocks on a save.
                    var backups = _actions.ListBackups();
                    await WriteJsonAsync(
                        response,
                        200,
                        new
                        {
                            success = true,
                            count = backups.Count,
                            backups = backups.Select(b => new
                            {
                                fileName = b.FileName,
                                sizeBytes = b.SizeBytes,
                                modifiedUtc = b.ModifiedUtc.UtcDateTime.ToString("o", CultureInfo.InvariantCulture),
                            }),
                        }
                    );
                    break;
                }

                case ("POST", "/platform/backup/restore"):
                {
                    var body = await ReadJsonAsync<RestoreRequest>(request, stopping);
                    var result = await _actions.RestoreBackupAsync(
                        body?.FileName ?? "",
                        body?.Force ?? false,
                        stopping
                    );
                    await WriteResultAsync(response, result, () => new Dictionary<string, object?> { ["restored"] = body?.FileName });
                    break;
                }

                case ("GET", "/platform/health"):
                {
                    // Not in the required endpoint list, but a platform supervisor needs a cheap
                    // liveness probe that does not touch the game. Served from the snapshot.
                    var snap = _actions.Snapshot;
                    await WriteJsonAsync(
                        response,
                        200,
                        new
                        {
                            success = true,
                            mod = "GamePlatform.StardewBridge",
                            worldLoaded = snap.WorldLoaded,
                            snapshotUtc = snap.CapturedUtc.UtcDateTime.ToString("o", CultureInfo.InvariantCulture),
                        }
                    );
                    break;
                }

                default:
                {
                    var knownPath = IsKnownPath(path);
                    if (knownPath)
                    {
                        await WriteErrorAsync(
                            response,
                            405,
                            $"{method} is not allowed on {path}",
                            "method_not_allowed"
                        );
                    }
                    else
                    {
                        await WriteErrorAsync(response, 404, $"unknown path: {path}", "not_found");
                    }
                    break;
                }
            }
        }
        catch (OperationCanceledException)
        {
            // Mod unloading or client gone. Nothing to say to the client.
        }
        catch (BadRequestException ex)
        {
            await SafeWriteErrorAsync(response, ex.StatusCode, ex.Message, ex.Code);
        }
        catch (Exception ex)
        {
            _monitor.Log($"[bridge] request failed: {method} {path}: {ex}", LogLevel.Warn);
            await SafeWriteErrorAsync(response, 500, "internal error", "internal_error");
        }
        finally
        {
            try
            {
                response.Close();
            }
            catch
            {
                // Client already disconnected.
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Auth
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Constant-time Bearer check. Length and content are compared with a fixed-time primitive
    /// so a probe cannot learn the key one character at a time from response timing.
    /// </summary>
    private bool IsAuthorized(HttpListenerRequest request)
    {
        var header = request.Headers["Authorization"];
        if (string.IsNullOrEmpty(header))
        {
            return false;
        }

        const string scheme = "Bearer ";
        if (!header.StartsWith(scheme, StringComparison.OrdinalIgnoreCase))
        {
            return false;
        }

        var provided = header.Substring(scheme.Length).Trim();
        if (provided.Length == 0)
        {
            return false;
        }

        return FixedTimeEquals(provided, _apiKey);
    }

    private static bool FixedTimeEquals(string a, string b)
    {
        var aBytes = Encoding.UTF8.GetBytes(a);
        var bBytes = Encoding.UTF8.GetBytes(b);

        // FixedTimeEquals requires equal spans; hash both to fixed-length digests first so the
        // comparison time does not depend on the secret's length.
        var aHash = SHA256.HashData(aBytes);
        var bHash = SHA256.HashData(bBytes);
        return CryptographicOperations.FixedTimeEquals(aHash, bHash);
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Request / response helpers
    // ════════════════════════════════════════════════════════════════════════════════════════

    private static bool IsKnownPath(string path) =>
        path is "/platform/kick"
            or "/platform/ban"
            or "/platform/unban"
            or "/platform/event"
            or "/platform/save"
            or "/platform/backup"
            or "/platform/backup/restore"
            or "/platform/health";

    /// <summary>
    /// Reads and deserialises a JSON body. An EMPTY body is legal and yields <c>null</c> (all
    /// request bodies are optional: every field is either optional or validated downstream), which
    /// keeps <c>curl -X POST .../save</c> usable without <c>-d '{}'</c>.
    /// </summary>
    private async Task<T?> ReadJsonAsync<T>(HttpListenerRequest request, CancellationToken ct)
        where T : class
    {
        if (!request.HasEntityBody)
        {
            return null;
        }

        using var cts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        cts.CancelAfter(RequestReadTimeout);

        using var buffer = new MemoryStream();
        var chunk = new byte[8192];
        int read;
        while ((read = await request.InputStream.ReadAsync(chunk.AsMemory(), cts.Token)) > 0)
        {
            if (buffer.Length + read > MaxBodyBytes)
            {
                throw new BadRequestException(
                    413,
                    $"request body larger than {MaxBodyBytes} bytes",
                    "payload_too_large"
                );
            }

            buffer.Write(chunk, 0, read);
        }

        if (buffer.Length == 0)
        {
            return null;
        }

        var json = Encoding.UTF8.GetString(buffer.ToArray());
        if (string.IsNullOrWhiteSpace(json))
        {
            return null;
        }

        try
        {
            // Case-insensitive on purpose: platform clients differ on playerName vs player_name.
            var options = new JsonSerializerOptions(JsonOptions)
            {
                PropertyNameCaseInsensitive = true,
            };
            return JsonSerializer.Deserialize<T>(json, options);
        }
        catch (JsonException ex)
        {
            throw new BadRequestException(400, $"invalid JSON body: {ex.Message}", "invalid_json");
        }
    }

    private static async Task WriteResultAsync(
        HttpListenerResponse response,
        GameActionResult result,
        Func<Dictionary<string, object?>> successFields
    )
    {
        if (!result.Success)
        {
            await WriteErrorAsync(response, result.FailureStatus, result.Error ?? "operation failed");
            return;
        }

        // success:true is always present and always first; endpoints may add fields.
        var payload = new Dictionary<string, object?> { ["success"] = true };
        var extra = successFields();
        if (extra != null)
        {
            foreach (var pair in extra)
            {
                payload[pair.Key] = pair.Value;
            }
        }

        await WriteJsonAsync(response, 200, payload);
    }

    private static async Task WriteErrorAsync(
        HttpListenerResponse response,
        int status,
        string message,
        string? code = null
    )
    {
        var payload = new Dictionary<string, object?> { ["success"] = false, ["message"] = message };
        if (!string.IsNullOrEmpty(code))
        {
            payload["code"] = code;
        }

        await WriteJsonAsync(response, status, payload);
    }

    /// <summary>
    /// Best-effort error write used from catch blocks, where the response may already have been
    /// partially written or the client may be gone. Swallows its own failure by design.
    /// </summary>
    private static async Task SafeWriteErrorAsync(
        HttpListenerResponse response,
        int status,
        string message,
        string? code
    )
    {
        try
        {
            if (response.OutputStream.CanWrite)
            {
                await WriteErrorAsync(response, status, message, code);
            }
        }
        catch
        {
            // Nothing useful to do: the peer disconnected.
        }
    }

    private static async Task WriteJsonAsync(HttpListenerResponse response, int status, object payload)
    {
        var json = JsonSerializer.Serialize(payload, JsonOptions);
        var bytes = Encoding.UTF8.GetBytes(json);

        response.StatusCode = status;
        response.ContentType = "application/json; charset=utf-8";
        response.ContentEncoding = Encoding.UTF8;
        response.Headers["Cache-Control"] = "no-store";
        response.ContentLength64 = bytes.Length;

        if (status == 401)
        {
            response.Headers["WWW-Authenticate"] = "Bearer";
        }

        await response.OutputStream.WriteAsync(bytes, 0, bytes.Length);
        await response.OutputStream.FlushAsync();
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Bodies
    // ════════════════════════════════════════════════════════════════════════════════════════

    private sealed class KickRequest
    {
        public string? PlayerName { get; set; }
    }

    private sealed class EventRequest
    {
        public string? EventName { get; set; }
    }

    private sealed class SaveRequest
    {
        public bool? Force { get; set; }
    }

    private sealed class RestoreRequest
    {
        public string? FileName { get; set; }
        public bool? Force { get; set; }
    }

    /// <summary>Validation failure that maps to a specific HTTP status.</summary>
    private sealed class BadRequestException : Exception
    {
        public BadRequestException(int statusCode, string message, string code)
            : base(message)
        {
            StatusCode = statusCode;
            Code = code;
        }

        public int StatusCode { get; }
        public string Code { get; }
    }
}
