# Hang / deadlock / livelock audit — Worldthreader 26.2

Generated for **Step 1 + Step 2**. Every blocking site found by scanning `src/main` (`rg`) and,
where the mod redirects vanilla, by reading vanilla bytecode in the 26.2 merged jar
(`javap -p -c`, not 26.3). Classifications use `PROVEN`/`STATIC`/`SUSPECTED`/`UNVERIFIED`
findings and the hang classes `DEADLOCK-POSSIBLE`, `LIVELOCK`, `STARVATION`, `UNBOUNDED-WAIT`,
`SAFE`. No fixes are applied here; see `PROGRESS.md`.

---

## 0. Threads involved

- **Main thread** (`MinecraftServer`, `minecraft-server`/`Server thread`): runs `tickChildren`,
  calls `worldThreadingManager.tickBarrier()` twice, is also a `BlockableEventLoop`.
- **Per-dimension world threads** (`worldthreader_<dimension>`): created in
  `WorldThreadingManager` constructor; body `ServerWorldTicking.runWorldThread`. Registered
  parties on both phasers; own a `ServerLevel` + `ServerChunkCache` (via ownership swap).
- **Vanilla worker pools** (`Util.backgroundExecutor`, `ForkJoinPool.commonPool`, `ChunkIO`,
  light engine workers, `ServerChunkCache.MainThreadExecutor`): the mod adds no blocking use;
  vanilla chunk futures may depend on these.
- **Crash/shutdown paths** run on the calling world thread (`handleCrash` synchronized).

---

## 1. Inventory of every blocking / waiting site

### 1.1 Mod-owned primitives (`common/thread`)

