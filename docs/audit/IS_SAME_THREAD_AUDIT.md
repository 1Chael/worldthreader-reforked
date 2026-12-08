# Item (d) — `isSameThread` / `Level.thread` / `ServerChunkCache.mainThread` audit

26.2 merged jar, `javap -p -c`, not 26.3. Mod mixins considered. **No new lock; no change made.**

## Field ownership in 26.2 + Worldthreader

| State | Vanilla | Worldthreader mutation |
|---|---|---|
| `MinecraftServer` `BlockableEventLoop.getRunningThread()` | main server thread; **not mutable** | not touched |
| `ServerChunkCache.mainThread` | `private final Thread`, set to server main; `MainThreadExecutor.getRunningThread()` returns it | **`thread_ownership/ServerChunkCacheMixin`: `@Mutable @Shadow @Final`, `worldthreader$setOwningThread` reassigns.** `WorldThreadingManager.setOwnershipOfAllThreadOwnedObjects` + `ThreadHelper.swapOnMultithreadTickStart/End`. During a world thread's tick `mainThread`==that world thread; holding exclusive sets it to the holder for all caches; restored at safe points. |
| `Level.thread` | `private final Thread`, set at construction; `getBlockEntity` checks `currentThread != thread` | **`thread_ownership/WorldMixin`: `@Mutable`, `worldthreader$setOwningThread`.** Same ownership swap. |
| `PacketProcessor.runningThread` | constructor; `isSameThread()` `currentThread==runningThread` | not touched |
| `ServerChunkCache.mainThreadProcessor` `MainThreadExecutor` | `mainThread` (see above) | indirectly via `mainThread` |

## `isSameThread` references in 26.2 (grep over jar)

`BlockableEventLoop`, `MinecraftServer`, `ServerCommonPacketListenerImpl`, `PacketUtils`→`PacketProcessor`,
`PacketProcessor`, plus client-only `LevelExtractor`/`ViewArea` (not server). No `Level.isServerThread`/
`assertOnServerThread` in 26.2. `Level.thread` is read once (besides ctor) in `Level.getBlockEntity`.

## Table: call site → thread → comparison → outcome

