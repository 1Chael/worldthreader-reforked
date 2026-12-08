# DimThreads vs Worldthreader — analysis only

No production code. No Fix A/B. No `active` change. No locks/exclusive. No push. `plan.md`. 

## Licensing

- **Worldthreader `port/26.2`: MIT** `LICENSE`. 
- **Original DimensionalThreading `WearBlackAllDay`: MIT**. **`ynf-mc/DimensionalThreading`: MIT**, currently `sand-duper-fix`. 
- **SrRapero720/dimthreads** (user-suggested reforked): artifact **LGPL-3.0**; README says MIT conflict. **CCr4ft3r** `DimensionalThreading-Reforged`: **LGPL-3.0**. Read-only; **no code/structure copied**. No attribution transfer needed. Any future reuse must preserve copyright + license, choose correct license, confirm MIT vs LGPL, get approval. 
- Source read: **SrRapero720/dimthreads** `me.srrapero720.dimthread`, 8 active mixins + `IntegerValueAccessor`; `MinecraftServerMixin`, `ThreadPool`, `ServerManager`, `DimConfig`, `DimThread`, `LevelMixin`, `EntityMixin`, `ServerChunkCacheMixin`, `RedstoneWireBlockMixin`, `ChunkEventListener`, `ILevelMixin`; plus original **WearBlackAllDay**. 

## Thread + barrier model

| Aspect | **DimThreads** | **Worldthreader** | Reliability / perf / compat consequence |
|---|---|---|---|
| Model | **Pool**, `ThreadPoolExecutor`, default one dimension per thread, `threadCount`; not necessarily one thread per dimension if `threadCount<dimensions`. `CONFIRMED SrRapero...ThreadPool.java`, `ServerManager`. | **One `worldthreader_minecraft:<dim>` `Thread` per `ServerLevel`, no pool reuse.** `CONFIRMED WorldThreadingManager` L61-93; `WorldThreadSet`. `active`. | WT stronger per-dim independence; DimThreads `threadCount` vs `DimensionCount+1`. |
| Start barrier | `pool.execute`; `activeCount` `IntLatch`; `CountDownLatch`, `increment` replaces latch + `decrement`, `waitUntil`, `notifyAll`. `CONFIRMED`. | `Phaser tickBarrier`, `withinTickBarrier`, `register` per world + main; `tickBarrier`, `withinTickBarrier`. `CONFIRMED`. | Both park main until worlds. WT `Phaser`, DimThreads `IntLatch`. |
| End barrier | `pool.awaitCompletion` `waitUntil(activeCount==0)`. **active count released `finally`, but barrier not separately released per phase; no hard timeout.** `CONFIRMED`. | `tickBarrier`, `withinTickBarrier`, barrier `releaseLevel/reacquireLevel`, `tryGiveAway`, `threadingSafePoint`. `FaultInjection`. `CONFIRMED`. | DimThreads `activeCount` can release but task cancellation/deadlock still; WT explicitly hardens Fix B poison + crash. |
| Main while waiting | main server `tickChildren` parked in `awaitCompletion`. `CONFIRMED`. | main parked `tickBarrier`; `setMultiThreadedPhase`. `CONFIRMED`. | Hang in any world hangs all; WT added watchdog + handler (not timeout auto-fallback). |
| `finally` | `ThreadPool.execute` **wraps task run `try/finally activeCount.decrement`.** `CONFIRMED`. `DimThread.swapThreadsAndRun` restores `mainThread` **only after `task.run`, no `finally`!** `CONFIRMED`. | `ServerWorldTicking` `tickThreaded` no outer per-dim `finally` shown; `multiThreadWorldLoop` `finally setMultiThreadedPhase(false)`; `PlayerListMixin` `finally`; `barrier`. `CONFIRMED`. | **Reliability finding:** DimThreads `swapThreadsAndRun` must `try/finally`; WT check `barrier` `finally`. |
| Crash | `catch Throwable` around `level.tick`, stores one `CrashInfo`, **post-tick hooks run**, after wait `crash()`. `CONFIRMED`. `DimConfig.IGNORE_TICK_CRASH` + `dimthread_skip_crashing` docs, experimental **world corruption**; optional `CrashInfo.report` + skip. **SrRapero source key `IGNORE_TICK_CRASH`, not gamerule `dimthread_skip_crashing`.** | `delegateCrash` `handleCrash`; `terminate`; `WorkerFailureBreaker` separate PW only? `handleCrash`. `Fix B poison`. `worldThread` handler. No per-dim safe fallback. | WT safer default; DimThreads optional skip can trade correctness. |
| Hangs | No `awaitCompletion(timeout)`, no per-dim health. `waitFor` restores interrupt? catches `InterruptedException` + printStackTrace, no rethrow. No `slow-construct`. `CONFIRMED`. | `StallWatchdog` reports stalls + deadlocks + phases; `slow-construct` test. Fix B `terminate`. No bounded wait/auto recover. `CONFIRMED`. | WT better diagnosis, but not safe recovery. |
| Crash containment | One `CrashInfo`, shared `AtomicReference`; only one `set`, server crash unless optional `IGNORE_TICK_CRASH`. | Whole server `handleCrash`, no per-dimension quarantine. | Neither safe per-dimension recovery; DimThreads optional experimental skip. |