| Location | Construct | Waits for | Who releases | Timeout | Threads | If releaser dies/throws |
|---|---|---|---|---|---|---|
| `WorldThreadingManager.tickBarrier` (P) | `Phaser` | all parties `arrive` | every party; `forceTermination` on crash/stop/level-change | **no** | main + N world | **STATIC DEADLOCK-POSSIBLE**: a party that throws before `arrive`, or dies, hangs others; `handleCrash`/`terminate` force-terminate, but parties already inside `awaitAdvance` that were never going to arrive are woken by termination; a party that *never calls* `tickBarrier()` is not woken. See §2a. |
| `WorldThreadingManager.withinTickBarrier` (P) | `Phaser` | all N world threads `arrive` | every world thread; `forceTermination` on crash/stop | **no** | N world | **STATIC DEADLOCK-POSSIBLE**: `withinTickBarrier()` calls in `tickThreaded` are **not in `finally`**; a `Throwable` skips remaining barriers, then `handleCrash` force-terminates; a world thread dying *before* `delegateCrash`, or `withinTickBarrier()` itself throwing, can leave others blocked; `mainThread` is not a party here. See §2a. |
| `WorldThreadingManager.yieldingLevels` (S) | `Semaphore(0)` | all `numberOfLevels()` permits minus reclaimable `reacquireLevels` permits | `releaseLevel`, `tryGiveAwayExclusiveWorldAccess`, `terminate`-ish reset in `handleCrash`, `threadingSafePoint` | **no** (`acquireUninterruptibly`) | requesting thread + level threads | **UNBOUNDED-WAIT / DEADLOCK-POSSIBLE**; `acquireUninterruptibly` ignores interrupts; if a releaser dies before `release`, no permit → hang. `waitForExclusiveWorldAccess` documents this. See §2b/§2h/R-14. |
| `WorldThreadingManager.reacquireLevels` (S) | `Semaphore(0)` | `release` permits on `tryGiveAwayExclusiveWorldAccess` | holder | **no** | holder + waiting reacquirer | `reacquireLevel` `acquireUninterruptibly`; if holder dies before releasing → hang. `handleCrash` `forceTermination`s phasers but **not** semaphores; it does `removeIf` + `join(1000)`, no `release`. See §2a/§2b. |
| `WorldThreadingManager.threadWithExclusiveWorldAccess` | `AtomicReference<Thread>` | CAS-free `get`/`set`; reentrancy by `thread == currentThread` | `tryGiveAwayExclusiveWorldAccess`, `handleCrash` | n/a | all | `setOwnershipOfAllThreadOwnedObjects` called by holder; if holder dies without `tryGiveAwayExclusiveWorldAccess`, ownership stays → `isSameThread`/ownership checks break; `delegateCrash` calls `tryGiveAwayExclusiveWorldAccess`. See §2d. |
| `WorldThreadingManager.threadsRequestingExclusiveWorldAccess` | `AtomicInteger` | inc before acquire; dec in `tryGiveAwayExclusiveWorldAccess` | same thread | n/a | all | must be balanced; `handleCrash` does **not** reset it; `terminate` `forceTermination`s phasers only. See §2b/R-14. |
| `WorldThreadingManager.synchronized handleCrash` | monitor | other `handleCrash` callers | exits method | **no** (monitor) | any number of world threads + main | `synchronized` on a thread that itself is mid-`join(1000)`; re-entrant on same thread. Not a `synchronized` hot path (crash only). See §2a. **STOP-AND-ASK** rule doesn't trigger (not a *new* lock on a hot path; existing). |
| `WorldThreadingManager.terminate` | `Phaser.forceTermination` | n/a (wakes) | n/a | n/a | called on level add/remove, `stopServer`, replacement | `terminate()` doesn't drain/join; called while threads may still be in `barrier()` (R-08). See §2i. |
| `WorldThreadSet.startAll` / register | `Thread.start()` | n/a | happens-before | n/a | main → world | (R-01 fixed). `startAll` once; register-after-start throws. |
| `WorldThreadingManager.releaseLevel` / `reacquireLevel` | semaphore | `release`/`acquire` | see above | no | level threads | `IllegalCallerException` if not a world thread; not in `finally`. See §2a. |
| `WorldThreadingManager.threadingSafePoint` | semaphore | `threadsRequestingExclusiveWorldAccess>0` then `release`+`reacquire` | self + holder | no | level threads | `reacquireLevel` unbounded. |
| `WorldThreadingManager.tryGiveAwayExclusiveWorldAccess` | semaphore + `reacquireLevel` | `threadsRequestingExclusiveWorldAccess` | self + requesters | no | holder | called from `barrier`, `delegateCrash`. |
| `WorldThreadingManager.ensureExclusiveScoreboardAccess` | `waitForExclusiveWorldAccess` | exclusive | safe point | no | scoreboard callers | scoreboard ops on a world thread take exclusive; **nested** with another exclusive request on same thread is reentrant, but across threads see §2b. |
| `WorldThreadingManager.waitForExclusiveWorldAccess` (used by `exclusive_world_access` mixins, `fixes/entity_reference`, `CrossDimensionLookup`, scoreboard) | semaphores | `toAcquire` permits | releasers at safe points | **no** | requester + level threads | **STATIC DEADLOCK-POSSIBLE** §2b. `noDebug` only silences logging. The javadoc itself says deadlocks may be possible. |
| `ThreadHelper.swapOnMultithreadTickStart/End` | plain `setOwningThread` | n/a | itself | n/a | world thread | `IllegalStateException` if `mainThread != owner`; **not in `try/finally`**; a throw after partial swap + before a barrier → hang. See §2a/§2d. |
| `ThreadOwnedObject.worldthreader$setOwningThread` | plain `volatile`? field | n/a | see thread_ownership mixins | n/a | mutated by holder/main | `Level.thread`, `ServerChunkCache.mainThread` mutated; visibility relies on phaser/semaphore edges + `setOwnership…`. R-05. |
| `ThreadLocals.*` | `ThreadLocal` | n/a | `remove` only in `EntityMixin`, `PlayerListMixin`, `ServerWorldTicking`; `NETHER_PORTAL_POSITION_INFO` `remove` in `EntityMixin` | n/a | per world thread | §2j; `WORLD_THREAD_MINECRAFT_SERVER_ACCESS.remove` in `finally`-less tail of `runWorldThread`; `PLAYER_SWAP_4_LEVEL` `remove` on `@Share`-wrapped paths (mixin-extras `@Share` uses ThreadLocal internally); stale `NETHER_PORTAL_POSITION_INFO` if `getTeleportTarget`/`getPortalPosition` not balanced. UNVERIFIED. |
| `ServerWorldTicking.runWorldThread` | loop + `tickBarrier` | barrier | self | no | world thread | `tickBarrier()` not in try; exception in `tickBarrier`/`swap*` kills thread; `releaseLevel()` + `ThreadLocal.remove` at end not in `finally`. See §2a. |

### 1.2 Vanilla blocking reached because world threads run ticking

