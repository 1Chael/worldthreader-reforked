# Worldthreader — Phase 0 Audit & Risk Register

Status: **read-only audit, no code changed.**
Audit date: 2026-11-12
Auditor: subagent (Phase 0), for review by the maintainer.
Branch audited: `develop`, working tree `<local-path>`
Target: Minecraft **26.2**, Fabric, Java 25, Mojang mappings.
Audited tree: branch `port/26.2` (ported down from 26.3; see §1).

This document contains:

1. Target/version verification.
2. The threading model in plain language.
3. A mixin inventory (every mixin file, target, purpose, thread, shared state).
4. A shared-mutable-state map.
5. The risk register, with classification, `file:line` evidence, failure mode, confidence, and proposed fix.
6. Confirmed defects that must be fixed before any performance work.
7. Test/CI/observability gaps.
8. Open questions that need a decision before Phase 1.

Confidence legend: **CONFIRMED** = verified by reading code *and* the vanilla jar where relevant;
**HIGH** = code path and shared state are clear, a targeted test has not yet been run;
**MEDIUM** = plausible but needs a repro; **LOW** = lead, not yet evidence-backed.

---

## 1. Target / build verification (26.2 — approved)

**Decision (2026-11-12):** the target is Minecraft **26.2** (stable release), not 26.3.
The port is being done on branch `port/26.2`.

The tree originally pinned 26.3 (commit `201aed4`). That commit changed exactly three files:

- `gradle.properties` (`26.2`/loader `0.19.1`/Fabric API `0.152.2+26.2`/mod `3.1.0` → 26.3 values),
- `fabric.mod.json` (`26.3.x`),
- `.../block_behavior/RedstoneWireBlockMixin.java` (26.3 renamed `RedStoneWireBlock` →
  `RedstoneWireBlock`).

All three were reverted to their 26.2 values. The later `build.gradle` publish-plugin bump
(`d065a6e`, mod-publish-plugin `2.1.0`) and the `client`/`server` publish flags are
version-independent and were kept.

Verified build state on 26.2:

- `./gradlew build` → **BUILD SUCCESSFUL** (42s), produced `build/libs/Worldthreader-3.1.0.jar`
  and a sources jar.
- `./gradlew test` → 2 tests, both green after the R-04 fix; the test source set now runs through
  Fabric Loader JUnit so mixins are applied in unit tests.
- `./gradlew runServer --args="--port 25566 --nogui"` → Fabric Loader 0.19.1, Minecraft **26.2**,
  `Preparing worldthreader.mixins.json (71)`, `Done (2.550s)!`, overworld/nether/end loaded,
  **no mixin apply errors and no exceptions** (the only `ERROR|Exception` grep hits are method
  names in benign mixin rename messages).
- `javap -p -c` re-run against
  `minecraft-merged-deobf-26.2.jar`: **R-04 is confirmed on 26.2** — `Score.pack()` reads the raw
  `value`, `locked`, `display`, `numberFormat` fields (bytecode offsets 5/9/13/20), exactly as on
  26.3. No risk-register correction was needed.
- `net.minecraft.Bootstrap` is at `net.minecraft.server.Bootstrap` in 26.2 (relevant for tests).

`fabric.mod.json` now depends on `26.2.x`. No multi-version support is provided.


---

## 2. Threading model (summary)

- **Main server thread** runs `MinecraftServer#tickChildren`. A `@Redirect` on its
  `getAllLevels()` call
  (`mixin/core/MinecraftServerMixin.java:60-95`) replaces the vanilla sequential level loop
  with a barrier hand-off.
- **One thread per `ServerLevel`**, created in `WorldThreadingManager`'s constructor
  (`common/thread/WorldThreadingManager.java:71-83`). Each runs
  `ServerWorldTicking.runWorldThread` (`common/ServerWorldTicking.java:28-49`).
- **Barrier:** two `Phaser`s. `tickBarrier` synchronizes "start of parallel work" and "end of
  parallel work" with the main thread. `withinTickBarrier` synchronizes the dimension threads
  between sub-phases of a tick (`ServerWorldTicking.java:64,69,74,83,89`). A barrier also acts
  as a **safe point**: it releases the thread's level ownership before waiting and reacquires it
  after (`WorldThreadingManager.java:217-230`).
- **Ownership:** each `ServerLevel` and its `ServerChunkCache` implements `ThreadOwnedObject`
  (`common/thread/ThreadOwnedObject.java`); vanilla `Level.thread` is exposed/overwritten as the
  owner (`mixin/thread_ownership/WorldMixin.java`). During a parallel tick the owner of a level
  is its dimension thread; otherwise it is the main thread.
- **Exclusive access / serial fallback:** `waitForExclusiveWorldAccess` is a semaphore-based
  ownership hand-off. A requesting thread increments
  `threadsRequestingExclusiveWorldAccess`, yields its own level, acquires all `yieldingLevels`
  permits, sets `threadWithExclusiveWorldAccess`, and reassigns `ThreadOwnedObject` ownership to
  itself (`WorldThreadingManager.java:246-304`). `tryGiveAwayExclusiveWorldAccess` reverses this
  at the next safe point (`:316-342`). A cross-level access therefore silently serializes the
  world for the rest of that tick slice.
- **Tick sub-phases per dimension:** `WORLD_TICK` → `RECEIVE_TELEPORTS` →
  `TICK_AFTER_TELEPORT` → `RECOVER_FAILED_TELEPORTS` → `NONE`
  (`common/WorldThreaderTickPhase.java`, `ServerWorldTicking.java:63-90`). Cross-dimension
  teleports are queued by the source thread and applied by the destination thread in
  `RECEIVE_TELEPORTS`.
