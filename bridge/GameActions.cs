using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Threading.Tasks;
using StardewModdingAPI;
using StardewValley;

namespace GamePlatform.StardewBridge;

// ─────────────────────────────────────────────────────────────────────────────────────────────
//  VALIDATION STATUS LEGEND — read before touching anything in this file.
//
//  [UPSTREAM]  The call is copied verbatim from JunimoServer's own source (file:line noted) and
//              therefore compiles and behaves the same way it does upstream. These are safe.
//  [DOC]       The symbol is used in upstream comments / docs only and the decompiled 1.6.15
//              source is not available in this checkout (decompiled/sdv-1.6.15-24356/ holds only
//              a Serena config). API *shape* matches what upstream says about it, but the exact
//              behaviour is NOT verified here.
//  [REFLECT]   Deliberately reflective because we are not sure of the signature (or because the
//              target is private). Lookup is by name, best-match overload, and failures are
//              reported as a normal HTTP error instead of a crash. MUST be verified on a real
//              instance — see README "待实测项清单".
// ─────────────────────────────────────────────────────────────────────────────────────────────

/// <summary>Uniform result of one game mutation. <see cref="Error"/> is the HTTP-ready message.</summary>
public sealed class GameActionResult
{
    public bool Success { get; init; }
    public string? Error { get; init; }

    /// <summary>HTTP status the endpoint layer should use when <see cref="Success"/> is false.</summary>
    public int FailureStatus { get; init; } = 400;

    public static GameActionResult Ok() => new() { Success = true };

    public static GameActionResult Fail(string error, int status = 400) =>
        new()
        {
            Success = false,
            Error = error,
            FailureStatus = status,
        };
}

/// <summary>One row of GET /platform/backup.</summary>
public sealed class BackupEntry
{
    public string FileName { get; init; } = "";
    public long SizeBytes { get; init; }
    public DateTimeOffset ModifiedUtc { get; init; }
}

/// <summary>Result of POST /platform/backup.</summary>
public sealed class BackupCreateResult
{
    public bool Success { get; init; }
    public string? Error { get; init; }
    public int FailureStatus { get; init; } = 400;
    public string? FileName { get; init; }
    public string? ServerSaveDirectory { get; init; }
    public string? PlayerSaveDirectory { get; init; }
}

/// <summary>
/// Every concrete game interaction the bridge performs.
///
/// All members marked "game thread only" must be invoked through
/// <see cref="GameThreadDispatcher"/>. The reads that feed <see cref="GameSnapshot"/> are the
/// exception: they are polled from the game thread and published for lock-free HTTP reads.
/// </summary>
public sealed class GameActions
{
    // ── Tunables ────────────────────────────────────────────────────────────────────────────

    /// <summary>How long an HTTP request waits for the game thread before 503-ing.</summary>
    private static readonly TimeSpan DefaultTimeout = TimeSpan.FromSeconds(5);

    /// <summary>
    /// A synchronous save writes the whole world inline, which can exceed 5s on a grown farm.
    /// Upstream uses 60s for the same reason (ApiService.TestEndpoints.cs:2247).
    /// </summary>
    private static readonly TimeSpan SaveTimeout = TimeSpan.FromSeconds(120);

    private const string BackupDirectoryOverrideEnv = "BRIDGE_BACKUP_DIR";

    private readonly IModHelper _helper;
    private readonly IMonitor _monitor;
    private readonly GameThreadDispatcher _dispatcher;

    // Resolved lazily on first use; caching a negative result would make a genuine fix on the
    // next patch release worse, so each failure re-resolves.
    private MethodInfo? _saveEnumMethod;

    /// <summary>
    /// Guards against two backups racing over the same file, and against a restore landing
    /// under a backup that is still being written.
    /// </summary>
    private readonly SemaphoreSlim _backupGate = new(1, 1);