| Location | Construct | Waits for | Who releases | Timeout | Mod interaction | Classification |
|---|---|---|---|---|---|---|
| `BlockableEventLoop.managedBlock` (26.2 bytecode) | loop `pollTask` + `waitForTasks` (`Thread.yield` + `LockSupport.parkNanos(100_000)`); `blockingCount` inc/dec in `try/finally` | `BooleanSupplier` | supplier + tasks run via `pollTask` on **this** executor | **no** (only `parkNanos(100µs)` chunks) | called by `ServerChunkCache.getChunk/getChunkFuture`; on a world thread `MainThreadExecutor.isSameThread()` depends on `mainThread` which **the mod mutates**; if awaited future completion is queued to a `mainThreadProcessor` whose `mainThread` ≠ current, tasks run only on that owner. See §2c/§2d/§2e. | **UNVERIFIED DEADLOCK-POSSIBLE** |
| `BlockableEventLoop.executeBlocking` | `submitAsync(...).join()` | task queued+run on this executor | `shouldRun`/`isSameThread` | **no** | mod doesn't call it; vanilla `ServerChunkCache` uses `execute`, not `executeBlocking`, on `mainThreadProcessor`. `relayDelayCrash` is `static synchronized`. | UNVERIFIED |
| `BlockableEventLoop.submit(...).join/get`, `CompletableFuture` inside vanilla | `CompletableFuture.join` | completion | producer | **no** | world thread can call; no `orTimeout`. §2e. | **UNBOUNDED-WAIT** UNVERIFIED |
| `MinecraftServer` `execute`/`submit` + `tickBarrier` | main parked at phaser | tasks run on main `pendingRunnables` | main `runAllTasks`; but main is **not inside `runAllTasks`** while at `tickBarrier` | no | **§2c main-thread handoff**. Mod's `exclusive_world_access` mixin *adds* `waitForExclusiveWorldAccess` inside `getAllLevels/getLevel/overworld/...`, which are called by world threads; a world thread calling `getAllLevels()` acquires exclusive while **main is parked at `tickBarrier`**. Is main a party holding `yieldingLevels` permits? main `releaseLevel()` in `barrier()`. Need runtime proof. | **STATIC DEADLOCK-POSSIBLE** UNVERIFIED |
| `ServerChunkCache` `mainThreadProcessor` + `mainThread` | `MainThreadExecutor` `getRunningThread()` returns mutable `mainThread` | queued `Runnable`s | `mainThread`; `pollTask` only runs if `shouldRun` (`isSameThread`) | no | **`thread_ownership/ServerChunkCacheMixin` makes `mainThread` mutable and ownership swap reassigns it to the world thread during the tick!** Then `MainThreadExecutor.isSameThread()` on the world thread is true, `on main` false. But `ServerChunkCacheMixin` (`debug`) reads `mainThread`. §2d/§2e. Vanilla `getChunk(load=true)` + `managedBlock` on a world thread; awaited completion tasks submitted to `mainThreadProcessor`. | **UNVERIFIED DEADLOCK-POSSIBLE** (mod changes `mainThread`!) |
| `ChunkMap` / `ServerChunkCache.getChunkFuture`, ticket/distance-manager, `ChunkStatus` | `CompletableFuture`, `managedBlock`, latches inside vanilla | chunk futures; main-thread mailbox | chunk pipeline + `mainThread` | no | world threads tick chunks; `serverChunkCacheMixin` `getChunk`/`getChunkFuture` **wrapped** by `debug/ServerChunkCacheMixin` + `thread_ownership` + `core/ServerChunkCacheMixin`. No new blocking added. | §2e UNVERIFIED |
| Vanilla `ServerLevel`/`Entity` `server.isSameThread` / `assertOnServerThread` checks | `isSameThread()` → may `execute(...)` + block | main `pendingRunnables` | main | no | **§2d**; on a world thread `isSameThread()` false (or **true for its own `ServerChunkCache`/`Level` because `mainThread`/`thread` is swapped to the world thread!**). Vanilla `ServerLevel` is created on main; `Level.thread` swapped by `WorldMixin`. | **UNVERIFIED** |
| `BlockableEventLoop.relayDelayCrash` / `delayCrash` | `static synchronized` | other callers | exit | no | not touched | SAFE-ish |
| `Thread.sleep`, `LockSupport.park*`, `onSpinWait`, busy-wait in `src/main` | none found in mod | — | — | — | only `parkNanos` is inside vanilla `waitForTasks`. | SAFE (mod adds none) |
| `Thread.join` | only `WorldThreadingManager.throwCrashIfPresent` `join(1000)` twice | `!isAlive`; `removeIf` | timeout **1000 ms** | **yes (1000ms)** | crash path. **R-14**: `acquireUninterruptibly` in `waitForExclusiveWorldAccess` during crash is **unbounded** and not woken by phaser `forceTermination`. | §2a/§2i/R-14 |
| class static initializers | Minecraft `Bootstrap`, `ModGameRules.registerGameRules`, `ThreadLocals.withInitial`, `BlockableEventLoop` static sync | once per JVM/classloader | JVM class-init lock | no | world threads created **after** mod init; `WorldThreaderMod.initializeBeforeThreading` called in `WorldThreadingManager` ctor (`Blocks.*` init hooks). §2j. | UNVERIFIED |
| `Future.get/join`, `ForkJoinPool.commonPool`, `Util.backgroundExecutor` | vanilla | chunk/lifecycle tasks | pool | no | §2f. | UNVERIFIED |
| `wait`/`notify` | none in mod (grep) | — | — | — | `Phaser`/`Semaphore` used instead. §2g `if`-vs-`while` around mod waits: **none**; mod has no hand-written `wait`. `if` around `semaphore` not applicable. CAS retry uses `for(;;)`. `EntityReferenceCache` `if(compareAndSet) continue`. | SAFE for mod; `Phaser.awaitAdvance` rechecks phase internally; `Semaphore.acquire` is safe; `threadsRequestingExclusiveWorldAccess` reads are advisory. |