- **Debug detection:** only `debug/ServerChunkCacheMixin.java` exists. It wraps `getChunk` /
  `getChunkFuture` and logs when a thread other than `mainThread` accesses a non-`FULL` chunk,
  gated by the per-server `WorldThreadingManager` debug flag
  (`debug/ServerChunkCacheMixin.java:50-59`). It does **not** detect entity, block-entity,
  block-state, POI, scoreboard, or arbitrary `Level` access; it does not deduplicate or rate-limit;
  it prints a raw stack trace to stderr, not a structured report.
- **Crash path:** a world-thread `Throwable` is wrapped in a `CrashReport` naming the level,
  crashing thread, level owner, and chunk-cache owner, and the tick barrier is force-terminated
  (`ServerWorldTicking.java:94-111`, `WorldThreadingManager.java:345-388`).

---

## 3. Mixin inventory

Counts: **73 mixin classes** in 31 files across 25 packages. "Thread" = the thread that normally
executes the injected code. "Shared state" lists state that is *not* confined to the target's
dimension thread.

### 3.1 Core and threading

| Mixin file | Target | What it changes | Thread | Shared state |
|---|---|---|---|---|
| `core/MinecraftServerMixin` | `MinecraftServer` | Redirects `tickChildren`'s `getAllLevels()` to run parallel level threads; manager lifecycle; stop hook | main + world threads | `worldThreadingManager` (non-volatile), `isMultiThreadedPhase`, player/UUID snapshots |
| `core/ServerLevelMixin` | `ServerLevel` | Tick-rate gating, world-border tick routing | world thread | world border, tick-rate manager |
| `exclusive_world_access/MinecraftServerMixin` | `MinecraftServer` | Auto-acquire exclusive access around `getAllLevels`, `getLevel`, `overworld`, command storage, boss events, functions, pack repo | any | level map, global server state |
| `thread_ownership/WorldMixin` | `Level` | Rebinds `Level.thread` as owner | any | owner field |
| `thread_ownership/ServerChunkCacheMixin` | `ServerChunkCache` | Rebinds `mainThread` as owner | any | owner field |
| `debug/ServerChunkCacheMixin` | `ServerChunkCache` | Illegal chunk-access logging (`DEBUG`) | any | `DEBUG`, owner field, logger |
| `safepoints/ServerLevelMixin` | `ServerLevel` | Injects safe points into `tick` at profiler push/pop boundaries | world thread | `WorldThreadingManager` |
| `common/ServerWorldTicking` (not a mixin) | — | Per-dimension tick loop and crash delegation | world threads | queues, phases, ownership |

### 3.2 Dimension change

| Mixin file | Target | What it changes | Thread | Shared state |
|---|---|---|---|---|
| `dimension_change/ServerLevelMixin` | `ServerLevel` | Cross-dimension inbox/outbox: `receivedEntities`, `failedTeleports`, arriving/departing info, tick phase | world threads (cross-writes) | **`receivedEntities` value lists, `failedTeleports`, `currentlyArrivingEntity`, `currentlyDepartingPassenger`, `tickPhase`** |
| `arrival/EntityMixin`, `ItemEntityMixin`, `NetherPortalBlockMixin`, `PrimedTntMixin`, `ServerPlayerMixin`, `ThrownEnderpearlMixin` | `Entity`, `ItemEntity`, `NetherPortalBlock`, `PrimedTnt`, `ServerPlayer`, `ThrownEnderpearl` | Adjust arrival placement/tick after teleport | destination world thread | destination level entity/block state |
| `departure/EntityMixin`, `FallingBlockEntityMixin`, `ServerPlayerMixin` | `Entity`, `FallingBlockEntity`, `ServerPlayer` | Remove from source, enqueue into destination inbox | source world thread | destination `receivedEntities` |
| `departure/position/NetherPortalBlockMixin` | `NetherPortalBlock` | Compute exit position without touching other level | source world thread | none if read-only |
| `departure/triggers/{NetherPortalBlock,EndPortalBlock}` | portal blocks | Resolve destination level / border without exclusive access | source world thread | destination level lookup, world border |
| `departure/triggers/ender_pearl/{Projectile,ServerPlayer,ThrownEnderpearl}Mixin` | projectile classes | Avoid owner lookup, cache `hasServerPlayerAsOwner`, tickets | source world thread | **`owner` / `hasServerPlayerAsOwner`**, player ticket state |
| `player/instance_swap/{PlayerList,ServerGamePacketListenerImpl,ServerPlayer}Mixin` | player list / connection / player | Swap `ServerPlayer` instance across dimensions without breaking AC | source/world + netty threads | **player instance publish, connection state** |
| `recover_failure/{Entity,LivingEntity,ServerPlayer}Mixin` | entity classes | Restore entity if cross-dimension teleport failed | destination world thread | entity state, level entity manager |

### 3.3 Fixes and compatibility

