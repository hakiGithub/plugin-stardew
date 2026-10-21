using System;
using System.Collections.Concurrent;
using System.Threading;
using System.Threading.Tasks;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace GamePlatform.StardewBridge;

/// <summary>
/// Marshals discrete actions from background threads (the HttpListener thread) onto the game
/// thread and completes a <see cref="Task"/> with the action's outcome.
///
/// WHY THIS EXISTS: every Stardew Valley API is single-threaded — <c>Game1.getOnlineFarmers()</c>,
/// <c>Game1.server.kick</c>, <c>SaveGame.getSaveEnumerator</c> etc. mutate or enumerate
/// collections the game thread walks every tick. Calling any of them from the HTTP thread is a
/// use-after-free waiting to happen, so ALL write operations (and every read that is not served
/// from <see cref="GameSnapshot"/>) go through here.
///
/// DESIGN (mirrors JunimoServer.Services.GameThread.GameThreadDispatcher, but re-implemented
/// here because we deliberately do not reference JunimoServer.dll):
///  * Own <c>UpdateTicked</c> pump. We use <c>UpdateTicked</c> and NOT
///    <c>UnvalidatedUpdateTicked</c> on purpose: SMAPI suppresses the former while a save is in
///    progress, which keeps our mutations out of a half-written save.
///  * An action and its timeout compete for one atomic claim, so a request that timed out can
///    never mutate the world afterwards, and an action already running is never reported as
///    cancelled (the caller waits for its real result).
/// </summary>
public sealed class GameThreadDispatcher : IDisposable
{
    /// <summary>0 = pending, 1 = cancelled (skip execution), 2 = executing (cancel must not land).</summary>
    private sealed class PendingGameAction
    {
        private int _state;

        public PendingGameAction(Action action, TaskCompletionSource<bool> completion)
        {
            Action = action;
            Completion = completion;
        }

        public Action Action { get; }
        public TaskCompletionSource<bool> Completion { get; }

        public bool TryClaimExecution() => Interlocked.CompareExchange(ref _state, 2, 0) == 0;

        public bool TryClaimCancel() => Interlocked.CompareExchange(ref _state, 1, 0) == 0;
    }

    private readonly ConcurrentQueue<PendingGameAction> _pending = new();
    private readonly IModHelper _helper;
    private readonly IMonitor _monitor;
    private bool _subscribed;

    public GameThreadDispatcher(IModHelper helper, IMonitor monitor)
    {
        _helper = helper ?? throw new ArgumentNullException(nameof(helper));
        _monitor = monitor ?? throw new ArgumentNullException(nameof(monitor));
    }

    public int PendingCount => _pending.Count;

    public void Start()
    {
        if (_subscribed)
        {
            return;
        }

        _helper.Events.GameLoop.UpdateTicked += OnUpdateTicked;
        _subscribed = true;
    }

    /// <summary>
    /// Queues <paramref name="action"/> for the game thread and waits for it to finish.
    /// Throws <see cref="TaskCanceledException"/> if the action is still queued when the timeout
    /// elapses (it will then never run). Exceptions thrown inside the action are rethrown here.
    /// </summary>
    public async Task RunAsync(Action action, TimeSpan timeout)
    {
        var tcs = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        var item = new PendingGameAction(action, tcs);
        using var cts = new CancellationTokenSource(timeout);

        // Register BEFORE enqueueing so an already-elapsed timeout claims the item first.
        using var registration = cts.Token.Register(() =>
        {
            if (item.TryClaimCancel())
            {
                tcs.TrySetCanceled(cts.Token);
            }
        });

        _pending.Enqueue(item);
        await tcs.Task.ConfigureAwait(false);
    }

    private void OnUpdateTicked(object? sender, UpdateTickedEventArgs e)
    {
        // Bounded drain: a long save must not make one tick run forever.
        var processed = 0;
        while (processed < 16 && _pending.TryDequeue(out var item))
        {
            processed++;
            if (!item.TryClaimExecution())
            {
                continue;
            }

            try
            {
                item.Action();
                item.Completion.TrySetResult(true);
            }
            catch (Exception ex)
            {
                // Warn, not Error: the exception is surfaced to the HTTP caller, which decides
                // how to report it. Error lines in this process trip operator alerting.
                _monitor.Log($"[bridge] game-thread action failed: {ex}", LogLevel.Warn);
                item.Completion.TrySetException(ex);
            }
        }
    }

    public void Dispose()
    {
        if (_subscribed)
        {
            try
            {
                _helper.Events.GameLoop.UpdateTicked -= OnUpdateTicked;
            }
            catch
            {
                // Mod unloading: the event bus may already be torn down. Nothing to do.
            }

            _subscribed = false;
        }

        // Fail everything still queued so no HTTP caller waits until its own timeout.
        while (_pending.TryDequeue(out var item))
        {
            if (item.TryClaimCancel())
            {
                item.Completion.TrySetCanceled();
            }
        }
    }
}