---

## 2. Step 2 answers (a–j)

### 2a. Barrier liveness
**Question:** A world thread throws, is interrupted, or dies mid-tick. Does the barrier still count it? Is arrive/deregister in a `finally`?

**Evidence.**
- `ServerWorldTicking.tickThreaded` wraps tick body in `try { …withinTickBarrier()s… } catch (Throwable) { delegateCrash(...); }`. **The `withinTickBarrier()` calls are not in `finally`.** A `Throwable` before a barrier skips the rest; `delegateCrash` then `tryGiveAwayExclusiveWorldAccess()` + `handleCrash`.
- `handleCrash` (synchronized): `tickBarrier.forceTermination()`, `withinTickBarrier.forceTermination()`, `worldThreadSet.removeIf(join(1000)→!alive)`, second `forceTermination`, `withinTickBarrier.forceTermination()`, rethrow `ReportedException`. (R-08: `crashReport` etc.) It does **not** `register`/`deregister` phaser parties (registered once in ctor; removed never), and does **not** reset `yieldingLevels`/`reacquireLevels`/`threadsRequestingExclusiveWorldAccess`.
- `terminate()` `forceTermination`s both phasers; called on `stopServer`, `worldthreader$onLevelAddedOrRemoved`, `replaceWorldThreadingManager`. Not `synchronized`; not `try/finally`.
- `runWorldThread`: `tickBarrier()` not in try. `swapOnMultithreadTickStart` and `swapOnMultithreadTickEnd` are **outside** `tickThreaded`'s try. `worldThreadingManager.releaseLevel()` + `ThreadLocals.remove` at end not in `finally`.
- `WorldThreadSet.register`/`startAll`: registered once; R-01 fixed. `numberOfLevels` used for `toAcquire`; must match registered parties; `removeIf` on crash shrinks `worldThreadSet` but **phaser parties are not re-`register`/`deregister`** after `forceTermination` (fine since terminated). 
- `Phaser.awaitAdvance` returns negative after `forceTermination`; `barrier()` returns negative → `continueMultithreading=false`. But a party that **throws inside `tickBarrier()` itself** (e.g. `releaseLevel` `IllegalCallerException`, `reacquireLevel`...) is not converted.
- **Classification:** `STATIC DEADLOCK-POSSIBLE`. Concrete interleaving: `swapOnMultithreadTickStart` throws `IllegalStateException("Failed to swap thread exclusive access!")` because ownership isn't `mainThread` (e.g. another thread holds exclusive and already swapped it, or a previous swap didn't roll back). Thread does **not** reach `tickThreaded` try, does **not** call `delegateCrash`, does **not** call `handleCrash`, does **not** `forceTermination`, does **not** `releaseLevel`. Other N-1 world threads + main are parked in `tickBarrier`/`withinTickBarrier` waiting for the missing party → total freeze. Also, `worldThreadingManager.tickBarrier()` (first) itself `releaseLevel()`s then `arrive`s then `reacquireLevel()`s; if `reacquireLevel` blocks, the thread hasn't `arrive`d at the second tick barrier... 
- **Not PROVEN** (no red test). **Step 3** should extract `barrier/phase` and test thread-death-mid-tick. 

### 2b. Wait-for cycles
**Question:** wait-for graph; cycles; two world threads both in `waitForExclusiveWorldAccess`; exclusive access requested while already holding another level.