| Mixin file | Target | What it changes | Thread | Shared state |
|---|---|---|---|---|
| `fixes/entity_reference/{EntityLookup,EntityReference,PersistentEntitySectionManagerAccessor,ServerLevelAccessor}` | entity lookup | Look up entities in a dimension without cross-level exclusive access | world threads | **entity lookup maps, entity-reference resolution** |
| `fixes/anger/NeutralMobMixin` | `NeutralMob` | Replace cross-level `EntityReference#getLivingEntity` | world thread | entity reference |
| `fixes/last_hurt_by_mob/LivingEntityMixin` | `LivingEntity` | Keep last-hurt-by lookup local | world thread | entity reference |
| `fixes/leash/LeashableMixin` | `Leashable` | Cross-dimensional leash handling | world thread | leash data, entity reference |
| `threading_compatibility/EntityReferenceMixin` | `EntityReference` | Force exclusive access when a reference points at another level | world threads | **`EntityReference.entity` lazy cache** |
| `threading_compatibility/EntitySelectorMixin` | `EntitySelector` | Acquire access around `@e` selection | command/main | entity lists |
| `threading_compatibility/{FishingRodItem,RedstoneTorchBlock,Sensor}Mixin` | various | Avoid cross-level player/level reads | world thread | player list, static target conditions |
| `threading_compatibility/block_behavior/{OptionalDispenseItemBehavior,RedstoneWireBlock,patterns/*}` | block behavior | Make block behavior not touch other levels / overwrite global static predicates | world thread | **static behavior objects** |
| `threading_compatibility/commands/{Weather,Whitelist,WorldBorder}CommandMixin` | commands | Acquire exclusive access around global server mutations | command/main | weather, whitelist, world border |
| `threading_compatibility/GameruleCommandMixin` | `GameRuleCommand` | Acquire access when a gamerule changes | command/main | gamerules |
| `threading_compatibility/MinecraftServerMixin` | `MinecraftServer` | Exclusive access around boss events, pack repo, profiling, metrics | any | global server state |
| `threading_compatibility/PlayerListMixin` | `PlayerList` | Exclusive access around op/deop/bans | command/main | player list, ban lists |
| `threading_compatibility/ServerPlayerMixin` | `ServerPlayer` | Guard ender-pearl list | world/netty | player ender-pearl set |
| `threading_compatibility/ServerTickRateManagerMixin` | `ServerTickRateManager` | Exclusive access around freeze/step/sprint/tick rate | command/main | tick-rate manager |
| `threading_compatibility/fixes/poi/ServerLevelMixin` | `ServerLevel` | Defer POI update to server executor | world thread | POI manager, server task queue |
| `threading_compatibility/fixes/dedicated_server_console/*` | `DedicatedServer` | Make console commands take exclusive access | console thread | command source, server state |
| `entity_id_wireless_redstone_fix/{ServerLevel,ServerWorld}Mixin` | `ServerLevel` | Make entity ID allocation atomic across levels | world threads | **shared `AtomicInteger` entity ID counter** |

### 3.4 Scoreboard

| Mixin file | Target | What it changes | Thread | Shared state |
|---|---|---|---|---|
| `threadsafe_scoreboard/ScoreMixin` | `Score` | Replaces value/locked/display/number-format access with atomics | any | **see R-04: `pack()` unpatched** |
| `threadsafe_scoreboard/ScoreboardMixin` | `Scoreboard` | `playerScores` becomes `ConcurrentHashMap`; objectives guarded | any | **`playerScores`, `objectivesByName`** |
| `threadsafe_scoreboard/PlayerScoresMixin` | `PlayerScores` | Concurrent map access for one player's scores | any | per-player score map |
| `threadsafe_scoreboard/ObjectiveMixin` | `Objective` | Guard mutation | any | objective |
| `threadsafe_scoreboard/ServerScoreboardMixin` | `ServerScoreboard` | Exclusive access for scoreboard packets | world/main | packet listeners |
| `threadsafe_scoreboard/ScoreboardCommandMixin` | `ScoreboardCommand` | Atomic get/set for `/scoreboard` | command | scores |
| `threadsafe_scoreboard/ScoreboardSaveDataMixin` | `ScoreboardSaveData` | Atomic dirty flag | any | save flag |
| `threadsafe_scoreboard/atomic_arithmetic/*` | score access / operation | Atomic add/compare-exchange | any | scores |
| `threadsafe_scoreboard/teams/*` | `PlayerTeam`, `Scoreboard`, `ServerScoreboard` | Thread-safe team membership/display | any | team maps |

---

## 4. Shared-mutable-state map

Classification: **IMM** immutable, **DIM** per-dimension, **GRD** guarded by the tick barrier /
ownership hand-off, **EXC** requires exclusive access, **UNSAFE** confirmed or suspected unlocked
shared mutation.