## Shared state

| State | DimThreads | Worldthreader | Consequence |
|---|---|---|---|
| `mainThread` ownership | `IMutableMainThread`, `Level`, `ServerChunkCache`, `DimThread.swapThreadsAndRun`, `swapOn...` not; `Level.mainThread` + `ServerChunkCache.mainThread`. **`isSameThread`, `threadCheck`, `getBlockEntity`, `Level.thread`, exception checks** rely on `mainThread`. | `ThreadOwnedObject`, `setOwningThread`, `ThreadHelper.swapOnMultithreadTickStart`, `swapOnMultithreadTickEnd`, `ThreadLocals`, `MinecraftServerExtended`, Fix A. `CONFIRMED`. | Both swap ownership; DimThreads checks name `DimThread.owns` "fragile". WT deeper `Level` + `ServerChunkCache`. |
| Levels | `Level`, `ServerChunkCache`, `MinecraftServer`, `Entity`, `RedstoneWireBlock`, `ServerLevel` tick removed. | `ServerLevelMixin`, `ServerChunkCacheMixin`, `Entity*`, `MinecraftServer`. | WT more invasive. |
| Cross-dimension | No real `TeleportedEntityInfo`, portal, `PlayerList`, `EntityReference`, `failedTeleports`. **Dimension change from other thread simply vanilla throws or misbehaves; known portal crash.** | Full `dimension_change`; `TeleportInbox`; `TeleportedEntityInfo`; `PlayerList`; `ServerPlayer`; `EntityReference`; `failedTeleports`; `recoverFailedTeleports`; `PLAYER_SWAP_4_LEVEL`. **Cross-dim queue + recover.** | WT does what DimThreads doesn't. |
| Scoreboard | **No `Scoreboard`, `PlayerScores`, `Objective`, teams.** `ScoreboardCommand` not in DimThreads. | 9 `threadsafe_scoreboard.*` incl teams, atomic arithmetic, `ServerScoreboard`, `ScoreboardSaveData`. | WT advantage; DimThreads conflict. |
| Block entities | `ServerChunkCache`, `ChunkEventListener` (non-MCI `ChunkEventListenerMixin` snippet doesn't list vanilla target; active `mi_405388` third-party). No broad BE lock. | `ServerChunkCache`, `ServerLevel`, `POI`, block behavior, `CarvedPumpkin`, etc. `PersistentEntitySectionManager`. | WT broader. |
| Random | No explicit random sync. | `core.ServerLevelMixin`, threadsafe entity info; not full RNG proof. Both need test. | UNVERIFIED. |
| POI | No `ServerLevel POI`. | `threading_compatibility.fixes.poi.ServerLevelMixin`, `Sensor`, `PlayerData`, etc. | WT advantage. |
| Lighting | No lighting-specific mixin. | `thread_ownership`, `ServerChunkCache`; no explicit LightEngine safety found. Neither proven. | UNVERIFIED. |
| Commands/functions | No general command mixins; `IntegerValueAccessor`, scoreboard only. | `Gamerule`, `Weather`, `Whitelist`, `WorldBorder`, `Scoreboard`, `DedicatedServerConsole`, `MinecraftServer`. **No `functions` mixin found.** `ServerLevel` scheduled events. | WT broader commands; function execution `Fix A` warning evidence (Ledger). |
| Entity lists | `Entity` + `PersistentEntitySectionManager` not in DimThreads active list. | `Entity*`, `PersistentEntitySectionManager`, `EntityReference`, `EntityLookup`, `ServerLevel`. | WT advantage. |

**DimThreads active vanilla classes** `CONFIRMED dimthread.mixin.json`: `Entity`, `Level`, `GameRules.IntegerValue`, `MinecraftServer`, `RedStoneWireBlock`, `ServerChunkCache`, `GameRules.BooleanValue`. `IntegerValueAccessor`. **Not ServerLevel.** `ServerChunkCache`. **8 + accessor.** `ChunkEventListenerMixin` active target `aztech.modern_industrialization...` not vanilla. 
**Worldthreader active** `worldthreader.mixins.json`: **71**. List preserved `git show`/file; key groups listed. 

## Lifecycle

- **DimThreads runtime `ACTIVE` + `THREAD_COUNT`.** `ServerManager`; `setActive`; `setThreadCount`, shutdown+restart pool if active count 0; throws `ConcurrentModificationException` in wrong phase; shutdown `pool.shutdown`, `clear`. `active` semantic differs; **WT `active` start-time only.** 
- **Worldthreader `active`** read once at server start. `worldthreader:onLevelAddedOrRemoved` terminate/null on level add/remove; `shutdown`; `terminate`. No per-tick. `syncDebugFlag`. 
- **Reload** DimThreads shutdown `clear`, but no full world restore proof. WT restart integrated server `MinecraftServerMixin` per-server. 

## Failure evidence from real `latest.log` + `evidence.log`

- `evidence.log` (14:28...): NPE `exclusiveAccess null`, server watchdog crash. **But current repo has startup constructor-order fix committed** `242ee72`. Evidence predates patch. 
- `latest.log` L590+ `Worldthreader stall watchdog`, `barrier-arrive`, `tickBarrier registered=4 arrived=3 unarrived=1`, `withinTickBarrier registered=3 arrived=0`, `holder=null`, `threadsRequesting=0`, `yieldingLevels=3`, `reacquireLevels=0`, `phase=barrier-arrive`. `docs/audit/DIMTHREADS_COMPARISON_LOG_EXTRACT.txt`. **Confirms hang mode; not proof new cause.** 

## Benchmark status

**UNVERIFIED.** No fixed-seed 26.2 `vanilla` vs WT `HEAD`, 5 runs, same world, MSPT mean/p95/max, barrier wait, exclusive, imbalance. Not run; no fabricated numbers. Requirements ready: synthetic per-dimension entity storm, Spark/JFR, `StallWatchdog`. 

---

# Ranked proposals (no implementation)

## A. Reliability

1. **WT `try/finally` + barrier cancellation/failure recovery** — `barrier`, `withinTickBarrier`, `releaseLevel`, `reacquireLevel`, `setMultiThreadedPhase`, `handleCrash`. CONFIRMED Fix B poison + handler; INFERRED remaining. Benefit high; risk high. Red barrier test + injected exception. **No new lock; approval needed.**
2. **Per-world-thread health + stall watchdog upgrades** — exists. Propose `WAITING/RUNNING/CRASHED/QUARANTINED`, first exception, phase durations. Benefit diagnosis; low risk. Source + log test. Safe investigation; world `CRASHED`. 
3. **Bounded waits with safe `terminate`, no auto-fallback** — `handleCrash`. CONFIRMED no timeout. Benefit avoid 60s; risk hangs vs corrupt. Red hang test. **Approval needed** (failure policy). 
4. **DimThreads `swapThreadsAndRun` `finally`** not WT code; not proposed WT. 
5. **Optional per-dimension crash containment / `skipCrashing`** — DimThreads experimental **world corruption**. CONFIRMED. Benefit uptime; risk correctness. S8. **No implementation; approval.** 
6. **Crash-safe `PlayerList` + dimension queue recovery** exists; test `failedTeleports`, `PLAYER_SWAP_4_LEVEL`, `PlayerData`. 

## B. Performance

1. **Measure WT barrier vs per-dimension work first** — `barrier`, `tickBarrier`, `withinTickBarrier`, `progress`. Real `latest` stall. No claim. 
2. **Balance slowest dimension; inspect overworld** — `registered=4 arrived=3 unarrived=1`, `arrived=0`. `threadCount` DimThreads. 
3. **Reduce `ExclusiveAccess` contention** — `threadsRequesting`, `yieldingLevels`, `reacquireLevels`, `threadWithExclusiveWorldAccess`. **No new locks**; measure only. 
4. **Chunk-load imbalance** — `ServerChunkCache.getChunk` JFR top frame in separate PW profile; not claim. 
5. **No hot-path allocation** — `barrier` no new; proposals avoid. 

## C. Compatibility

1. **Mixin slim + essential/optional split** — 71 WT vs 8 DimThreads. `Core`, `Exclusive`, `Dimension`, `Scoreboard`, `Entity`, `POI`, `Commands`, `Compat`. No reduction safe. 
2. **Fewer hard `require=1` injections or `WrapOperation`** — `COMPATIBILITY_MATRIX`, `ForeignMixinScanner`. 
3. **Known conflicts** C2ME (WT listed; real crash after active runtime toggle now removed; not retested), Lithium, Ledger (Fix A; player teleport stale `+wt1` local separate; not WT), EC, Carpet, Spark, POI, Arcade, Modern Industrialization. **Scoreboard** DimThreads no help. 
4. **Mod guidance** C2ME/Lithium/Ledger/EC/Carpet/Spark. 

See `IMPROVEMENT_PROPOSALS.md`. 