**Evidence.** `waitForExclusiveWorldAccess`:
- reentrancy `if (thread == currentThread) return;`
- `threadsRequestingExclusiveWorldAccess.getAndIncrement()`
- if world thread, `yieldingLevels.release()` own level first
- `toAcquire = numberOfLevels()`; reclaim `reacquireLevels.tryAcquire(available)`; `yieldingLevels.acquireUninterruptibly(toAcquire)`
- `threadWithExclusiveWorldAccess.set(currentThread)`; `setOwnershipOfAllThreadOwnedObjects(currentThread)`
- release at next safe point `tryGiveAwayExclusiveWorldAccess` (called in `barrier`, `threadingSafePoint`, `delegateCrash`); not explicit `releaseExclusive`. `terminate` doesn't release semaphores; `handleCrash` doesn't.
**Edges.** X waits for Y's level permit; X also waits for Y to reach a safe point (`barrier`/`threadingSafePoint`) to release; Y may itself wait for X's level or exclusive. 
**Cycle risk (STATIC DEADLOCK-POSSIBLE):** A holds exclusive (needs no permits but blocks others) and waits for B; B is `acquireUninterruptibly`-blocked on permits; permits are released only by `tryGiveAwayExclusiveWorldAccess`, which runs at **safe points**; if A doesn't reach a safe point while waiting for B, B can't get permits; if B holds a permit A needs, cycle. The code's own comment says "deadlocks may be possible unless requesting more exclusive access includes releasing all held exclusive access." 
**Two world threads both in `waitForExclusiveWorldAccess`:** both release own; `threadsRequestingExclusiveWorldAccess>0`; `toAcquire=numberOfLevels`; `Semaphore.acquireUninterruptibly` is atomic; only one can obtain `numberOfLevels()` permits; loser blocks; winner `setOwnership…`; winner releases at safe point; loser proceeds; loser's `isWorldThread` then `yieldingLevels.release` own at its own barriers. Not proven to hang, but ordering isn't globally consistent. 
**Exclusive access while already holding another level / nested:** a world thread normally holds **its own** level (`yieldingLevels` acquired for own at tick start); requesting exclusive **releases own first** then acquires all. Holding exclusive and calling `waitForExclusiveWorldAccess` again is reentrant. Holding exclusive and then blocking on a vanilla chunk future that needs another thread that's blocked on `yieldingLevels`? §2c. 
**`getAllLevels`/`getLevel` injection:** `exclusive_world_access.MinecraftServerMixin` adds `acquireSingleThreadedWorldAccess()`. **`WorldThreadingManager` itself calls `server.getAllLevels()` in its constructor** (before any world thread started; `isMultiThreadedPhase=false`; not re-entrant issue) and in `handleCrash`. But `getUUIDLevel` uses `interdimensionalEntityInfo`, not `getAllLevels`. `CrossDimensionLookup` (R-06) calls `waitForExclusiveWorldAccess` then `getEntity`; doesn't call `getAllLevels`. But `getUUIDLevel`... `fixes/entity_reference` reads `getServer()`... `exclusive_world_access` injects into `getAllLevels` called by `WorldThreadingManager.handleCrash` while holding synchronized `handleCrash`! If `isMultiThreadedPhase`, `handleCrash` calls `... worldThreadSet.forEach...` not `getAllLevels`. It calls `worldThreadingManager` methods. But `serverLevel.fillReportDetails`, `CrashReport...`. `fillReportDetails` may call `getServer().getAllLevels()`? **UNVERIFIED.** If `getAllLevels` injection triggers `waitForExclusiveWorldAccess` **inside `handleCrash`** while `forceTermination` already called, on a thread that's currently in `tryGiveAwayExclusiveWorldAccess`... `thread==currentThread` reentrant returns. But `isMultiThreadedPhase` may still be true. Risk. 
**Classification:** `STATIC DEADLOCK-POSSIBLE`. No PROVEN repro. 
**Also `ensureExclusiveScoreboardAccess`** calls `waitForExclusiveWorldAccess`; scoreboard ops (`threadsafe_scoreboard`) called during tick on world threads; nested with other exclusive calls on same thread reentrant. 

### 2c. Main-thread handoff
**Question:** world thread submits to main + blocks while main is parked at tick barrier.

**Evidence.** `MinecraftServer` is a `BlockableEventLoop`; main, after calling `worldThreadingManager.tickBarrier()` (2nd), is in `phaser.awaitAdvance`, **not** running `mainThreadProcessor`/`runAllTasks`. World threads run inside the barrier. 
**Mod-added handoff:** none directly (no `execute`/`submit`/`managedBlock` calls in `src/main`). But:
- `exclusive_world_access.MinecraftServerMixin` injects `waitForExclusiveWorldAccess` into `MinecraftServer.getAllLevels/getLevel/overworld/getPackRepository/getCommandStorage/getCustomBossEvents/getFunctions`. A world thread calling these acquires exclusive, which requires `yieldingLevels` permits. **Main thread itself** calls `getAllLevels` in `multiThreadWorldLoop` while holding `tickBarrier`; main is also a `waitForExclusiveWorldAccess` requester. `barrier()` releases main's level. **UNVERIFIED** but plausible. 
- `ServerChunkCache` uses `mainThreadProcessor`; `thread_ownership` reassigns `mainThread`. 
**Classification:** `STATIC DEADLOCK-POSSIBLE` / `UNVERIFIED`. Not PROVEN. **Step 3 + runtime repro.** 

### 2d. `isSameThread` / server-thread assertions
**Question:** vanilla `isSameThread`; on a world thread, enqueue-and-wait vs inline.