| State | Where | Class | Notes |
|---|---|---|---|
| `MinecraftServer.levels` map | vanilla server | EXC | Mutated only outside parallel tick; read via `getLevel` with access guard (`exclusive_world_access/MinecraftServerMixin:47-64`) |
| `MinecraftServer` task queue / `execute`/`submit` | vanilla | GRD/EXC | Main thread does not drain tasks while levels tick (`core/MinecraftServerMixin:119-122`); PIO work is deferred through it |
| `ServerTickRateManager` | vanilla + mixin | EXC | Commands acquire exclusive access |
| Scoreboard (`Scoreboard`, `PlayerScores`, `Score`, teams) | vanilla + mixins | **UNSAFE** | Atomic fields added, but compound operations and `pack()` are not fully covered |
| Command storage / function manager / boss events | vanilla | EXC | Accessors force exclusive access (`exclusive_world_access/MinecraftServerMixin:74-80`) |
| `PlayerList`, player data, advancements, stats | vanilla + mixins | EXC/GRD | Player ticks stay on main thread; teleports cross threads |
| `ServerPlayer` instance during dimension change | vanilla + `player/instance_swap` | **UNSAFE-unknown** | New instance published to netty/AC threads; publication ordering unaudited |
| Entity UUID lookup across levels | `fixes/entity_reference`, `InterdimensionalEntityInfo` | GRD | Snapshot rebuilt on main thread before each tick (`WorldThreadingManager:397-408`); per-tick reads race with cross-dim moves by design |
| `EntityReference.entity` cached `Either` | `EntityReference` | **UNSAFE** | Lazy resolution/caching from multiple world threads (R-03) |
| `Level.thread` / `ServerChunkCache.mainThread` (owner) | `thread_ownership` | GRD/EXC | Written during ownership swap; read by vanilla and debug mixins |
| Chunk cache / `ChunkMap` / tickets / POI | vanilla + mixins | DIM/EXC | Owned by dimension thread except during exclusive access; POI updates deferred |
| Light engine / chunk IO workers | vanilla | DIM/EXC | Owned by `ServerChunkCache`; external mods are the main risk |
| `SavedData` stores (maps, raids, dragon, border) | vanilla | EXC/DIM | Mostly touched on main thread; map updates and raids need audit |
| World border | vanilla + core mixin | EXC | Border is global; `tick` is redirected/guarded |
| Random sources / `RandomSequences` / structure caches | vanilla | DIM | Per-level; worldgen shares seed state only across worker pool |
| Static fields in vanilla / Fabric events | many | **UNSAFE-unknown** | Fabric callbacks fire from dimension threads; mods assume main thread |
| `ServerLevel` teleport inbox `receivedEntities` | `dimension_change/ServerLevelMixin:32,51-53` | **UNSAFE** | `ConcurrentHashMap` outer map, plain `ArrayList` values (R-02) |
| `failedTeleports` | `dimension_change/ServerLevelMixin:34,74-86` | GRD | Concurrent set; only destination thread drains it in its recovery phase |
| `currentlyArrivingEntity`/`currentlyDepartingPassenger` | `dimension_change/ServerLevelMixin:36-38` | DIM | Expected per-destination-thread; departure side is per-source |
| `WorldThreadingManager.worldThreads` / `worldThreads2OwnedObjects` | `WorldThreadingManager:40-41,68-83` | **UNSAFE at construction** | `fastutil` maps mutated while threads start (R-01); read-only afterwards |
| `isMultiThreadedPhase` | `WorldThreadingManager:53,127-133` | GRD | Non-volatile; ordered for tick path by phaser, but read by console/netty threads |
| `debug` (was `DEBUG`) | `WorldThreadingManager:39` | **SAFE** | Per-server `volatile` flag; written on the main thread from the game rule, read by the owning server's threads |
| `crashReport` | `WorldThreadingManager:54` | GRD | Guarded by `synchronized handleCrash` / main-thread read |
| `lastPlayerInfos`, `interdimensionalEntityInfo` | `WorldThreadingManager:56-57` | GRD | Replaced/cleared on main thread between barriers; read during tick |
| `ThrownEnderpearl.hasServerPlayerAsOwner` | `.../ThrownEnderpearlMixin:31` | **UNSAFE-unknown** | Non-volatile cross-thread flag (R-05) |
| `Projectile.owner` `EntityReference` | vanilla + mixin | GRD/UNSAFE | Modified during teleport; read during tick |
| Entity ID counter | `entity_id_wireless_redstone_fix` | SAFE | Atomic across dimensions |
| `DedicatedServer` console input | mixin | EXC | Console thread takes exclusive access |
| `Fabric` event invocation context | Fabric API | **UNSAFE-unknown** | No thread-context contract enforced |

---

## 5. Risk register

Severity is impact × likelihood during normal play with `worldthreader:active=true`.
Each confirmed race must get a minimal repro and a regression test before it is marked fixed.

### R-01 — World threads are started while the thread maps are still being mutated

- **Severity:** HIGH (startup race, could corrupt the `fastutil` map or make `isWorldThread`
  wrong, which then disables the ownership checks).
- **Classification:** UNSAFE.
- **Evidence:** `common/thread/WorldThreadingManager.java:71-83`. For each level the constructor
  does `worldThreads2OwnedObjects.put(...)`, `worldThreads.put(...)`, registers phasers, then
  `worldThread.start()` **inside the loop**. The new thread immediately runs
  `ServerWorldTicking.runWorldThread`, whose first barrier calls
  `WorldThreadingManager.tickBarrier()` → `isWorldThread(Thread.currentThread())` →
  `worldThreads.containsKey(...)` (`:135-137`, `:219`). `Reference2ReferenceLinkedOpenHashMap` and
  `Reference2ReferenceOpenHashMap` are not thread-safe. The newly started thread can also reach
  `numberOfLevels()` (`:86-88`) before the loop finishes, so the count can be short.
- **Failure mode:** lost/duplicated entries in the map, wrong `isWorldThread` result, exception
  inside `HashMap` resize, or a thread that believes it does not own its level and therefore
  skips `releaseLevel`/`reacquireLevel` at barriers.
- **Confidence:** CONFIRMED by code reading; a deterministic repro is hard because it is a narrow
  window. This is a real data race regardless of observed frequency.
- **Proposed fix (Phase 2, strategy b+c):** build both maps and register all phaser parties
  completely, publish them via a `final`/safe-construction field, and only then start all threads
  (after the loop). Additionally, `isWorldThread` should not be called before the owning thread is
  fully constructed; alternatively give each thread its own `ThreadOwnedObject[]` and dimension
  key directly instead of looking them up from a shared map. No `synchronized` needed.
- **Test:** a unit test that constructs a fake manager with a factory hook/`CyclicBarrier` to
  force a thread to start mid-construction and assert `isWorldThread`/`numberOfLevels` see the
  complete set; plus a startup soak.

### R-02 — Cross-dimension teleport inbox uses a non-concurrent `ArrayList` per source