    public GameActions(IModHelper helper, IMonitor monitor, GameThreadDispatcher dispatcher)
    {
        _helper = helper ?? throw new ArgumentNullException(nameof(helper));
        _monitor = monitor ?? throw new ArgumentNullException(nameof(monitor));
        _dispatcher = dispatcher ?? throw new ArgumentNullException(nameof(dispatcher));
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Readiness
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// True when a host world is fully loaded. Same precondition upstream's SaveNow enforces
    /// (SaveNow.cs:29): <c>gameMode == 3</c> (playing) and master game. Evaluated on the game
    /// thread; the fields are ints/bools so reading them off-thread is harmless but we still
    /// route through the dispatcher for consistency where the value gates a write.
    /// </summary>
    public static bool IsWorldReadyOrThrow(out string error)
    {
        if (Game1.gameMode != 3 || !Game1.IsMasterGame || Game1.player == null)
        {
            error =
                $"Not in a loaded master game (gameMode={Game1.gameMode}, IsMasterGame={Game1.IsMasterGame}, player={(Game1.player != null)})";
            return false;
        }

        error = "";
        return true;
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  POST /platform/kick
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Kick a connected player. Mirrors JunimoServer KickCommand.cs:27-45:
    /// resolve name-or-username → reject the server host → <c>Game1.server.kick(uid)</c>.
    ///
    /// [UPSTREAM] <c>Game1.server.kick(long)</c> — KickCommand.cs:44. Note <c>Game1.server</c>
    /// is a public static field of type <c>StardewValley.Network.Server</c>; upstream calls it
    /// with a plain <c>.</c>, so no reflection is needed for the field itself. The argument type
    /// is chosen at compile time by the C# overload resolution against
    /// <c>targetFarmer.UniqueMultiplayerID</c> (a <c>long</c>), which is exactly what we do.
    /// </summary>
    public async Task<GameActionResult> KickAsync(string playerName, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(playerName))
        {
            return GameActionResult.Fail("playerName is required");
        }

        GameActionResult result = GameActionResult.Fail("internal error", 500);
        try
        {
            await _dispatcher.RunAsync(
                () => result = KickOnGameThread(playerName.Trim()),
                DefaultTimeout
            );
        }
        catch (TaskCanceledException)
        {
            return GameActionResult.Fail("game thread is busy (day transition/save?); retry", 503);
        }
        catch (Exception ex)
        {
            return GameActionResult.Fail($"kick failed: {ex.Message}", 500);
        }

        return result;
    }

    /// <summary>Game thread only.</summary>
    private GameActionResult KickOnGameThread(string playerName)
    {
        if (!IsWorldReadyOrThrow(out var notReady))
        {
            return GameActionResult.Fail(notReady, 409);
        }

        var target = FindPlayerOnGameThread(playerName, requireOnline: true, out var lookupError);
        if (target == null)
        {
            return GameActionResult.Fail(lookupError ?? "player not found", 404);
        }

        if (target.UniqueMultiplayerID == Game1.player.UniqueMultiplayerID)
        {
            return GameActionResult.Fail("cannot kick the server host", 409);
        }

        // [UPSTREAM] KickCommand.cs:44
        Game1.server.kick(target.UniqueMultiplayerID);

        _monitor.Log(
            $"[bridge] kicked player '{DescribePlayer(target)}' via HTTP",
            LogLevel.Info
        );
        return GameActionResult.Ok();
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  POST /platform/ban
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Ban a player. Mirrors BanCommand.cs:32-50: resolve name-or-username → reject host →
    /// <c>Game1.server.ban(uid)</c>.
    ///
    /// [DOC] Bans are NOT save-scoped in upstream's own audit
    /// (.claude/plans/audit-security.md:135 — "Game1.bannedUsers is a runtime dictionary; bans
    /// may not persist across restarts"). We do not add persistence here; if GamePlatform needs
    /// bans to survive a restart it must re-issue POST /platform/ban after each boot.
    /// </summary>
    public async Task<GameActionResult> BanAsync(string playerName, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(playerName))
        {
            return GameActionResult.Fail("playerName is required");
        }

        GameActionResult result = GameActionResult.Fail("internal error", 500);
        try
        {
            await _dispatcher.RunAsync(
                () => result = BanOnGameThread(playerName.Trim()),
                DefaultTimeout
            );
        }
        catch (TaskCanceledException)
        {
            return GameActionResult.Fail("game thread is busy (day transition/save?); retry", 503);
        }
        catch (Exception ex)
        {
            return GameActionResult.Fail($"ban failed: {ex.Message}", 500);
        }

        return result;
    }

    /// <summary>Game thread only.</summary>
    private GameActionResult BanOnGameThread(string playerName)
    {
        if (!IsWorldReadyOrThrow(out var notReady))
        {
            return GameActionResult.Fail(notReady, 409);
        }

        // A ban target may already be offline, so we look among ALL farmers, not just online.
        var target = FindPlayerOnGameThread(playerName, requireOnline: false, out var lookupError);
        if (target == null)
        {
            return GameActionResult.Fail(lookupError ?? "player not found", 404);
        }

        if (target.UniqueMultiplayerID == Game1.player.UniqueMultiplayerID)
        {
            return GameActionResult.Fail("cannot ban the server host", 409);
        }

        // [UPSTREAM] BanCommand.cs:49
        Game1.server.ban(target.UniqueMultiplayerID);

        _monitor.Log(
            $"[bridge] banned player '{DescribePlayer(target)}' via HTTP",
            LogLevel.Info
        );
        return GameActionResult.Ok();
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  POST /platform/unban
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Unban by name. Mirrors UnbanCommand.cs:28-46: <c>Game1.bannedUsers</c> is a
    /// <c>Dictionary&lt;string,string&gt;</c> keyed by ban id, valued by the display name; match
    /// either side, then remove by key.
    ///
    /// [UPSTREAM] the dictionary shape and both lookup directions come straight from
    /// UnbanCommand.cs:30-45 and ListBansCommand.cs:25.
    /// </summary>
    public async Task<GameActionResult> UnbanAsync(string playerName, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(playerName))
        {
            return GameActionResult.Fail("playerName is required");
        }

        GameActionResult result = GameActionResult.Fail("internal error", 500);
        try
        {
            await _dispatcher.RunAsync(
                () => result = UnbanOnGameThread(playerName.Trim()),
                DefaultTimeout
            );
        }
        catch (TaskCanceledException)
        {
            return GameActionResult.Fail("game thread is busy (day transition/save?); retry", 503);
        }
        catch (Exception ex)
        {
            return GameActionResult.Fail($"unban failed: {ex.Message}", 500);
        }

        return result;
    }

    /// <summary>Game thread only.</summary>
    private GameActionResult UnbanOnGameThread(string playerName)
    {
        // A ban can be lifted while no world is loaded (nothing to be "ready" for), so unlike
        // kick/ban we only require that the statics are usable.
        var bannedUsers = Game1.bannedUsers;
        if (bannedUsers == null)
        {
            return GameActionResult.Fail("banned user list unavailable", 409);
        }

        string? keyToRemove = null;
        foreach (var pair in bannedUsers)
        {
            if (
                string.Equals(pair.Key, playerName, StringComparison.OrdinalIgnoreCase)
                || string.Equals(pair.Value, playerName, StringComparison.OrdinalIgnoreCase)
            )
            {
                keyToRemove = pair.Key;
                break;
            }
        }

        if (keyToRemove == null)
        {
            return GameActionResult.Fail($"no ban entry for '{playerName}'", 404);
        }

        bannedUsers.Remove(keyToRemove);

        _monitor.Log($"[bridge] unbanned '{playerName}' via HTTP", LogLevel.Info);
        return GameActionResult.Ok();
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  POST /platform/event
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Trigger / advance the current event.
    ///
    /// The upstream equivalent is the <c>!event</c> chat command
    /// (AlwaysOnFestivals.cs:560-582), whose whole body is:
    ///   <code>
    ///   if (Game1.CurrentEvent is not { isFestival: true }) → "Must be at festival";
    ///   if today's spec has !HasMainEvent        → "This festival doesn't have a host-started event";
    ///   _eventCommandUsed = true;                 // the per-second countdown then fires:
    ///                                             // Game1.CurrentEvent.answerDialogueQuestion(festivalHost, "yes")
    ///   </code>
    ///
    /// That private countdown loop lives inside <c>AlwaysOnServerFestivals</c> in the JunimoServer
    /// assembly, so we cannot set its flag. We reproduce the RESULT instead:
    ///  1. If the festival's main event is already running (the event script set
    ///     <c>Game1.CurrentEvent.procession</c>… see below), report <c>"already-running"</c>.
    ///  2. Otherwise call <c>answerDialogueQuestion(festivalHost, "yes")</c> — the exact call the
    ///     upstream countdown makes at AlwaysOnFestivals.cs:425 — which is what actually starts
    ///     the Egg Hunt / Flower Dance / Luau / Grange Judging / Ice Fishing contest.
    ///
    /// [REFLECT] <c>Event.answerDialogueQuestion(NPC, string)</c> is passed an explicit argument
    /// list from AlwaysOnFestivals.cs:425, which proves (NPC, string) is a real overload; we still
    /// resolve it reflectively so that (a) a signature change degrades to a clean HTTP error and
    /// (b) we can report the exact mismatch. **Must be verified on a real festival.**
    ///
    /// [REFLECT] <c>Event.festivalHost</c> private field (NPC) — AlwaysOnFestivals.cs:332 reads
    /// it through SMAPI reflection. If it is absent, the event is not a host-triggered festival.
    /// </summary>
    public async Task<EventTriggerResult> EventAsync(string? eventName, CancellationToken ct)
    {
        EventTriggerResult result = new()
        {
            Success = false,
            Error = "internal error",
            FailureStatus = 500,
        };

        try
        {
            await _dispatcher.RunAsync(
                () => result = EventOnGameThread(eventName),
                DefaultTimeout
            );
        }
        catch (TaskCanceledException)
        {
            return new EventTriggerResult
            {
                Success = false,
                Error = "game thread is busy (day transition/save?); retry",
                FailureStatus = 503,
            };
        }
        catch (Exception ex)
        {
            return new EventTriggerResult
            {
                Success = false,
                Error = $"event failed: {ex.Message}",
                FailureStatus = 500,
            };
        }

        return result;
    }

    /// <summary>Game thread only.</summary>
    private EventTriggerResult EventOnGameThread(string? eventName)
    {
        if (!IsWorldReadyOrThrow(out var notReady))
        {
            return new EventTriggerResult
            {
                Success = false,
                Error = notReady,
                FailureStatus = 409,
            };
        }

        var currentEvent = Game1.CurrentEvent;
        if (currentEvent == null)
        {
            return new EventTriggerResult
            {
                Success = false,
                Error = "no event is currently running",
                FailureStatus = 409,
            };
        }

        // ── Optional name filter ───────────────────────────────────────────────────────────
        // Upstream's !event takes no argument. We accept one so GamePlatform can assert it is
        // firing the festival it thinks it is. Comparison is against what the server knows:
        // today's festival location (Town/Beach/Forest/...) and the festival-host NPC name.
        if (!string.IsNullOrWhiteSpace(eventName))
        {
            var wanted = eventName.Trim();
            var candidates = new List<string?> { Game1.whereIsTodaysFest };
            if (ReflectionHelpers.TryGetMemberValue(currentEvent, "festivalHost", out var hostForName)
                && hostForName != null)
            {
                // [REFLECT] we do not statically type the host as NPC; the name is read via
                // reflection for the same reason documented on the trigger below.
                if (ReflectionHelpers.TryGetMemberValue(hostForName, "Name", out var nameValue))
                {
                    candidates.Add(nameValue as string);
                }
            }

            var matches = candidates.Any(c =>
                !string.IsNullOrEmpty(c)
                && (
                    string.Equals(c, wanted, StringComparison.OrdinalIgnoreCase)
                    || c!.IndexOf(wanted, StringComparison.OrdinalIgnoreCase) >= 0
                )
            );

            if (!matches)
            {
                return new EventTriggerResult
                {
                    Success = false,
                    Error =
                        $"event '{wanted}' is not the one running (today's festival: {Game1.whereIsTodaysFest ?? "none"})",
                    FailureStatus = 409,
                };
            }
        }

        if (!currentEvent.isFestival)
        {
            // Upstream refuses non-festival events outright; AlwaysOn force-skips them instead.
            // We keep upstream's refusal so this endpoint never surprises a cutscene.
            return new EventTriggerResult
            {
                Success = false,
                Error = "the current event is not a festival (only festival main events are triggerable)",
                FailureStatus = 409,
            };
        }

        // ── Idempotency probe ─────────────────────────────────────────────────────────────
        // [REFLECT] <c>Event.festivalHost</c> — see method docs.
        //
        // NOTE ON TYPING: upstream reads this field through SMAPI reflection as
        //   helper.Reflection.GetField<NPC>(Game1.CurrentEvent, "festivalHost")
        // and only ever null-checks / passes the result on. We deliberately do NOT write
        // <c>object → NPC</c> ourselves; the value is handed straight to
        // answerDialogueQuestion, whose parameter types reflection resolves at call time. That
        // keeps this file free of assumptions about the compile-time type of the field.
        object? festivalHost;
        try
        {
            festivalHost = ReflectionHelpers.GetMemberValue(currentEvent, "festivalHost");
        }
        catch (Exception ex)
        {
            return new EventTriggerResult
            {
                Success = false,
                Error = $"could not read Event.festivalHost (needs real-instance verification): {ex.Message}",
                FailureStatus = 501,
            };
        }

        if (festivalHost == null)
        {
            return new EventTriggerResult
            {
                Success = false,
                Error =
                    "this festival has no host NPC, so it has no host-started main event (e.g. Spirits Eve / Feast of the Winter Star)",
                FailureStatus = 409,
            };
        }

        // [DOC] <c>Event.procession</c> is the vanilla flag the festival scripts set once their
        // main event is underway. We use it only as a best-effort "already started" probe and
        // never fail the request on its absence.
        var alreadyRunning = ReflectionHelpers.TryGetMemberValue(currentEvent, "procession", out var procValue)
            && procValue is bool procFlag
            && procFlag;

        if (alreadyRunning)
        {
            return new EventTriggerResult
            {
                Success = true,
                State = "already-running",
                Message = "festival main event is already running",
            };
        }

        // ── The actual trigger ────────────────────────────────────────────────────────────
        // [REFLECT][UPSTREAM call shape] AlwaysOnFestivals.cs:425
        try
        {
            ReflectionHelpers.InvokeMethodLike(
                currentEvent,
                "answerDialogueQuestion",
                new[] { festivalHost, (object?)"yes" }
            );
        }
        catch (Exception ex)
        {
            return new EventTriggerResult
            {
                Success = false,
                Error =
                    $"Event.answerDialogueQuestion(host, \"yes\") could not be invoked (needs real-instance verification): {ex.Message}",
                FailureStatus = 501,
            };
        }

        _monitor.Log(
            $"[bridge] started festival main event (festival={Game1.whereIsTodaysFest ?? "?"}) via HTTP",
            LogLevel.Info
        );

        return new EventTriggerResult
        {
            Success = true,
            State = "triggered",
            Message = "festival main event triggered",
        };
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  POST /platform/save
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Immediate, day-preserving save. Byte-for-byte the mechanism of JunimoServer's SaveNow
    /// (Util/SaveNow.cs:29-43), re-implemented because we don't reference its assembly:
    ///  1. precondition: gameMode == 3 and IsMasterGame;
    ///  2. <c>Multiplayer.saveFarmhands()</c> — clones every connected farmhand's live root into
    ///     farmhandData, the same step the vanilla day-transition save performs;
    ///  3. <c>SaveGame.getSaveEnumerator()</c> driven to completion inline.
    ///
    /// [UPSTREAM] step 3 — SaveNow.cs:39-40 calls <c>SaveGame.getSaveEnumerator()</c> and pumps
    /// the returned enumerator with <c>while (save.MoveNext()) { }</c>. Called unqualified from
    /// the same assembly, so the member is reachable. We resolve it reflectively anyway to keep
    /// this file compilable without guessing its exact signature (static vs instance, return
    /// type) — **verify on a real instance.**
    ///
    /// [REFLECT] <c>Game1.multiplayer</c> is a protected static field; upstream reads it via
    /// <c>helper.Reflection.GetField&lt;Multiplayer&gt;(typeof(Game1), "multiplayer")</c>
    /// (ModHelperExtensions.cs:19). We do the same through SMAPI reflection.
    ///
    /// SAFETY — the operator-facing caveat upstream documents at SaveNow.cs:20-25 still applies:
    /// with farmhands connected, <c>saveFarmhands</c> runs <c>ResetFarmhandState</c> outside the
    /// barriered sleep sync. Upstream gates operator-initiated saves on "no other players
    /// online". We therefore REFUSE by default when other players are connected, and require
    /// <c>force=true</c> to override — that is stricter than upstream, not looser.
    /// </summary>
    public async Task<GameActionResult> SaveAsync(bool force, CancellationToken ct)
    {
        GameActionResult result = GameActionResult.Fail("internal error", 500);
        try
        {
            await _dispatcher.RunAsync(
                () => result = SaveOnGameThread(force),
                SaveTimeout
            );
        }
        catch (TaskCanceledException)
        {
            return GameActionResult.Fail("game thread is busy (day transition/save?); retry", 503);
        }
        catch (Exception ex)
        {
            return GameActionResult.Fail($"save failed: {ex.Message}", 500);
        }

        return result;
    }

    /// <summary>Game thread only.</summary>
    private GameActionResult SaveOnGameThread(bool force)
    {
        // [UPSTREAM] SaveNow.cs:29-34 — identical precondition and message.
        if (!IsWorldReadyOrThrow(out var notReady))
        {
            return GameActionResult.Fail(notReady, 409);
        }

        if (!force)
        {
            var others = CountOnlineOthersOnGameThread();
            if (others > 0)
            {
                return GameActionResult.Fail(
                    $"{others} other player(s) are connected; an inline save resets their farmhand state. "
                        + "Retry with {\"force\":true} when the server is empty, or wait for the day transition.",
                    409
                );
            }
        }

        // ── Step 2: clone live farmhands into save data (SaveNow.cs:37) ──────────────────
        Multiplayer multiplayer;
        try
        {
            multiplayer = _helper
                .Reflection.GetField<Multiplayer>(typeof(Game1), "multiplayer")
                .GetValue();
        }
        catch (Exception ex)
        {
            return GameActionResult.Fail(
                $"could not reach Game1.multiplayer (needs real-instance verification): {ex.Message}",
                501
            );
        }

        if (multiplayer == null)
        {
            return GameActionResult.Fail("Game1.multiplayer is null (no world loaded?)", 409);
        }

        multiplayer.saveFarmhands();

        // ── Step 3: drive the save enumerator inline (SaveNow.cs:39-40) ──────────────────
        try
        {
            _saveEnumMethod ??= ReflectionHelpers.FindMethod(typeof(SaveGame), "getSaveEnumerator");
            if (_saveEnumMethod == null)
            {
                _saveEnumMethod = null; // don't cache the miss
                return GameActionResult.Fail(
                    "SaveGame.getSaveEnumerator not found by reflection (needs real-instance verification)",
                    501
                );
            }

            // Instance vs static is read from the resolved MethodInfo, never assumed.
            object? target = _saveEnumMethod.IsStatic ? null : GetSaveGameInstance();
            if (!_saveEnumMethod.IsStatic && target == null)
            {
                return GameActionResult.Fail(
                    "SaveGame.getSaveEnumerator is an instance member and no SaveGame instance was reachable (needs real-instance verification)",
                    501
                );
            }

            var enumerator = _saveEnumMethod.Invoke(target, null);
            if (enumerator is not System.Collections.IEnumerator cursor)
            {
                return GameActionResult.Fail(
                    "SaveGame.getSaveEnumerator did not return an enumerator (needs real-instance verification)",
                    501
                );
            }

            // The enumerator is fully synchronous — its yields are progress markers only —
            // so pumping it here writes the save within this one game-thread action.
            while (cursor.MoveNext()) { }
        }
        catch (Exception ex)
        {
            return GameActionResult.Fail($"save enumerator failed: {ex.GetBaseException().Message}", 500);
        }

        _monitor.Log(
            $"[bridge] forced save completed (force={force}), save folder '{Constants.SaveFolderName}'",
            LogLevel.Info
        );
        return GameActionResult.Ok();
    }

    /// <summary>
    /// Reaches a <c>SaveGame</c> instance for the instance-member fallback above.
    ///
    /// [REFLECT] [DOC] Upstream only ever calls the STATIC form
    /// (<c>SaveGame.getSaveEnumerator()</c>, SaveNow.cs:39), so that is what we expect. This
    /// helper exists purely so an instance-shaped member still works, and it is a known unknown:
    /// the decompiled game source is not available in this workspace, so there is no way to
    /// confirm here whether <c>SaveGame</c> exposes a singleton. Candidates are tried in order
    /// and <c>null</c> is a valid answer (the caller then reports 501 rather than throwing).
    /// </summary>
    private static object? GetSaveGameInstance()
    {
        foreach (var name in new[] { "classInstance", "instance", "Instance" })
        {
            if (TryGetStaticMember(typeof(SaveGame), name, out var value) && value != null)
            {
                return value;
            }
        }

        return null;
    }

    /// <summary>Reads a static field/property by name without throwing.</summary>
    private static bool TryGetStaticMember(Type type, string name, out object? value)
    {
        const BindingFlags flags =
            BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static;

        try
        {
            var field = type.GetField(name, flags);
            if (field != null)
            {
                value = field.GetValue(null);
                return true;
            }

            var property = type.GetProperty(name, flags);
            if (property != null && property.CanRead && property.GetIndexParameters().Length == 0)
            {
                value = property.GetValue(null);
                return true;
            }
        }
        catch
        {
            // Ignore: treated as "not reachable".
        }

        value = null;
        return false;
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  POST /platform/backup  /  GET /platform/backup  /  POST /platform/backup/restore
    // ════════════════════════════════════════════════════════════════════════════════════════
    //
    //  Upstream HAS NO backup endpoint. Its BackupService (Services/Backup/BackupService.cs) is
    //  a client that POSTs a day descriptor to an EXTERNAL sidecar — the wiring never landed
    //  (.claude/plans/features/restore-day-transition-backup.md:5-10). So this is implemented
    //  here from the documented layout instead of copied:
    //
    //    * SMAPI's bundled SaveBackup mod zips the whole Saves folder into <game>/save-backups/
    //      as "{date} - SMAPI {ver} with Stardew Valley {ver}.zip", once per game launch
    //      (docs/features/backup.md:14-30).
    //    * Saves live in Constants.SavesPath (SMAPI), one folder per save.
    //    * Restoring means: close the zip, take <save-name>/ out of it, put it in the Saves dir.
    //
    //  The archive we create is a plain zip built by this mod (ZipArchive), named
    //  bridge-backup-<yyyyMMdd-HHmmss>-<savename>.zip, containing exactly one top-level
    //  directory named after the save — the same shape SMAPI's zips have, so both formats can
    //  be restored through the same code path.
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Directory holding our backups. Resolution order:
    ///  1. env BRIDGE_BACKUP_DIR (absolute path) — recommended for containers
    ///     (e.g. /data/game/save-backups so backups land on the persistent volume);
    ///  2. &lt;game folder&gt;/save-backups — the path upstream's docs describe;
    ///  3. &lt;Mods folder&gt;/../save-backups — last resort if the game path is unreadable.
    /// </summary>
    private string ResolveBackupDirectory()
    {
        var configured = Environment.GetEnvironmentVariable(BackupDirectoryOverrideEnv);
        if (!string.IsNullOrWhiteSpace(configured))
        {
            return Path.GetFullPath(configured!.Trim());
        }

        try
        {
            var gamePath = Constants.GamePath; // [DOC] public static string (smapi-api-surface.md)
            if (!string.IsNullOrEmpty(gamePath))
            {
                return Path.Combine(gamePath, "save-backups");
            }
        }
        catch
        {
            // Constants not initialised (should not happen inside a running mod).
        }

        var modFolder = _helper.DirectoryPath; // SMAPI: the mod's own folder
        return Path.GetFullPath(Path.Combine(modFolder, "..", "..", "save-backups"));
    }

    /// <summary>Create a backup of the active save folder. Returns the file name.</summary>
    public async Task<BackupCreateResult> CreateBackupAsync(CancellationToken ct)
    {
        await _backupGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            var backupDir = ResolveBackupDirectory();
            var savesPath = Constants.SavesPath; // [DOC] smapi-api-surface.md confirms Constants usage
            var saveFolderName = Constants.SaveFolderName;

            if (string.IsNullOrEmpty(savesPath) || string.IsNullOrEmpty(saveFolderName))
            {
                return new BackupCreateResult
                {
                    Success = false,
                    Error = "no active save loaded (Constants.SaveFolderName is empty)",
                    FailureStatus = 409,
                };
            }

            var sourceDir = Path.Combine(savesPath, saveFolderName);
            if (!Directory.Exists(sourceDir))
            {
                return new BackupCreateResult
                {
                    Success = false,
                    Error = "active save directory not found on disk",
                    FailureStatus = 409,
                };
            }

            Directory.CreateDirectory(backupDir);

            var stamp = DateTime.UtcNow.ToString("yyyyMMdd-HHmmss");
            var safeSaveName = SanitizeFileSegment(saveFolderName);
            var fileName = $"bridge-backup-{stamp}-{safeSaveName}.zip";
            var fullPath = Path.Combine(backupDir, fileName);

            // ZipFile.CreateFromDirectory writes <dirName>/... entries by default, i.e. exactly
            // the "{save}/<files>" shape a restore expects. Run off the game thread: it is pure
            // file I/O over files the game is not writing at this moment.
            await Task.Run(() => ZipFile.CreateFromDirectory(sourceDir, fullPath, CompressionLevel.Optimal, includeBaseDirectory: true), ct)
                .ConfigureAwait(false);

            _monitor.Log($"[bridge] backup created: {fileName}", LogLevel.Info);

            return new BackupCreateResult
            {
                Success = true,
                FileName = fileName,
                ServerSaveDirectory = backupDir,
                PlayerSaveDirectory = savesPath,
            };
        }
        catch (OperationCanceledException)
        {
            return new BackupCreateResult { Success = false, Error = "cancelled", FailureStatus = 499 };
        }
        catch (Exception ex)
        {
            return new BackupCreateResult
            {
                Success = false,
                Error = $"backup failed: {ex.Message}",
                FailureStatus = 500,
            };
        }
        finally
        {
            _backupGate.Release();
        }
    }

    /// <summary>List backup archives in the backup directory, newest first.</summary>
    public IReadOnlyList<BackupEntry> ListBackups()
    {
        var dir = ResolveBackupDirectory();
        var result = new List<BackupEntry>();
        if (!Directory.Exists(dir))
        {
            return result;
        }

        foreach (var path in Directory.EnumerateFiles(dir, "*.zip", SearchOption.TopDirectoryOnly))
        {
            try
            {
                var info = new FileInfo(path);
                result.Add(
                    new BackupEntry
                    {
                        FileName = info.Name,
                        SizeBytes = info.Length,
                        ModifiedUtc = info.LastWriteTimeUtc,
                    }
                );
            }
            catch
            {
                // A file can vanish mid-enumeration (retention script). Skip it.
            }
        }

        return result.OrderByDescending(b => b.ModifiedUtc).ToList();
    }

    /// <summary>
    /// Restore a backup into the Saves folder.
    ///
    /// TWO-PHASE BY DESIGN, because "restore" cannot be made safe from inside a running mod:
    ///  * The game holds the current save open and re-writes it on the next save; overwriting it
    ///    under a live world corrupts it. SMAPI's own docs restore with the server stopped.
    ///  * We therefore REFUSE (409) while a world is loaded, unless <c>force</c> is set — in which
    ///    case the caller has explicitly accepted that the running world will be stale and must
    ///    restart/`!reload` afterwards.
    ///
    /// Before touching anything, the CURRENT save folder is copied aside - but never inside the
    /// Saves directory (the game would list a copy there as a second save). The copy goes to a
    /// sibling "Backups/<save>_<stamp>" folder, matching upstream's documented rollback layout
    /// (docs/features/backup.md:96). Only then is the save replaced from the archive.
    /// </summary>
    public async Task<GameActionResult> RestoreBackupAsync(
        string fileName,
        bool force,
        CancellationToken ct
    )
    {
        if (string.IsNullOrWhiteSpace(fileName))
        {
            return GameActionResult.Fail("fileName is required");
        }

        // Reject any path traversal before we look at the filesystem at all.
        var bareName = Path.GetFileName(fileName.Trim());
        if (
            string.IsNullOrEmpty(bareName)
            || !string.Equals(bareName, fileName.Trim(), StringComparison.Ordinal)
            || !bareName.EndsWith(".zip", StringComparison.OrdinalIgnoreCase)
        )
        {
            return GameActionResult.Fail(
                "fileName must be a bare *.zip file name from GET /platform/backup (no path separators)"
            );
        }

        var dir = ResolveBackupDirectory();
        var backupPath = Path.GetFullPath(Path.Combine(dir, bareName));

        // Belt and braces against a crafted name that still resolves outside the backup dir.
        var dirFull = Path.GetFullPath(dir);
        if (
            !backupPath.StartsWith(
                dirFull.TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar,
                StringComparison.OrdinalIgnoreCase
            )
        )
        {
            return GameActionResult.Fail("resolved backup path escapes the backup directory");
        }

        if (!File.Exists(backupPath))
        {
            return GameActionResult.Fail($"backup not found: {bareName}", 404);
        }

        // ── Gate on a live world ───────────────────────────────────────────────────────────
        WorldStatus status = default;
        try
        {
            await _dispatcher.RunAsync(
                () => status = ReadWorldStatusOnGameThread(),
                DefaultTimeout
            );
        }
        catch (TaskCanceledException)
        {
            return GameActionResult.Fail("game thread is busy; retry", 503);
        }
        catch (Exception ex)
        {
            return GameActionResult.Fail($"could not read world status: {ex.Message}", 500);
        }

        if (status.WorldLoaded && !force)
        {
            return GameActionResult.Fail(
                $"a world is loaded (save '{status.SaveFolderName}'); restoring under a live world corrupts it. "
                    + "Stop the server (or restart after the restore) and retry with {\"force\":true} only if you accept that.",
                409
            );
        }

        if (string.IsNullOrEmpty(status.SavesPath))
        {
            return GameActionResult.Fail("Saves path unavailable", 500);
        }

        await _backupGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            var savesRoot = Path.GetFullPath(status.SavesPath);

            string archiveRoot;
            using (var probe = ZipFile.OpenRead(backupPath))
            {
                archiveRoot = DetectSingleRootDirectory(probe, bareName);
            }

            var targetDir = Path.GetFullPath(Path.Combine(savesRoot, archiveRoot));
            if (
                !targetDir.StartsWith(
                    savesRoot.TrimEnd(Path.DirectorySeparatorChar) + Path.DirectorySeparatorChar,
                    StringComparison.OrdinalIgnoreCase
                )
            )
            {
                return GameActionResult.Fail(
                    "archive root folder resolves outside the Saves directory; refusing to restore"
                );
            }

            // ── Preserve the current save beside Saves/ (never inside it: the game would list it
            //    as a second save — docs/features/backup.md:112). ─────────────────────────────
            string? rollbackDir = null;
            if (Directory.Exists(targetDir))
            {
                var parent = Directory.GetParent(savesRoot)?.FullName ?? savesRoot;
                rollbackDir = Path.Combine(
                    parent,
                    "Backups",
                    $"{archiveRoot}_{DateTime.UtcNow:yyyyMMdd-HHmmss}"
                );
                Directory.CreateDirectory(Path.GetDirectoryName(rollbackDir)!);
                CopyDirectory(targetDir, rollbackDir);
                Directory.Delete(targetDir, recursive: true);
            }

            await Task.Run(
                    () =>
                    {
                        // ExtractToDirectory restores "{archiveRoot}/..." under savesRoot, i.e.
                        // lands the save back where the game expects it.
                        ZipFile.ExtractToDirectory(backupPath, savesRoot, overwriteFiles: true);
                    },
                    ct
                )
                .ConfigureAwait(false);

            _monitor.Log(
                $"[bridge] restored backup '{bareName}' into '{archiveRoot}'"
                    + (rollbackDir != null ? $" (previous copy: {rollbackDir})" : "")
                    + (status.WorldLoaded ? " [FORCED while a world was loaded — restart required]" : ""),
                status.WorldLoaded ? LogLevel.Warn : LogLevel.Info
            );

            return GameActionResult.Ok();
        }
        catch (OperationCanceledException)
        {
            return GameActionResult.Fail("cancelled", 499);
        }
        catch (Exception ex)
        {
            return GameActionResult.Fail($"restore failed: {ex.Message}", 500);
        }
        finally
        {
            _backupGate.Release();
        }
    }

    /// <summary>
    /// A restorable archive must contain exactly one top-level directory (the save folder).
    /// Anything else — flat files, several roots, an `..` segment — is rejected: we cannot
    /// know where it belongs, and guessing would scatter files into the Saves root.
    /// </summary>
    private static string DetectSingleRootDirectory(ZipArchive archive, string label)
    {
        var roots = new HashSet<string>(StringComparer.Ordinal);
        foreach (var entry in archive.Entries)
        {
            var normalized = entry.FullName.Replace('\\', '/').TrimStart('.', '/');
            if (normalized.Length == 0)
            {
                continue;
            }

            var slash = normalized.IndexOf('/');
            if (slash <= 0)
            {
                throw new InvalidOperationException(
                    $"'{label}' has a file at its root ('{entry.FullName}'); expected a single save folder"
                );
            }

            roots.Add(normalized.Substring(0, slash));
        }

        if (roots.Count == 0)
        {
            throw new InvalidOperationException($"'{label}' is empty");
        }

        if (roots.Count > 1)
        {
            throw new InvalidOperationException(
                $"'{label}' contains {roots.Count} top-level folders ({string.Join(", ", roots)}); "
                    + "only single-save backups can be restored automatically"
            );
        }

        var root = roots.First();
        if (root == ".." || root == "." || root.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0)
        {
            throw new InvalidOperationException($"'{label}' has an unsafe root folder name");
        }

        return root;
    }

    private static void CopyDirectory(string source, string destination)
    {
        Directory.CreateDirectory(destination);
        foreach (var file in Directory.EnumerateFiles(source, "*", SearchOption.AllDirectories))
        {
            var relative = Path.GetRelativePath(source, file);
            var target = Path.Combine(destination, relative);
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.Copy(file, target, overwrite: true);
        }
    }

    private static string SanitizeFileSegment(string value)
    {
        var invalid = Path.GetInvalidFileNameChars();
        var chars = value.Select(c => invalid.Contains(c) ? '_' : c).ToArray();
        return new string(chars).Trim();
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Snapshot (read path) — polled on the game thread, served lock-free to HTTP
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>Immutable view of the world, published once per second from the game thread.</summary>
    public sealed class GameSnapshot
    {
        public DateTimeOffset CapturedUtc { get; init; }
        public bool WorldLoaded { get; init; }
        public string SaveFolderName { get; init; } = "";
        public string FarmName { get; init; } = "";
        public string Season { get; init; } = "";
        public int Day { get; init; }
        public int Year { get; init; }
        public int TimeOfDay { get; init; }
        public string CurrentLocation { get; init; } = "";
        public bool IsEventRunning { get; init; }
        public bool IsFestival { get; init; }
        public string? WhereIsTodaysFest { get; init; }
        public int OnlinePlayerCount { get; init; }
        public List<SnapshotPlayer> Players { get; init; } = new();
        public int BanEntryCount { get; init; }
    }

    public sealed class SnapshotPlayer
    {
        public long Id { get; init; }
        public string Name { get; init; } = "";
        public bool IsOnline { get; init; }
        public bool IsHost { get; init; }
        public string Location { get; init; } = "";
    }

    private volatile GameSnapshot _snapshot = new() { CapturedUtc = DateTimeOffset.UtcNow };

    /// <summary>Last published snapshot. Safe to read from any thread.</summary>
    public GameSnapshot Snapshot => _snapshot;

    /// <summary>
    /// Builds a snapshot. MUST run on the game thread — it enumerates <c>Game1.getOnlineFarmers()</c>
    /// and the ban dictionary, both of which the game mutates during joins/leaves
    /// (upstream makes the same point at ApiService.cs:4667-4668).
    /// </summary>
    public void CaptureSnapshotOnGameThread()
    {
        try
        {
            var worldLoaded = Game1.gameMode == 3 && Game1.IsMasterGame && Game1.player != null;

            var players = new List<SnapshotPlayer>();
            if (worldLoaded)
            {
                foreach (var farmer in Game1.getOnlineFarmers())
                {
                    players.Add(
                        new SnapshotPlayer
                        {
                            Id = farmer.UniqueMultiplayerID,
                            Name = farmer.Name ?? "",
                            IsOnline = true,
                            // Game1.player 在世界加载完成前可能为 null（快照按 tick 采集，
                            // 与世界加载存在竞态），因此不能直接解引用。
                            IsHost = farmer.UniqueMultiplayerID == Game1.player?.UniqueMultiplayerID,
                            Location = SafeLocationName(farmer),
                        }
                    );
                }
            }

            _snapshot = new GameSnapshot
            {
                CapturedUtc = DateTimeOffset.UtcNow,
                WorldLoaded = worldLoaded,
                SaveFolderName = SafeConstant(() => Constants.SaveFolderName),
                FarmName = worldLoaded ? Safe(() => Game1.player?.farmName?.Value ?? "", "") : "",
                Season = SafeConstant(() => worldLoaded ? (Game1.currentSeason ?? "") : ""),
                Day = worldLoaded ? Game1.dayOfMonth : 0,
                Year = worldLoaded ? Game1.year : 0,
                TimeOfDay = worldLoaded ? Game1.timeOfDay : 0,
                CurrentLocation = worldLoaded ? Safe(() => Game1.currentLocation?.NameOrUniqueName ?? "", "") : "",
                IsEventRunning = worldLoaded && Safe(() => Game1.CurrentEvent != null, false),
                IsFestival = worldLoaded && Safe(() => Game1.CurrentEvent?.isFestival == true, false),
                WhereIsTodaysFest = worldLoaded ? Safe<string?>(() => Game1.whereIsTodaysFest, null) : null,
                OnlinePlayerCount = players.Count(p => !p.IsHost),
                Players = players,
                BanEntryCount = Safe(() => Game1.bannedUsers?.Count ?? 0, 0),
            };
        }
        catch (Exception ex)
        {
            // Never let a read-only poll take the game down; the old snapshot stays valid.
            _monitor.Log($"[bridge] snapshot capture failed: {ex.Message}", LogLevel.Trace);
        }
    }

    private static T Safe<T>(Func<T> read, T fallback)
    {
        try
        {
            return read();
        }
        catch
        {
            return fallback;
        }
    }

    private static string SafeConstant(Func<string> read) =>
        Safe(() => read() ?? "", "");

    private static string SafeLocationName(Farmer farmer)
    {
        try
        {
            // The replicated destination is what players see; fall back to the local field.
            return farmer.currentLocation?.NameOrUniqueName ?? "";
        }
        catch
        {
            return "";
        }
    }

    // ════════════════════════════════════════════════════════════════════════════════════════
    //  Shared helpers
    // ════════════════════════════════════════════════════════════════════════════════════════

    /// <summary>
    /// Resolves a player by farmer name, user name, or a numeric unique-multiplayer id.
    ///
    /// [UPSTREAM] ModHelperExtensions.cs:22-30 does name-then-username over
    /// <c>Game1.getAllFarmers()</c>. We add id matching because GamePlatform keys players by id
    /// and a display name is not an identifier.
    ///
    /// While a multiplayer event is running, <c>getAllFarmers()</c> can omit disconnected
    /// players; that is why <c>requireOnline</c> defaults to differing behaviour for kick
    /// (online) vs ban (any known farmer).
    /// </summary>
    private static Farmer? FindPlayerOnGameThread(
        string nameOrId,
        bool requireOnline,
        out string? error
    )
    {
        error = null;

        if (long.TryParse(nameOrId, out var wantedId))
        {
            var byId = Game1.getAllFarmers().FirstOrDefault(f => f.UniqueMultiplayerID == wantedId);
            if (byId != null)
            {
                return byId;
            }

            if (requireOnline)
            {
                error = $"no online player with id {wantedId}";
                return null;
            }
        }

        // [UPSTREAM] name match is Ordinal upstream; we use OrdinalIgnoreCase because an
        // operator typing a name from a dashboard should not fail on case.
        foreach (var farmer in Game1.getAllFarmers())
        {
            if (string.Equals(farmer.Name, nameOrId, StringComparison.OrdinalIgnoreCase))
            {
                return farmer;
            }
        }

        // [REFLECT] user name lookup — ModHelperExtensions.cs:32-35 calls
        // Multiplayer.getUserName(long). We keep the call but resolve it reflectively so an
        // unexpected overload set degrades to "not found" rather than a load-time failure.
        foreach (var farmer in Game1.getAllFarmers())
        {
            try
            {
                Multiplayer? mp = null;
                try
                {
                    mp = Game1.Multiplayer;
                }
                catch
                {
                    // [UPSTREAM] Game1.multiplayer is protected; Game1.Multiplayer is a public
                    // wrapper in 1.6. If neither resolves, username matching is skipped.
                }

                if (mp == null)
                {
                    break;
                }

                var userName = ReflectionHelpers.InvokeMethodLike(mp, "getUserName", new object?[] { farmer.UniqueMultiplayerID }) as string;
                if (string.Equals(userName, nameOrId, StringComparison.OrdinalIgnoreCase))
                {
                    return farmer;
                }
            }
            catch
            {
                // Username matching is best-effort; never let it mask a plain "not found".
            }
        }

        error = requireOnline
            ? $"no online player named '{nameOrId}'"
            : $"no player named '{nameOrId}'";
        return null;
    }

    /// <summary>Game thread only. Counts connected non-host players, disconnect-marked excluded.</summary>
    private static int CountOnlineOthersOnGameThread()
    {
        try
        {
            // [UPSTREAM] OnlineFarmers.cs:31-38 — same predicate as upstream: online farmers,
            // minus the host, minus players already marked as disconnecting.
            return Game1
                .getOnlineFarmers()
                .Count(f =>
                    f.UniqueMultiplayerID != Game1.player.UniqueMultiplayerID
                    && !Game1.Multiplayer.isDisconnecting(f)
                );
        }
        catch
        {
            // If we cannot tell, assume someone is connected — the conservative choice for save.
            return int.MaxValue;
        }
    }

    private static string DescribePlayer(Farmer farmer) =>
        $"{farmer.Name}#{farmer.UniqueMultiplayerID}";

    private struct WorldStatus
    {
        public bool WorldLoaded;
        public string SaveFolderName;
        public string SavesPath;
    }

    /// <summary>Game thread only (reads Constants, which SMAPI populates after the world loads).</summary>
    private static WorldStatus ReadWorldStatusOnGameThread()
    {
        var loaded = Game1.gameMode == 3 && Game1.IsMasterGame && Game1.player != null;
        return new WorldStatus
        {
            WorldLoaded = loaded,
            SaveFolderName = Safe(() => Constants.SaveFolderName ?? "", ""),
            SavesPath = Safe(() => Constants.SavesPath ?? "", ""),
        };
    }
}

/// <summary>Response of POST /platform/event.</summary>
public sealed class EventTriggerResult
{
    public bool Success { get; init; }
    public string? Error { get; init; }
    public int FailureStatus { get; init; } = 400;

    /// <summary>"triggered" | "already-running".</summary>
    public string? State { get; init; }
    public string? Message { get; init; }
}

/// <summary>
/// Reflection helpers. Every one of them throws a DESCRIPTIVE exception on failure so the HTTP
/// layer can report exactly which member could not be resolved instead of a bare NullReference.
/// </summary>
internal static class ReflectionHelpers
{
    private const BindingFlags AnyMember =
        BindingFlags.Public
        | BindingFlags.NonPublic
        | BindingFlags.Instance
        | BindingFlags.Static
        | BindingFlags.FlattenHierarchy;

    /// <summary>
    /// Finds a method by name; a name match may also hit a property getter or a field, because
    /// the reflected target may expose the same concept under either shape across versions.
    /// </summary>
    public static MethodInfo? FindMethod(Type type, string name, BindingFlags flags = AnyMember)
    {
        var method =
            type.GetMethod(name, flags)
            ?? type.GetMethods(flags).FirstOrDefault(m =>
                string.Equals(m.Name, name, StringComparison.Ordinal)
            );
        if (method != null)
        {
            return method;
        }

        var getterName = "get_" + name;
        return type.GetMethods(flags)
            .FirstOrDefault(m => string.Equals(m.Name, getterName, StringComparison.Ordinal));
    }

    /// <summary>
    /// Invokes the best-matching overload of <paramref name="name"/> on <paramref name="target"/>:
    /// prefers a method whose parameters all accept the supplied arguments, and prefers an
    /// instance method when the target is an instance. Throws when nothing matches, listing what
    /// was found, so the error message is actionable on the real instance.
    /// </summary>
    public static object? InvokeMethodLike(object target, string name, object?[] args)
    {
        var type = target.GetType();
        var methods = type.GetMethods(AnyMember)
            .Where(m => string.Equals(m.Name, name, StringComparison.Ordinal))
            .Where(m => m.GetParameters().Length == args.Length)
            .ToList();

        if (methods.Count == 0)
        {
            var seen = string.Join(
                ", ",
                type.GetMethods(AnyMember)
                    .Where(m => m.Name.IndexOf(name, StringComparison.OrdinalIgnoreCase) >= 0)
                    .Select(m => m.Name)
                    .Distinct()
                    .Take(8)
            );
            throw new MissingMethodException(
                $"{type.FullName}.{name} with {args.Length} parameter(s) not found. Similar members: {seen}"
            );
        }

        // Exact/assignable parameter match wins; otherwise try the first and let Invoke's own
        // type coercions (enum<->int, derived<->base) do the work.
        var chosen =
            methods.FirstOrDefault(m => ParametersAccept(m, args))
            ?? methods.FirstOrDefault(m => !m.IsStatic)
            ?? methods[0];

        var instance = chosen.IsStatic ? null : target;
        try
        {
            return chosen.Invoke(instance, args);
        }
        catch (TargetInvocationException tie) when (tie.InnerException != null)
        {
            // Surface the real error, not "an exception was thrown by the target of an invocation".
            throw tie.InnerException;
        }
    }

    private static bool ParametersAccept(MethodInfo method, object?[] args)
    {
        var parameters = method.GetParameters();
        if (parameters.Length != args.Length)
        {
            return false;
        }

        for (var i = 0; i < parameters.Length; i++)
        {
            var value = args[i];
            if (value == null)
            {
                if (parameters[i].ParameterType.IsValueType)
                {
                    return false;
                }
                continue;
            }

            if (!parameters[i].ParameterType.IsInstanceOfType(value))
            {
                return false;
            }
        }

        return true;
    }

    /// <summary>Reads a field or property (public or private) by name; throws when absent.</summary>
    public static object? GetMemberValue(object target, string name)
    {
        var type = target.GetType();
        var field = type.GetField(name, AnyMember);
        if (field != null)
        {
            return field.GetValue(field.IsStatic ? null : target);
        }

        var property = type.GetProperty(name, AnyMember);
        if (property != null && property.CanRead)
        {
            return property.GetValue(property.GetIndexParameters().Length == 0 ? target : null);
        }

        throw new MissingMemberException($"{type.FullName}.{name} (field or property) not found");
    }

    /// <summary>Non-throwing variant used for optional probes.</summary>
    public static bool TryGetMemberValue(object target, string name, out object? value)
    {
        try
        {
            value = GetMemberValue(target, name);
            return true;
        }
        catch
        {
            value = null;
            return false;
        }
    }
}