**Evidence.** `BlockableEventLoop.isSameThread()` = `getRunningThread()==Thread.currentThread()`. `MainThreadExecutor.getRunningThread()` returns `ServerChunkCache.mainThread`, **mutable** via `thread_ownership/ServerChunkCacheMixin`, and `WorldThreadingManager.setOwnershipOfAllThreadOwnedObjects` + `ThreadHelper.swapOnMultithreadTickStart` set it. `Level.thread` likewise (`thread_ownership/WorldMixin`). So on a world thread:
- `ServerChunkCache.isSameThread()` for its own cache can be **true** during its tick (owner swapped to world thread), false on main. 
- `MinecraftServer.isSameThread()` uses `MinecraftServer`'s `getRunningThread()` (main; not swapped) → world thread **not** server thread → vanilla may `execute(...)` + block. **UNVERIFIED which call sites.**
- `ServerLevel` vanilla assertions `assertOnServerThread`/`isSameThread` would fail on a world thread; the mod relies on ownership rather than vanilla server-thread checks, and `debug/ServerChunkCacheMixin` logs illegal access but doesn't block. 
- `server.isSameThread` in `ServerChunkCache.MainThreadExecutor.shouldRun`. 
**Mod-added:** `worldthreader$getOwningThread` vs `mainThread`; `isWorldThread`, `isWorldThreadOf`, `isMultithreadingAndCorrectThreadForWorld`, `isWrongThreadForWorld`, `isAccessibleForOtherThread`, `hasToAcquireExclusiveAccessBeforeAccessing`. 
**Classification:** `UNVERIFIED`. **STOP-AND-ASK** trigger candidate if a vanilla `execute`+block path is found on a hot path. 

### 2e. Chunk loading futures
**Question:** futures completing on main/shared executor while world threads block.

**Evidence.** vanilla `ServerChunkCache.getChunkFuture(..., load=true)` → `ChunkMap`, `managedBlock`. `mainThreadProcessor` runs `mainThread`. Mod doesn't cancel/complete futures, doesn't add `orTimeout`, doesn't submit new chunk tasks. `serverChunkCacheMixin` wraps `getChunk`/`getChunkFuture`. `debug/ServerChunkCacheMixin` `WrapMethod`. 
**Risk:** world thread blocked in `managedBlock` waiting for a future whose completion `Runnable` is queued on `mainThreadProcessor`, whose `mainThread` currently is **that world thread** (ownership swapped) but the future producer needs main or a pool that's also blocked. Main is at `tickBarrier`. **UNVERIFIED DEADLOCK-POSSIBLE.** `ServerChunkCacheMixin` (thread_ownership) made `mainThread` mutable precisely to redirect `isSameThread`; consequence for `managedBlock` isn't proven. 
**No `@Timeout` in these paths.** 

### 2f. Executor starvation
**Question:** blocked world threads occupying shared pools.

**Evidence.** World threads are dedicated (`new Thread`, not pooled). Blocked world threads don't consume `Util.backgroundExecutor` permits. But vanilla chunk futures use shared workers; a world thread blocked in `managedBlock` waiting for a task queued behind a task that itself waits for a world thread... **UNVERIFIED.** Mod doesn't block vanilla pool workers. Number of world threads can exceed cores (noted Phase 4). **SUSPECTED** performance, not freeze. 
### 2g. Lost wakeups / visibility
**Question:** non-volatile spin flags, signal-before-wait, `if` vs `while`, phase ABA.

**Evidence.** 
- `Phaser` handles phase; `awaitAdvance(phase)` rechecks; `arrive` then `awaitAdvance`. 
- `Semaphore.acquire` safe; `release` before/after wait is safe. 
- No mod `wait/notify`, no `if` around blocking calls, no hand `while`. 
- `Phaser` signal-before-wait: `arrive` before `awaitAdvance(phase)` with `phase=getPhase()` read before `arrive`. `barrier()` reads `int phase = phaser.getPhase(); phaser.arrive(); phaser.awaitAdvance(phase);`. Another thread can advance phase between `getPhase` and `arrive`; `awaitAdvance(phase)` returns immediately if phase advanced. Phaser-safe. But **arrival count** if a party `arrive`s twice or not at all is the real risk (§2a). 
- `threadsRequestingExclusiveWorldAccess` reads are advisory; `threadWithExclusiveWorldAccess` `AtomicReference`. 
- Non-volatile flags R-05 (`isMultiThreadedPhase`, `crashReport`, `ThreadOwnedObject`, `ThrownEnderpearl.hasServerPlayerAsOwner`, `MinecraftServerMixin.worldThreadingManager`, `Level.thread`, `mainThread`). `debug` is now `volatile`; `worldThreads` read-only after `startAll`. The phaser/semaphore edges supply happens-before on the tick path; non-phaser readers are `UNVERIFIED`. 
- `EntityReferenceCache` uses `AtomicReference`, CAS `for(;;)`, safe. R-01/R-02/R-03/R-04 fixes safe-publish. 
**Classification:** mod-added lost-wakeup: **SAFE**; visibility of other fields: `SUSPECTED` R-05, not hang-proven. 

### 2h. Unbounded waits
**Question:** every wait lacking a timeout.

**Evidence.** All mod semaphore/phaser waits are **unbounded**; no `tryAcquire(timeout)`, no `awaitAdvanceInterruptibly`, no `acquireUninterruptibly`→interruptible variant. `join(1000)` is bounded. `parkNanos(100µs)` is vanilla chunk re-check. `acquireUninterruptibly` explicitly **ignores `interrupt()`**, which `terminate` doesn't call on waiting threads. **UNBOUNDED-WAIT** everywhere in §1.1 except `join(1000)`. Combined with §2a → **DEADLOCK-POSSIBLE**. **R-14.** 