- **Severity:** HIGH (lost entities / `ArrayIndexOutOfBoundsException` / corrupted teleports).
- **Classification:** UNSAFE.
- **Evidence:** `mixin/dimension_change/ServerLevelMixin.java:32` declares
  `ConcurrentHashMap<ResourceKey<Level>, ArrayList<TeleportedEntityInfo>>`; `:51-53`
  `computeIfAbsent(...).add(...)`. Writers are **source dimension threads** (multiple can target
  the same destination): `departure/EntityMixin.java:145`,
  `departure/ServerPlayerMixin.java:66`. The reader is the destination thread in
  `worldthreader$finishReceivingTeleportedEntities` (`:57-71`), which runs after a
  `withinTickBarrier`, but that barrier orders phases, not the concurrent `add` of two source
  threads targeting the same destination within the same phase.
- **Failure mode:** two `ArrayList.add` calls race → lost teleport, `null` slot, or
  `ArrayIndexOutOfBoundsException` during resize. The outer `ConcurrentHashMap` only protects the
  map, not the value.
- **Confidence:** CONFIRMED (the value type is plain `ArrayList`; concurrent writers are on
  different threads by design).
- **Proposed fix (strategy c/d):** replace the value with a concurrent queue
  (`ConcurrentLinkedQueue` / `ConcurrentHashMap.newKeySet`) **or**, better, make the inbox
  destination-owned: source threads enqueue into a lock-free MPSC queue that only the
  destination drains. Do not use `Collections.synchronizedList` without a contention estimate.
  Keep the per-source key so ordering per source dimension is preserved.
- **Test:** deterministic unit test with 2+ writer threads hammering one destination inbox and a
  reader draining it under the real barrier; assert exact multiset of teleports. This is small,
  fast, and belongs in the repo.

### R-03 — `EntityReference.entity` is lazily read and written by multiple world threads

- **Severity:** HIGH (stale cache, wrong-dimension entity returned, visibility bugs).
- **Classification:** UNSAFE.
- **Evidence:** `mixin/threading_compatibility/EntityReferenceMixin.java:47-75`. The method reads
  `this.entity.right()`, calls `storedEntity.isRemoved()`, and then **writes**
  `this.entity = Either.left(...)` / `Either.right(...)` from whatever dimension thread calls it.
  The field is a plain `Either<UUID, StoredEntityType>` with no `volatile` and no atomic
  publication (`:23-24`). Two dimensions resolving the same cross-dimension reference can
  overwrite each other's cache with a reference valid for the other dimension.