| Call site (26.2) | Thread(s) it runs on | Comparison | If false | Proven safe? / UNVERIFIED |
|---|---|---|---|---|
| `PacketUtils.ensureRunningOnSameThread(packet,listener,processor)` | netty + main packet threads | `processor.isSameThread()` (`PacketProcessor.runningThread`, not swapped) | `scheduleIfPossible(listener,packet)` + `throw RunningOnDifferentThreadException` | **SAFE for world threads**: packet handling isn't on a swapped world thread; `PacketProcessor` not swapped. Not invoked from world threads in `src/main`. (World threads are created by `WorldThreadingManager`, don't process packets.) |
| `ServerCommonPacketListenerImpl` suspendFlushing | packet/netty + main | `server.isSameThread()` (`MinecraftServer`, main, not swapped) | `suspendFlushingOnServerThread`→suspend flushing; not blocking | **SAFE**: only changes flushing; no `execute`+block. |
| `MinecraftServer` `thenAcceptAsync(...,this)` + `if (isSameThread()) managedBlock(...)` | `MinecraftServer` methods; **world threads call `getAllLevels` etc.** | `isSameThread()` (main, not swapped) | doesn't `managedBlock`; task scheduled to main executor `this` | **PARTIALLY UNVERIFIED.** If caller is a world thread, it schedules to main and returns a `CompletableFuture`. Whether the caller then `join`s is per call site; mod adds `waitForExclusiveWorldAccess` on `getAllLevels`. **H-03/H-04.** Not proven. |
| `ServerChunkCache.getChunk(i,j,status,load)` | main + world threads | `currentThread != this.mainThread` | `CompletableFuture.supplyAsync(..., mainThreadProcessor).join()` **no timeout** | **H-04 + H-05. UNVERIFIED/PARTIALLY MITIGATED.** In Worldthreader `mainThread` is swapped to the owning world thread (and exclusive holder), so a world thread on its own cache has `currentThread==mainThread`→**inline**, avoiding enqueue+join. If `currentThread != mainThread` (not owning, not holding exclusive), it `join`s a task queued on `mainThreadProcessor` whose `mainThread` may be main-at-`tickBarrier` or another world thread. Not proven. Mod `threading_compatibility`/`core`/`exclusive_world_access` mixins + `waitForExclusiveWorldAccess` are the intended mitigation. **Not safe to call on a world thread for another level without `waitForExclusiveWorldAccess`.** |
| `ServerChunkCache.getChunkNow(i,j)` | main + world threads | `currentThread != mainThread` | `return null` | **Mostly safe (no block).** With swap, owning world thread gets chunk; otherwise null. Not a freeze. |
| `ServerChunkCache.getChunkFuture(i,j,status,load)` | main + world threads | `isMain = currentThread==mainThread` | `supplyAsync(...,mainThreadProcessor).thenCompose(...)`; `isMain→getChunkFutureMainThread`+`managedBlock` | **H-04+H-05 UNVERIFIED.** `isMain` true on owning/exclusive world thread → `managedBlock` (not `.join`, but **unbounded `parkNanos` loop**, no timeout). `isMain` false → `supplyAsync` to `mainThreadProcessor`. Not proven. `debug/ServerChunkCacheMixin` `@WrapMethod`s it (wraps, doesn't change result; wraps `getChunk`/`getChunkFuture`; `mainThreadProcessor` still used by `getChunkFutureMainThread`). |
| `BlockableEventLoop.executeBlocking(r)` | any | `isSameThread()` | `submitAsync(r).join()` **no timeout** | **not called by Worldthreader** (grep `src/main`: none). Vanilla may. If called on a world thread where `isSameThread` false... **UNVERIFIED.** |
| `BlockableEventLoop.execute`/`schedule`/`executeIfPossible` | any | `shouldRun`/`scheduleExecutables`; `isSameThread` | enqueue (not necessarily block) | **not called by Worldthreader.** Not proven block. |
| `BlockableEventLoop.managedBlock(supplier)` | caller | `!isSameThread`? **No check in bytecode**; it always `pollTask`s **this** executor and `waitForTasks` until `supplier`. `blockingCount` `try/finally`. `waitForTasks`=`Thread.yield`+`parkNanos(100µs)`, no timeout | loops | **H-05 UNVERIFIED.** `pollTask` only runs tasks `shouldRun`. On `MainThreadExecutor`, `shouldRun=isSameThread`. With `mainThread` swapped, `isSameThread` depends on holder. **No `orTimeout`.** |
| `Level.getBlockEntity(pos)` | main + world threads | `!isClientSide && currentThread != this.thread` | `return null` | **SAFE (no block).** With `WorldMixin` swap, owning/exclusive thread passes; otherwise null. (Not a freeze; can return null.) |
| `PacketProcessor.isSameThread` | netty + main + any caller | `currentThread==runningThread`, not swapped | `scheduleIfPossible` + throw | **SAFE on world threads** (they aren't `runningThread`); packet processor isn't used by world threads. |

## Concrete blocking cases (not proven)

1. `ServerChunkCache.getChunk` non-`mainThread` branch `.join()`. 
2. `BlockableEventLoop.executeBlocking` `.join()`. 
3. `MainThreadExecutor.managedBlock` `parkNanos` loop. 
4. `MinecraftServer` `thenAcceptAsync` + `managedBlock` on `isSameThread`. 

**Why possibly safe in Worldthreader:** `mainThread` is intentionally swapped so a world thread **is** `mainThread` for its own cache; `waitForExclusiveWorldAccess` hands ownership and `setOwnershipOfAllThreadOwnedObjects`; `threadingSafePoint`s release levels at barriers; `exclusive_world_access` serializes cross-level. **Main server thread is parked in `tickBarrier`, not `runAllTasks`, while world threads run**, so any vanilla path that enqueues to `mainThreadProcessor`/`MinecraftServer` and blocks while `isSameThread()==false` on a world thread is a candidate freeze. 

## Proof

A full runtime proof requires the Step-4C hang probe (`scripts/hang-probe.sh`) + watchdog. **Not obtained in this session.** What *is* proven by bytecode (not runtime): the `isSameThread` implementations, the `currentThread != mainThread` branches, `.join()`, `managedBlock`, `return null`, `RunningOnDifferentThreadException`, and `mainThread`/`thread` being mutable+swapped by the mod. 

**Classification:** H-04 `SUSPECTED/UNVERIFIED`; H-05 `SUSPECTED/UNVERIFIED`. Not PROVEN. **STOP-AND-ASK** would trigger if a fix adds a lock/exclusive on a hot path. No fix applied. 

## Recommendation

4C injects faults + runs a probe; the watchdog (4B) captures `isSameThread`-relevant `Thread` state + `mainThreadProcessor` pending counts? (pending counts currently only in `BlockableEventLoop`; `mainThreadProcessor.getPendingTasksCount()` not in watchdog snapshot — **gap**). `debug/ServerChunkCacheMixin` already logs illegal chunk access but doesn't block. 