### 2i. Shutdown and reload
**Question:** `/stop`, `save-all`, `/reload`, `/datapack`, crash during save, player disconnect while teleporting.

**Evidence.** 
- `MinecraftServerMixin.shutdownThreading` `@Inject(stopServer HEAD)` `terminate()`. `terminate` `forceTermination` phasers. 
- `worldthreader$onLevelAddedOrRemoved` `terminate(); worldThreadingManager=null;`, throws if `isMultiThreadedPhase`. 
- `replaceWorldThreadingManager` `terminate(); null;` then `new`. 
- `ServerLevelEvents.LOAD/UNLOAD`. 
- Crash during save: `handleCrash` while... `delegateCrash`. 
- Player disconnect while teleporting between dimensions: `PlayerListMixin` `@Share`, `instance_swap`, `recoverFailedTeleports`, `failedTeleports`, `DimensionChangeHelper`, `TeleportInbox` (R-02). 
- `terminate` during `barrier` → `awaitAdvance` returns negative; `barrier()` returns negative; `continueMultithreading=false`; `releaseLevel()` then... if `terminate` already... `releaseLevel` `yieldingLevels.release()`. `handleCrash` and `terminate` both force-terminate. 
- `worldThreadingManager` set `null` while world threads still in `tickBarrier`: R-08. `worldthreader$isTickMultithreaded` checks `worldThreadingManager != null && isMultiThreadedPhase`. 
**Not PROVEN.** **STOP-AND-ASK** candidate (kill-switch/auto-fallback is a design decision; but no auto-fallback is being proposed). 
**Test target Step 8:** `/stop` + `/reload` mid-tick, 20+ cycles, hard timeout, thread-count. 

### 2j. Class-init and ThreadLocal hazards
**Question:** static-init cycles; ThreadLocal assumed main-thread.

**Evidence.** 
- `ModGameRules.registerGameRules` (mod init); `WorldThreaderMod.initializeBeforeThreading(server)` called in `WorldThreadingManager` ctor → `ModGameRules.syncDebugFlag` (manager not yet assigned; safe) + `BeforeThreadingInitialization` on vanilla `Blocks.*`. `syncDebugFlag` null-checks. 
- `ThreadLocals` 3 ThreadLocals; `WORLD_THREAD_MINECRAFT_SERVER_ACCESS` set at `runWorldThread` start, `remove` at end **not in `finally`**. `NETHER_PORTAL_POSITION_INFO` set in `NetherPortalBlockMixin`, `remove`d in `EntityMixin`; if `getTeleportTarget` throws, stale value remains on that world thread. `PLAYER_SWAP_4_LEVEL` `@Share`-mixed; `set/remove`. 
- Mixin-extras `@Share` uses ThreadLocal; if a wrapped operation throws, shares cleanup depends on mixin-extras. 
- No class-init cycle found. **UNVERIFIED.** 

---

## 3. Hang classification summary