- **Failure mode:** an entity reference resolves to an object in a different level than the
  caller expects (violating the mod's own "same dimension only" contract), or a removed entity
  stays cached. It can also cause a later illegal cross-level access that then triggers exclusive
  access (performance) or corrupts state (correctness).
- **Confidence:** CONFIRMED data race (multiple writers, no synchronization, plain field). The
  exact user-visible corruption needs a repro.
- **Proposed fix (strategy a/b):** make the resolved cache **per-dimension** (e.g.
  `Reference2ReferenceMap<Level, StoredEntityType>` owned by the level, or store only the UUID and
  resolve through the level's lookup each time), or use an `AtomicReference` with a
  compare-and-set that validates `e.level() == level` before publishing. Do not cache a
  cross-dimension object in a field shared by all dimensions.
- **Test:** two threads with different `Level`s resolving the same UUID concurrently; assert each
  sees only its own level's entity or `null`, and that no published cache entry points at the
  wrong level. Add a JCStress `@Race` test for the publication.

### R-04 — `ScoreMixin` atomics are bypassed by vanilla `Score.pack()`

- **Severity:** HIGH (silent scoreboard data loss on save/reload; also affects `/scoreboard`
  read paths that use `pack()`).
- **Classification:** CONFIRMED defect, not merely a race.
- **Evidence:** `mixin/threadsafe_scoreboard/ScoreMixin.java` shadows and keeps the original
  `value`, `locked`, `display`, `numberFormat` fields (`:22-25`), adds atomics (`:26-33`), and
  `@Overwrite`s `value()`, `isLocked()`, `display()`, `numberFormat()` and their setters, but
  **does not touch `pack()`**. `javap -p -c` on the 26.2 jar shows
  `Score.pack()` reads the raw fields `value`, `locked`, `display`, `numberFormat` directly
  (bytecode offsets 5, 9, 13, 20), not the accessor methods. Therefore every save writes the
  values captured by the constructor/init, not the atomic values updated by gameplay.
- **Failure mode:** scores appear correct during a session, then revert or save as 0/default after
  restart; `ScoreboardSaveData` persists stale data. This also violates vanilla parity.
- **Confidence:** CONFIRMED by bytecode.
- **Proposed fix (strategy b/d):** add an `@Overwrite`/`@Inject` for `pack()` that builds
  `Score.Packed` from the atomics (or, simpler and less invasive: stop shadowing mutable state and
  write through the atomics into the vanilla fields under the same discipline; but that weakens
  thread safety). Preferred: overwrite `pack()` using `atomicValue.get()` etc., and keep
  `init()` seeding the atomics. Verify the `Score.Packed` constructor signature with `javap`
  before writing the mixin.
- **Test:** unit test that sets a score via the atomic path, calls `pack()`, and asserts the
  packed value/locked/display/numberFormat; then a save→load round-trip test.

### R-05 — Non-volatile cross-thread flags and manager references

- **Severity:** MEDIUM–HIGH (stale reads; more likely to cause wrong behavior than a crash).
- **Classification:** UNSAFE-unknown until each read site is proven ordered.
- **Evidence:**
  - **RESOLVED:** `WorldThreadingManager.DEBUG` used to be `public static boolean`; it is now the
    per-server `volatile boolean debug` (`WorldThreadingManager:39`), set through
    `ModGameRules.syncDebugFlag` and read through `WorldThreadingManager.isDebugging(level)`
    (`debug/ServerChunkCacheMixin`). There is no shared static state any more, so a restarted
    integrated server or a second instance cannot inherit the previous flag.
  - `WorldThreadingManager.isMultiThreadedPhase` is a plain boolean (`:53`), written on the main
    thread (`core/MinecraftServerMixin:80,91`), read by world and non-world threads
    (`WorldThreadingManager:127-133`, used in `hasToAcquireExclusiveAccessBeforeAccessing`,
    `isWrongThreadForWorld`, etc.).
  - `CrashReport crashReport` is plain (`:54`), written under `synchronized` and read without it
    (`:355`; the main thread read is ordered by the phaser, but that should be documented).
  - `ThrownEnderpearl.hasServerPlayerAsOwner` is a plain boolean
    (`dimension_change/departure/triggers/ender_pearl/ThrownEnderpearlMixin:31`), written when
    the owner is cached and read during `tick` (`:78,88,102`); the code itself carries a `TODO`
    asking why there is no multithread check (`:48`).
  - `MinecraftServerMixin.worldThreadingManager` is a plain field (`core/MinecraftServerMixin:34`),
    mutated on the main thread and read from world threads through
    `worldthreader$getThreadingManager()` (used in many places).
  - `Level.thread` (owner) is a plain field mutated during ownership hand-off
    (`thread_ownership/WorldMixin:21-23`).
- **Failure mode:** a thread reads a stale flag and skips/enters a safety path; debug logging
  flips on/off late; an ender pearl treats a live player as dead or vice versa; an ownership read
  observes the previous owner and skips required serialization.
- **Confidence:** **MEDIUM** for the tick-path ones (the phaser/semaphore edges provide
  happens-before for the normal path; this should be documented, not hand-waved), **HIGH** for
  paths reached from netty/console/other mods with no such edge.
- **Proposed fix:** classify each field and either (a) make it `volatile` with a comment naming
  the ordering argument, (b) replace with `VarHandle` acquire/release where a full fence is too
  strong, or (c) confine it to the owning thread and pass it explicitly. The debug flag is now a
  per-server `volatile` (resolved above); document why `isMultiThreadedPhase` is safe on the tick
  path and make it `volatile` if any non-phaser thread can read it. Remove the `TODO` in
  `ThrownEnderpearlMixin` by either adding a multithread check or documenting the ownership
  argument.
- **Test:** JCStress/VarHandle publication tests for the flags the mod owns; a targeted test that
  flips the per-server debug flag on the main thread and observes it in a world thread after a
  barrier.

### R-06 — `EntityReferenceMixin.getEntityInAnyDimension` can return an entity that changed dimension

- **Severity:** MEDIUM (wrong-dimension access after a teleport between the check and the lookup).
- **Classification:** check-then-act / unsafe.
- **Evidence:** `mixin/threading_compatibility/EntityReferenceMixin.java:34-39` takes exclusive
  access, then vanilla `getEntity(level, clazz)` performs the lookup; there is no revalidation
  that the entity is still in `level` after acquiring access. The source contains a `TODO`
  acknowledging the missing revalidation (per the audit notes; search for `TODO` in the file and
  in `fixes/entity_reference/`).
- **Failure mode:** returns an entity that has just been moved to another level by a teleport,
  leading to an illegal cross-level access or a wrong target for AI/commands.
- **Confidence:** MEDIUM (logic gap clear; user-visible effect needs a repro).
- **Proposed fix (strategy c):** after acquiring exclusive access, re-read the entity's level and
  return `null` (or re-resolve) if it no longer matches; document the retry/fallback policy.
- **Test:** a scenario test that teleports an entity between the reference check and the lookup;
  assert no foreign-level entity is returned.

### R-07 — Scoreboard map replacement is only approximate

- **Severity:** MEDIUM (lost score updates, `/scoreboard` oddities, packet mismatch).
- **Classification:** UNSAFE-unknown.
- **Evidence:** `mixin/threadsafe_scoreboard/ScoreboardMixin.java:31-35` replaces
  `playerScores` with a `ConcurrentHashMap` **only if** the scoreboard is a
  `ThreadsafeScoreboard`, and the comment at `:33` explicitly says it assumes two dimensions do
  not add/remove the same entity's score at the same time, "otherwise this might yield wrong
  results, maybe even a crash." `objectivesByName` remains a fastutil map and is only wrapped
  read-only by `getObjectives`/`getObjectiveNames` (`:60-71`); mutation is guarded by
  `ensureSafe` on add/remove only (`:38-55`).
- **Failure mode:** concurrent add/remove of the same player score loses an update or throws;
  iteration while another dimension adds an objective.
- **Confidence:** MEDIUM (the code comment is an explicit admission; a repro is needed).
- **Proposed fix:** document the invariant and enforce it with an assertion in debug mode; for
  correctness, route score add/remove through a per-player lock or the exclusive-access API, or
  use `ConcurrentHashMap.compute` for the compound operations. Revisit `objectivesByName` if
  objective creation can occur off the main thread.
- **Test:** concurrent score add/remove stress test for the same player, run under the mod's
  barrier; assert final score equals the deterministic expectation.

### R-08 — `WorldThreadingManager` lifecycle state is not safely published to non-tick threads

- **Severity:** MEDIUM.
- **Classification:** UNSAFE-unknown.
- **Evidence:** `core/MinecraftServerMixin.java:34,44,49-58`. `worldThreadingManager` is set to
  `null`/new on the main thread inside `replaceWorldThreadingManager`, which also calls
  `terminate()`. World threads and external mods can call
  `worldthreader$getThreadingManager()` without synchronizing (`:113-116`). `terminate()` force-
  terminates phasers while threads may still be in `barrier()` (`WorldThreadingManager:177-180`).
- **Failure mode:** a world thread observes a stale manager during reload/stop and calls
  `tickBarrier()` on a terminated phaser, or a mod sees a manager whose threads are gone.
- **Confidence:** MEDIUM (server reload/`/reload` paths; needs a start/stop/reload soak).
- **Proposed fix:** make the field `volatile`, set it only at safe points (never while
  `isMultiThreadedPhase`), and have `terminate()` drain/join threads before dropping the
  reference. Add a lifecycle state enum (`INACTIVE`, `STARTING`, `RUNNING`, `STOPPING`) checked
  by `tickBarrier`.
- **Test:** repeated `/reload` + world add/remove + start/stop cycles with assertions that no
  thread calls into a terminated manager; leak/thread-count check.

### R-09 — Debug detection is too narrow to support the "zero illegal access" done criterion

- **Severity:** MEDIUM (this is a process/verification risk: the team could believe the mod is
  clean because the one check is quiet).
- **Classification:** observability gap, not a race itself.
- **Evidence:** `debug/ServerChunkCacheMixin.java` only covers `ServerChunkCache#getChunk` /
  `getChunkFuture` for non-`FULL` statuses, gated on the per-server debug flag
  (`:50-59`). No entity, block-entity, block-state, POI, scoreboard, `Level`-wide, or
  `SavedData` checks. No dedup/rate limit; every violation prints a full stack trace.
- **Failure mode:** an illegal access goes undetected; or debug mode floods the log and hides the
  first occurrence.
- **Confidence:** CONFIRMED.
- **Proposed fix:** build the central `ThreadOwnership`/`runOnOwner` API described in Phase 3,
  extend the existing check (do not replace it), and record violations as `(site, owner,
  accessing thread)` with once-per-site logging plus a per-tick counter. Keep it free when the
  per-server debug flag is off (a `volatile` boolean read once per chunk access).
- **Test:** a test-only illegal access must be reported exactly once with owner and site, and not
  reported when `debug` is off.

### R-10 — Cross-dimension teleport state is spread over several non-atomic fields

- **Severity:** MEDIUM.
- **Classification:** UNSAFE-unknown / design debt.
- **Evidence:** `dimension_change/ServerLevelMixin.java:36-40`: `currentlyArrivingEntity`,
  `currentlyDepartingPassenger`, `tickPhase` are plain fields. They are expected to be
  per-destination/per-source, but nothing enforces that a second teleport into the same
  destination does not overwrite `currentlyArrivingEntity` while the first is still being placed.
  `worldthreader$putDepartingPassengerEntityInfo` does throw if a second passenger is queued
  (`:107-112`), which suggests this is a known single-slot assumption.
- **Failure mode:** one teleport's context overwrites another's; arrival uses the wrong entity
  info; a passenger chain is rejected with `IllegalStateException` under load.
- **Confidence:** MEDIUM.
- **Proposed fix:** make the arriving context a stack/queue or pass it as an explicit parameter
  through `DimensionChangeHelper`; assert single-slot invariants in debug builds. Audit every
  `currentlyArrivingEntity` reader/writer.
- **Test:** two simultaneous teleports into the same dimension (different sources); assert both
  arrive with the correct entity and position.

### R-11 — Chunk/IO/lighting compatibility surface (C2ME, ScalableLux, VMP, FrozenLib)

- **Severity:** HIGH for users of those mods; outside the mod's own code.
- **Classification:** inherent/unknown conflict until reproduced on 26.2.
- **Evidence:** issue tracker leads in `plan.md` §"Known pain points" (#16, #25, #30, #34, #37).
  This audit did not run those mods. 26.2 builds exist for C2ME, ScalableLux, VMP and FrozenLib
  (see `docs/audit/COMPATIBILITY_MATRIX.md`); other mods are still unchecked.
- **Failure mode:** chunk access from a non-owner thread, light engine state shared across
  dimensions, or asynchronous chunk pipelines that assume a single server thread.
- **Confidence:** LOW for 26.2 (untested).
- **Proposed fix (Phase 5):** reproduce each on 26.2 if a build exists; otherwise mark
  **untestable with reason**. Add a startup compatibility warning/auto-disable for known-bad
  combinations. Do not guess root causes from older versions.
- **Test:** a documented compatibility matrix with exact versions and stack traces.

### R-12 — Fabric event/API callbacks execute on dimension threads

- **Severity:** MEDIUM–HIGH.
- **Classification:** UNSAFE-unknown / compatibility.
- **Evidence:** all world mixins fire from dimension threads; Fabric API callbacks (chunk load,
  block break, entity events) inherit that thread. `threading_compatibility/fixes/poi` shows the
  pattern of deferring work to `server.execute` (`ServerLevelMixin`, `updatePOIOnBlockStateChange`
  lambdas). Ledger (#18, #47) and BlueMap (#20) are the reported symptoms.
- **Failure mode:** third-party mods mutate global state or assume `ServerLevel` ownership from an
  event callback.
- **Confidence:** MEDIUM (mechanism clear; per-mod impact untested).
- **Proposed fix:** document the thread contract in `docs/ARCHITECTURE.md`; expose a public
  `runOnServerThread`/`exclusive` API; add a debug assertion that logs the first event callback
  executed off the main thread for a configurable list of events.
- **Test:** a tiny test mod that records the callback thread; assert the documented contract.

### R-13 — Light/per-dimension assumptions around `Level.getBlockEntity` and `level.thread`

- **Severity:** MEDIUM.
- **Classification:** GRD but fragile.
- **Evidence:** vanilla `Level.getBlockEntity` returns `null` when the caller is not the owning
  thread (the owner is set by `thread_ownership/WorldMixin`). This is the mechanism that makes
  off-thread block-entity access silently return `null` instead of throwing.
- **Failure mode:** an illegal cross-thread access silently sees `null` and takes a wrong branch
  (e.g., skips a block entity update) rather than being reported. That is "safe" for vanilla but
  hides bugs and can diverge from vanilla behavior.
- **Confidence:** MEDIUM.
- **Proposed fix:** keep the vanilla guard, but in debug mode log when a non-owner call would
  have returned non-null (requires an additional check) so the silent path is observable.
- **Test:** debug assertion test for off-owner `getBlockEntity`.

### R-14 — Crash/watchdog path may leave world threads alive against half-ticked state

- **Severity:** HIGH (server hang / partial save).
- **Classification:** robustness.
- **Evidence:** `WorldThreadingManager.handleCrash` is `synchronized` and force-terminates both
  phasers (`:345-353`); `throwCrashIfPresent` joins threads for 1s each, force-terminates the
  within-tick barrier, joins again, and only then throws, recording stuck levels
  (`:355-388`). `ServerWorldTicking.delegateCrash` calls `tryGiveAwayExclusiveWorldAccess()`
  before building the report (`:99-111`).
- **Failure mode:** a thread parked in `acquireUninterruptibly` (semaphore) is not woken by
  `Phaser.forceTermination`, so the join times out and the server can hang on `/stop` or watchdog.
  The crash report names the stuck level (good), but the process may not exit.
- **Confidence:** MEDIUM (needs crash-injection tests).
- **Proposed fix:** register all threads and interrupt/close them on termination; use
  interruptible or timed semaphore acquires in the crash path; assert no world thread remains
  after `throwCrashIfPresent`. Add a watchdog test.
- **Test:** inject a throw in `WORLD_TICK`, in `RECEIVE_TELEPORTS`, and while blocked in
  exclusive access; assert clean exit, a report naming the level, and no leaked threads.

### R-15 — No tests, no CI, empty gametest

- **Severity:** HIGH (process risk).
- **Classification:** deliverable gap.
- **Evidence:** `./gradlew test` is `NO-SOURCE`; `.github/workflows` is empty;
  `src/gametest/java/no2/worldthreader/gametest/WorldThreaderGameTest.java` is empty; one
  gametest resource fixture exists.
- **Failure mode:** every fix in Phases 2–4 is unverifiable; regressions are invisible.
- **Confidence:** CONFIRMED.
- **Proposed fix:** Phase 1 CI: build + unit tests + headless dedicated-server smoke (start, load
  3 dimensions, tick N, stop). Phase 2 adds JCStress/Lincheck and the stress harness. Every race
  fix lands with a failing-then-passing test.
- **Test:** the CI itself; a deliberately broken commit must fail.

---

## 6. Confirmed defects to fix first (Phase 2 entry criteria)

1. **R-04 `Score.pack()`** — confirmed data loss, smallest and most unequivocal fix. Land first
   with a unit test.
2. **R-02 teleport inbox `ArrayList`** — confirmed concurrent mutation; small fix, high impact.
3. **R-01 thread startup publication** — confirmed data race at construction; fix by completing
   the maps before starting threads.
4. **R-03 `EntityReference` cache** — confirmed multi-writer race; needs a design choice
   (per-dimension cache vs `AtomicReference` + validation).
5. **R-06 stale cross-dimension lookup** — check-then-act; fix with revalidation.

R-05/R-07/R-08/R-10 are audit-and-harden work that should follow, each with a targeted test.

---

## 7. Test / observability gaps

- No unit-test source set. `build.gradle` has no JUnit/JCStress/Lincheck dependencies.
- No CI. `.github/workflows` is empty.
- Gametest is empty; only one fixture. A gametest can load a world and assert cross-dimension
  behavior, but cannot directly create the multi-writer interleavings the unit tests need.
- No structured debug report: the existing check prints stack traces to stderr, not a
  deduplicated per-site report or a JSON artifact.
- No per-dimension MSPT / barrier-wait / exclusive-access counters, so Phase 4 has no baseline.
- No differential harness (`active=true` vs `false`), so vanilla parity is unverified.
- No crash-injection or `/stop`/`/reload` soak.

---

## 8. Questions requiring a decision before Phase 1

1. **26.2 vs 26.3:** **RESOLVED** (2026-11-12) — target is 26.2. The port is on branch
   `port/26.2`; see §1.
2. **Fix order:** **APPROVED** — land R-04, R-02, R-01, R-03, R-06 as small commits with tests
   before the broader static-analysis sweep.
3. **R-03 design:** **APPROVED** — start with atomic/`VarHandle` publication plus revalidation
   (removed, same level, same dimension); no per-dimension cache until contention is measured.
4. **`DEBUG` semantics:** **APPROVED** — make it per-server, but schedule after the five
   confirmed defects. Keep the gamerule name/default unchanged.
5. **Compatibility scope:** 26.2 builds found for C2ME (`0.4.2-alpha.0.43+26.2`), ScalableLux
   (`0.3.0-alpha.0.0+26.2`), VMP (`0.2.0+beta.7.236+26.2`) and FrozenLib (`2.5-mc26.2`).
   Actual reproduction is Phase 5 work; these are versions to test, not claims of compatibility.
