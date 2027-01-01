Worldthreader 3.1.0 for 26.2.x is the first release for 26.2.
Please report any issues you encounter to the [issue tracker of worldthreader](https://github.com/2No2Name/worldthreader/issues). As worldthreader likely comes with massive mod compatibility issues, please do not report crashes and issues to other mods' issue trackers before confirming the issue without worldthreader.


## 4.0.0-beta.6+mc26.2 — Worldthreader Reforked

**BETA / EXPERIMENTAL. Unofficial fork. Back up your world.**

### Fixes
- **Exclusive-access termination:** serialize ownership publication, requester registration, release, and termination. Defer ownership restoration on crash until workers have stopped.
- **Shutdown chunk requests:** close tracked off-thread chunk requests at normal shutdown and cancel requests that cannot complete safely.
- **Teleport inbox:** keep stable per-source queues so concurrent destination drains cannot orphan a producer's enqueue. Preserve older unvisited transfers ahead of newer arrivals after an arrival failure.
- **Arrival cleanup:** restore temporary entity arrival context when processing fails and retain unvisited transfers for later handling.
- **Shared state:** include random-sequence accessors in the existing exclusive-access guard and synchronize the shared weak redstone-torch map.
- **26.4 barrier:** use the first matching profiler push for the within-tick barrier injection, preventing an extra Overworld-only barrier.

### Verification
- Candidate suite passed 151/151 tests and `./gradlew build` on 26.2, 26.1, 26.1.1, 26.1.2, 26.3, 26.4, and 26.4.1. The six non-26.2 builds used beta.5 version metadata while compiling the full candidate patch.
- Active server boot and graceful stop passed on 26.2; bounded boot/stop checks passed on 26.1, 26.1.1, 26.1.2, and 26.4.1. The 26.3 and 26.4 builds were compile/test checks only.
- Live command-block and redstone tests exercised both relevant dimensions. They do not establish race freedom.

### Known issues
- A hard-parked worker can prevent the server thread from reaching the shutdown hook. Shutdown cannot safely restore ownership while that worker remains alive.
- Autosave-only entity-transfer durability is not established. A `PENDING` entity-chunk save skip is a source hypothesis and has not been confirmed as the cause of missing live snapshots.
- Real-player portal, passenger, disconnect, and restart transfers still need end-to-end testing.
- Random and redstone live checks do not prove overlapping access or race freedom. The inbox map retains empty queues for historical source keys. Unbounded dimension-key growth is unknown.


## 4.0.0-beta.5+mc26.2 — Worldthreader Reforked

**BETA / EXPERIMENTAL. Unofficial fork. Back up your world.**

### Fixes
- **POI owning-thread:** POI updates run inline only on the level's owning thread; everyone else queues via vanilla `server.execute` (fixes off-owner POI corruption with C2ME workers).
- **Exclusive-access permits:** late reacquire permits are drained and pooled into the shared yielding pool; every requester waits for all N. Two-requester private-credit deadlock fixed.
- **Inactive crash:** null-guard `WorldThreadingManager` in NeutralMob anger handling — `activeAtStart=false` servers no longer crash ticking Endermen (also present in beta.3).
- **Player data attachments:** Fabric data attachments (`Entity.dataAttachments`) are copied to the swapped `ServerPlayer` on dimension change; they were previously lost. UUID-keyed data and Cardinal Components already survived.
- **Player swap skipped when inactive:** single-threaded servers keep the vanilla reused `ServerPlayer` instance.
- **Clean-build fix:** `sourcesJar` now declares its `generateBuildInfo` dependency.

### Features
- **Bounded diagnostics:** `debug/worldthreader/diag.log` (one line per episode, gzip rotation) and `incidents/*.txt.gz`, 20 MB folder cap, commit hash in headers, 512-event per-thread rings written only into incidents. `/worldthreader debug off|basic|detail` live levels, `/worldthreader reload`, detail top-10 exclusive sources. Hang detection: requester ≥2 s, no-progress ≥5 s, JVM-pause labelling — report only.
- **Tick breakdown:** `/worldthreader stats` shows total/cpu/barrier-per-point/exclusive/other plus acquisitions per tick by source; total line now reports `coresBusy` from thread CPU time.
- **`/worldthreader report`:** zip of versions, mod list, debug folder and `latest.log` with IP addresses redacted; review before sharing.
- **Colored in-game output:** `/worldthreader` messages are colored for players, plain text in console/logs.

### Ports in this beta
- 26.1.2 (also booted on 26.1 and 26.1.1), 26.3 (gameplay untested), 26.4.1 (also booted on 26.4). Each jar loads only on versions it was booted on (`fabric.mod.json` ranges).

### Known issues
- 26.3 port: compiles, tests pass, boots — portal/pregen gameplay not yet verified.
- Mixin-added fields on `ServerPlayer` are still lost on swap (only the copied field set survives); cached `ServerPlayer` references held by other mods go stale on dimension change (inherent to the swap).
- Slot-limit experiment (discarded, not in this build): no measured gain at 6/8/12/15 dimensions.
- Rare exclusive-access hang remains possible; watchdog crash after **60 s**; **keep backups.**

## 4.0.0-beta.3+mc26.2 — Worldthreader Reforked

**BETA / EXPERIMENTAL. Unofficial fork. Back up your world.**

### Fixes
- **D1 player dimension-change transient state:** preserve fire, air supply, and fall damage across dimension changes.
- **Shutdown phase:** always clear multi-threaded phase when either tick barrier throws; level add/remove no longer sees a stale phase.
- **Slow-wait diagnostic:** emit one sanitized exclusive-access diagnostic after ~5 s, including `Y`, `R`, `Q`, `k`, `toAcquire`, holder presence, requester role.

### Known issues
- Rare exclusive-access hang; trigger observed: scheduled function callback mid-tick; unexplained; watchdog crash after **60 s**; **keep backups.**
- Other known issues from earlier beta releases remain; no production-stable claim.

## 4.0.0-beta.2+mc26.2 — Worldthreader Reforked

**BETA / EXPERIMENTAL. Unofficial fork. Back up your world.**

### Fixes
- Crash cleanup restores `Level.thread`, `ServerChunkCache.mainThread`, and all owned objects to the Server thread on
  `terminate`, `handleCrash`, `barrierExpired`; uncaught + shutdown route through them; no Fix A/B changes.
- Paused + idle + empty server no longer times out or reports false stalls at **start-of-tick `tickBarrier`**.
  Sliced bounded wait checks `mainThreadIdleOrPaused`; waits inside `tickChildren`, end-of-tick, `withinTickBarrier`,
  and main-inside-tick remain bounded. No locks, hot-path exclusive access, per-tick allocation, or normal tick change.
- A crash could throw a secondary C2ME `Async update chunks` error because thread ownership was not restored; fixed in this build.
- `activeAtStart` remains start-time only.

### Known issues
- A crash can fail the shutdown save, so keep backups.
- **beta.1** could crash an empty paused server after `boundedWaitSeconds`; workaround: raise `boundedWaitSeconds` in
  the config or disable `pause-when-empty-seconds` in `server.properties`.
- Six paused fault-injection hang cases; R-05; R-07..R-10; R-11..R-13; production + other-mod verification not complete.


## 4.0.0-beta.1+mc26.2 — Worldthreader Reforked

**BETA / EXPERIMENTAL. Unofficial fork. Back up your world. Not production-stable without testing. Conflicts with original `worldthreader`.**

### Fixes
- EntityReferenceCache snapshot NPE; construction/cache hardening.
- World-thread release + crash cleanup; startup construction order; barrier `finally`; safe publication.
- Bounded waits + watchdog + stall reports; diagnostics; scoreboard + teleport + other reliability checkpoint fixes.
- Original Fix A/B exclusive-access corrections remain; no Fix A/B redesign.

### Reliability + diagnostics
- `/worldthreader` command suite; per-dimension + main statistics; reset; inactive; watchdog; op2; suggestions.
- Rolling ~1200 + since-start; compute/barrier/exclusive; p95 + EWMA; idle/speedup/share; allocation-free collection.
- Startup compatibility, risky-mod, mixin + thread health diagnostics.

### Behavior changes
- **Renamed** display `Worldthreader Reforked`; Fabric id `worldthreader_reforked`; archive `worldthreader-reforked`;
  resources/mixins/config/logger/thread/watchdog/startup names; Java package unchanged; `/worldthreader` unchanged.
- Conflicts original `worldthreader`. Original `worldthreader:active` read-only migration input only.
- `worldthreader:debug`, `worldthreader:bounded_wait_seconds`, `worldthreader:active` setting removed.
- `config/worldthreader_reforked.json`; `activeAtStart`, `debug`, `boundedWaitSeconds`, `watchdogThresholdSeconds`.
- `activeAtStart` start-time only; restart required; `debug` live per server; `stats` always-on; no gameplay/Fix A/B changes.

### Known issues
- Six paused fault-injection hang cases; R-05; R-07..R-10; R-11..R-13; full hang matrix `CONTROL-A/B/C`, jcstress per-test,
  production retest, large-modpack/C2ME/Ledger/other-mod interactions, real old-world restart, full per-tick baseline + `%`,
  no performance benchmark claims. Ledger + other non-participants see mid-tick state. No DimThreads code.

### Credits
- Original Worldthreader by **2No2Name**, MIT `https://github.com/2No2Name/worldthreader`; modifications **1Chael**;
  inspiration DimThreads family; AI-assisted. Original copyright retained. Unofficial + unaffiliated.


## Unreleased
- Verification `feat/commands-stats`: **88 test-METHODS / 0**; `clean build`; jcstress; smoke; startup stress once. `DimensionStats.recordTick` **32 ns + 0 B/op** measured; full per-tick `%` **UNVERIFIED**.
- **New `/worldthreader` command** (op level 2): `info`, `active`, `debug`, `stats`, `stats reset`, `stats <dimension>`, `watchdog`, `help`; snapshots + suggestions + inactive.
- **Per-dimension + main timing stats**, always on, no per-tick allocation; rolling ~1200 + since-start; compute/barrier/exclusive + p95/EWMA; `stats reset`.
- **Gamerule replacement:** `worldthreader:active` / `worldthreader:debug` removed (`worldthreader:active` retained read-only for one-time migration); `worldthreader:bounded_wait_seconds` removed. `config/worldthreader.json`: `activeAtStart`, `debug`, `boundedWaitSeconds`, `watchdogThresholdSeconds`. `/worldthreader active` saved next-start only; `debug` live. Legacy `worldthreader:active` read once only if no new config.
- Fix `EntityReferenceCache.snapshot()` NPE on every `EntityReference` creation path; reject null cache publication; safe vanilla fallback + one rate-limited warning; regression tests. No Fix A/B.
- Fix data races: scoreboard persistence; teleport inbox; thread startup; entity references.
- Fix freeze: non-world threads no longer take exclusive access; Fix A warning names caller.
- Crash cleanup: world threads release state on crash; startup construction order; uncaught-thread reporting.
- Bounded waits: `worldthreader:bounded_wait_seconds`, default **60**, expiry writes stall report + existing crash.
- `worldthreader:active`: start-time only; live change logs/reminds; restart to apply.
- Startup race + safe-publication; stall watchdog quiet logs + full report file.
- Known issues: six paused fault-injection hang cases unverified; non-participant threads (e.g. Ledger) see mid-tick state.

## Changes
- Update to 26.2
- **`worldthreader:active` is now start-time only.** It is read once at server
  start and fixed for that server's lifetime. Changing it at runtime does not
  switch modes. It takes effect after restart. Runtime `/gamerule
  worldthreader:active ...` emits one log line (`worldthreader:active changed to
  X; takes effect after restart; running as Y`) + player chat; nothing else
  changes. Existing worlds saved `active=false` start single-threaded. 
  No new `worldthreader.json`. No Fix A/B change. `terminate` stays for shutdown,
  crash, level add/remove. Startup report prints `effectiveMode` and
  `savedGameruleDiffers`.

## Fix B + Fix A (exclusive-access hang hardening; Minecraft 26.2 / Worldthreader 3.1.0)

- **Fix B (not hot path):** `terminate()`/`handleCrash` poison + release `yieldingLevels`,
  `reacquireLevels`, `threadWithExclusiveWorldAccess`, reset `threadsRequestingExclusiveWorldAccess`;
  parked threads wake and exit. No bounded-wait reclaim, no `synchronized` added, no auto-fallback.
- **Fix A (decision (b)):** only participants (world thread OR main server thread) may take exclusive
  access, and only via the six injected getters `getAllLevels`, `overworld`, `getPackRepository`,
  `getCommandStorage`, `getCustomBossEvents`, `getFunctions`. Non-participant -> vanilla
  non-exclusive; one rate-limited warning + caller stack. Scoreboard unchanged (+diagnostics).
- **Tradeoff:** non-participants may see mid-tick state; nothing auto-disabled.
- **No** gameplay change, no save-format change, no `worldthreader:active`/`worldthreader:debug`
  change, no `active=false` change, `worldthreader.mixins.json` 71 unchanged.

## Closeout (test-only + docs; Fix A/B untouched)
- `between-within-tick-barriers` 5x/dim **CLEAN_EXIT** (was harness-`HANG`); **H-01 disproven for that phase**.
- `Scoreboard$ScoreAccessMixin` 71/70 explained + forced-apply test; `active=false` proof test; log-appender noted; **STATIC_ANALYSIS.md**.
- tests **39/0**; build; jcstress (`@JCStressTest`=1, BUILD SUCCESSFUL); spotbugs; smoke. no `synchronized`/locks; no prod behavior change; no push; `plan.md`.

## Final round
- no Fix A/B; §1 partial (timeout); §3 real-server proof; injectable-sink test not added; counts. no push; `plan.md`.