| ID | Where | Class | Tier | Note |
|---|---|---|---|---|
| H-01 | `tickBarrier`/`withinTickBarrier` no `finally`; `swapOnMultithreadTickStart/End` outside try; `tickBarrier()` not wrapped; `releaseLevel`/`reacquireLevel` not `finally` | DEADLOCK-POSSIBLE | STATIC | **DISPROVEN for `between-within-tick-barriers` phase**: fixed harness 5x/dim nether+overworld+end **CLEAN_EXIT ready=1 `fired`, no stall** (was `HANG` pre-`maybeHang`-fix; that was harness, not H-01). **Saving mechanism:** `FaultInjection.maybeThrow`->`ServerWorldTicking.delegateCrash`->`tryGiveAwayExclusiveWorldAccess`+`handleCrash`->**Fix B** `forceTermination`+`ExclusiveAccess.terminate`. `STATIC` `barrier`-no-`finally` remains for uninjected/other-thread crashes; **`terminate`/`handleCrash` Fix B releases/poisons**. not claiming all H-01 disproven |
| H-02 | `waitForExclusiveWorldAccess` unbounded `acquireUninterruptibly`, no timeout, no `try/finally` release; cross-request cycle; nested; `terminate`/`handleCrash` don't wake semaphores; `threadsRequesting…`/`threadWithExclusive…` not reset on crash | DEADLOCK-POSSIBLE + UNBOUNDED-WAIT | **PROVEN hang** + STATIC + (R-14); trigger mod UNVERIFIED | real-server evidence dumps removed; see retained `HANG_AUDIT`; idle `DefaultDispatcher-worker-5` holder; `threadsRequesting=1`, `yieldingLevels=0`, `reacquireLevels=0`, `reacquireLevel`, `tickBarrier`, `withinTickBarrier`, `findDeadlockedThreads=none`, no `handleCrash`; Step 3/5; no new lock |
| H-03 | `acquireSingleThreadedWorldAccess` injected into `getAllLevels/getLevel/overworld/…` called on world threads, and `handleCrash` uses `getAllLevels`, possibly reentrant/wrong-thread | DEADLOCK-POSSIBLE | SUSPECTED | UNVERIFIED; `thread==currentThread` reentrant helps; `isMultiThreadedPhase` during crash? |
| H-04 | `isSameThread`/`mainThread` mutated + `Level.thread` swapped; vanilla `execute`+block on world thread | DEADLOCK-POSSIBLE | SUSPECTED | UNVERIFIED; mod designed `isSameThread`=world thread for own cache |
| H-05 | vanilla `managedBlock` + chunk futures + `MainThreadExecutor` on world thread; main at barrier | DEADLOCK-POSSIBLE | SUSPECTED | UNVERIFIED; no mod-added blocking; needs runtime |
| H-06 | `terminate`/`handleCrash` while threads in `barrier`/exclusive; `worldThreadingManager=null`; `removeIf` without re-register; `releaseLevel` on terminated | DEADLOCK-POSSIBLE + UNBOUNDED-WAIT | SUSPECTED + R-08 + R-14 | `/stop`,`/reload`,crash; not PROVEN |
| H-07 | non-volatile shared flags visibility | not hang directly | SUSPECTED R-05 | phaser/semaphore edges on tick path |
| H-08 | `ThreadLocal` not removed on exception; `@Share` | not hang; state leak on world thread | SUSPECTED | §2j; `remove` not `finally` |
| H-09 | `WorldThreadSet` construction R-01 | was DEADLOCK; **fixed** | PROVEN→fixed `232a8a6` | test |
| H-10 | `synchronized handleCrash` reentrant + `join(1000)` + `forceTermination` | safe-ish | STATIC | not hot path; no new lock |
| H-11 | executor starvation | not mod-added | SUSPECTED perf | not freeze-proven |
| H-12 | `Phaser` phase ABA / signal-before-wait | safe | STATIC | `awaitAdvance` rechecks; arrival-count is H-01 |
| H-13 | `Future.join` inside vanilla no `orTimeout` | UNBOUNDED-WAIT | UNVERIFIED | not mod-added |
| H-14 | class-init cycles | not found | UNVERIFIED | §2j |

No `synchronized` on a hot path is *added*; no `Lock`; no `CyclicBarrier`; no `CountDownLatch`; no `Thread.sleep`; no `LockSupport.park` added by the mod. The only `synchronized` is existing `handleCrash`. 

---

## 4. Step-3 extraction plan (not done this session)

`common/thread/`: pure `Barrier`/`Phase` (register/arrive/await/forceTermination + injectable clock
+ hooks, no Minecraft types), `ExclusiveAccess` (acquire/release/reentrancy + wait-for graph),
`Ownership`. Mixins delegate. Deterministic tests with latches/controllable scheduler: thread
death mid-tick (release `arrive` in `finally`), two-way exclusive request, main-thread handoff at
barrier, `terminate` during `acquireUninterruptibly`, `swap*` failure rollback. JCStress for
visibility. Each test red-first. 

## 5. UNVERIFIED

Everything marked UNVERIFIED/SUSPECTED; no runtime freeze reproduced; no wait-for graph
executed; vanilla `MinecraftServer.execute` call sites not exhaustively traced; `fillReportDetails`
→`getAllLevels`; `ServerChunkCache.mainThread` mutation ↔ `MainThreadExecutor` interaction; 
`orTimeout`; `reload`/`stop` mid-tick; `ThreadLocal` cleanup on throw; class-init; `ChunkMap`
internals; `Unsafe`-free. **No 26.2-jar contradiction** found.


## Fix A tradeoff (decision (b)) — non-participant vanilla non-exclusive reads

A **participant** = world thread OR main server thread. Only participants can take exclusive world
access; a thread that can never reach a release point (safe point / barrier) must not, because
acquiring would leak a lease and strand everyone (**PROVEN H-02** real `<project>` hang).

Fix A scope is **only the six injected getters** `getAllLevels`, `overworld`, `getPackRepository`,
`getCommandStorage`, `getCustomBossEvents`, `getFunctions` (`getLevel` already non-world-safe).
**Scoreboard `ensureExclusiveScoreboardAccess` / `PlayerTeamMixin.worldthreader$crashIfNoExclusiveScoreboardAccess`
remain exclusive + UNCHANGED**; diagnostics only (no hang->exception, no rewrite).

**Tradeoff (documented):** non-participant callers now get vanilla **non-exclusive reads while
world threads tick**. Intended: such a thread can never reach a release point, so holding exclusive
is always a hang. Consequence: those callers can observe **mid-tick state**. If a real mod needs
exclusivity for correctness, the one-time `Worldthreader Fix A` warning (caller + stack) will show
it; **nothing is auto-disabled**. Fix B `terminate`/`handleCrash` poison/release so crash cleanup
can't strand parked threads.
