# Worldthreader — Phase 0 Implementation Plan

Status: **proposed, awaiting approval.** No production code has been changed.
Companion document: [`RISK_REGISTER.md`](./RISK_REGISTER.md) (evidence and risk IDs referenced as `R-nn`).

This plan follows the phases in `plan.md`. It is deliberately ordered so that **correctness fixes
with unambiguous tests land before** the broad static-analysis and architecture work, and so that
every step has a rollback point. Each numbered step is a candidate small commit; a step is not
"done" until its test exists and passes.

---

## 0. Decisions needed before starting

| # | Decision | Recommendation |
|---|---|---|
| D1 | **Target version.** `plan.md` says 26.2; the tree is already 26.3 (`gradle.properties`, `fabric.mod.json`). | Stay on **26.3**. Downgrading is a separate, riskier task and would require re-verifying all 73 mixin targets. |
| D2 | **May the five confirmed defects (R-04, R-02, R-01, R-03, R-06) land before the full static-analysis sweep?** | Yes. They are the highest-severity and easiest to test. |
| D3 | **R-03 fix shape:** per-dimension entity-reference cache vs. one cache with `AtomicReference` + level revalidation. | Per-dimension cache if the diff stays small; otherwise atomic + revalidate. |
| D4 | **`debug` scope:** global static vs. per-`MinecraftServer`. | Per-server, with a safe publication mechanism. A global static is wrong for multiple servers and for tests. |
| D5 | **Compatibility testing:** are 26.3 builds of C2ME/ScalableLux/VMP/FrozenLib available? | If not, mark untestable with a reason; never guess. |

If D1 is answered "26.2", insert the version-downgrade step described in §1.0 and re-run
inventory/target verification before anything else.

---

## 1. Phase 1 — Build, CI, baseline (goal: a trustworthy green)

### 1.0 (only if D1 = 26.2) Version downgrade
1. Change `minecraft_version`, `loader_version`, `fabric_version` and `fabric.mod.json` to the
   verified 26.2 values from <https://fabricmc.net/develop> (do not hardcode from memory).
2. Run `./gradlew build`; capture every mixin apply/target failure.
3. Re-run `javap -p` on the 26.2 merged jar for every symbol used by an `@Shadow`/`@Accessor`/
   `@Overwrite`; fix targets by hand.
4. Keep `defaultRequire` strict; a missed target must fail at startup.

**Rollback:** revert the version commit; nothing else depends on it.

### 1.1 Baseline the current green state
1. Record exact toolchain: Java reported by `java -version`, Gradle wrapper version, Loom,
   Loader, Fabric API, full `./gradlew build` output, jar checksum.
2. Add `docs/audit/BASELINE.md` with the command, log excerpt, and the headless-server smoke
   result (start, load three dimensions, tick, stop).
3. Confirm no mixin apply warnings are new (the two `@Mutable @Final` write warnings for
   `Level.thread` and `ServerChunkCache.mainThread` are expected and should be documented).

**Test:** `./gradlew build` green; smoke log shows `Done (...)` and clean stop.
**Rollback:** none (docs only).

### 1.2 CI workflow
1. Add `.github/workflows/build.yml`:
   - JDK 25 toolchain (match `build.gradle`'s `release = 25`).
   - `./gradlew build` with dependency caching.
   - Unit tests (`./gradlew test`) — will be `NO-SOURCE` until step 2.1, then must run.
   - A headless dedicated-server smoke job: start `runServer` on a non-default port with
     `worldthreader:active=true`, wait for `Done`, run `/stop` or send stdin `stop`, fail on
     non-zero exit, timeout, or `Exception`/`ERROR` matching the known-benign allowlist.
2. Use a deterministic `server.properties` fixture (no online mode, fixed port, flat world) and a
   pre-created `eula.txt` fixture; do not commit a world.

**Test:** the workflow passes on a green commit; a deliberately broken mixin target fails it.
**Rollback:** delete the workflow file.

### 1.3 Make the existing debug switch honest
1. Change `DEBUG` from a global `static` to per-server state with a documented publication
   (see R-05/D4). Keep the gamerule name `worldthreader:debug`.
2. Add the first structured diagnostic record: `(site, accessing thread, owner, object)` and
   once-per-site logging. Keep the existing chunk check (`debug/ServerChunkCacheMixin`) as-is
   except for the flag read.
3. Add a per-tick illegal-access counter (used by `/worldthreader status` later).

**Test:** a test-only illegal chunk access is reported exactly once; with `debug=false`, nothing
is logged and the counter stays 0.
**Rollback:** revert the commit; the old static flag returns.

---

## 2. Phase 2 — Correctness (main phase)

Order within Phase 2 is by confidence × impact. Do not start performance work before §2.6.

### 2.1 Test infrastructure (prerequisite)
1. Add a `test` source set with JUnit 5 and `jcstress-core` (or Lincheck) as test-only
   dependencies. Keep them out of the production jar.
2. Add `src/test/java/.../concurrency/` for owner-primitive tests and pure-logic tests.
3. Add a Gradle `jcstress` task that runs a small, bounded iteration count in CI and a larger
   count locally; document both.
4. Make sure tests do not need a live Minecraft server where a fake/unit-level object suffices
   (e.g. the teleport-inbox test can use `TeleportedEntityInfo` stand-ins and a concurrent queue
   contract test).

**Test:** an intentionally failing example test must fail in CI.
**Rollback:** remove the test source set/dependency block.

### 2.2 R-04 — `Score.pack()` persists stale values (confirmed)
1. Add a unit test that:
   - constructs a `Score`, sets value/locked/display/numberFormat through the patched accessors,
   - calls `pack()`,
   - asserts the packed fields match.
   The test must fail against the current code.
2. Fix `ScoreMixin` to overwrite `pack()` using the atomic fields. Verify
   `Score$Packed`'s constructor with `javap` first.
3. Add a save→load round-trip test (or a gametest) that restarts the scoreboard data and asserts
   the score survives.

**Rollback:** revert the `pack()` overwrite; the accessors remain thread-safe but persistence
returns to the buggy behavior (acceptable only as an emergency rollback).
**Honesty note:** this is a confirmed defect, not a race; report it as such.

### 2.3 R-02 — Teleport inbox value is a plain `ArrayList` (confirmed)
1. Write a deterministic concurrency test: N writer threads enqueue into one destination inbox
   through the real `ServerWorldExtended` API while a reader drains after a barrier; assert the
   exact multiset.
2. Replace the value with a concurrent queue (or destination-owned MPSC queue), preserving
   per-source ordering. Do not wrap with `synchronized` unless a contention measurement justifies
   it.
3. Re-run the test with enough iterations to exercise resize.

**Rollback:** revert to the `ArrayList` (returns the race); acceptable only if the new queue
changes entity ordering — then iterate on the queue design instead.

### 2.4 R-01 — Thread start during map construction (confirmed)
1. Add a test that constructs the manager with a thread-factory hook that blocks a new thread
   until the constructor has published all state; assert `isWorldThread`/`numberOfLevels` see the
   complete set. (If the class is hard to instantiate without a server, extract a small
   testable `WorldThreadRegistry`.)
2. Restructure the constructor: build both maps, register all phaser parties, publish, **then**
   start all threads in a second loop.
3. Alternatively pass the dimension key and `ThreadOwnedObject[]` directly to the thread body so
   it never reads the shared maps during startup. Prefer this plus the two-loop start.

**Rollback:** revert; the race returns but the build stays green.

### 2.5 R-03 — `EntityReference.entity` multi-writer cache (confirmed data race)
1. Add a JCStress `@Race`/`@JCStressTest` for concurrent lazy resolution from two levels.
2. Implement the chosen shape (D3): per-dimension cache or `AtomicReference` + `e.level()`
   revalidation before publishing.
3. Add a two-level functional test: the same UUID resolves in dimension A to A's entity, in B to
   B's entity or `null`, never to the other dimension's object.

**Rollback:** revert to the plain field; the race returns.

### 2.6 R-06 — Revalidate after acquiring exclusive access
1. Add a test where the entity moves dimension between the check and the lookup; assert `null`
   (or a correct re-resolution), never a foreign-level entity.
2. Revalidate `entity.level()` after `waitForExclusiveWorldAccess` and before returning.

### 2.7 Harden the remaining shared state (R-05, R-07, R-08, R-10)
For each item, write a short note in `FINDINGS.md` with the ordering argument, then either make
it safe or document why it already is:
1. **R-05 flags:** classify `DEBUG`, `isMultiThreadedPhase`, `crashReport`, `worldThreadingManager`,
   `hasServerPlayerAsOwner`, owner fields. Use `volatile`/`VarHandle` with a comment, or prove the
   phaser/semaphore happens-before edge. Remove the `TODO` in `ThrownEnderpearlMixin`.
2. **R-07 scoreboard:** turn the `ConcurrentHashMap` assumption into an enforced debug assertion;
   use `compute` for compound add/remove, or route through exclusive access.
3. **R-08 lifecycle:** add a state enum, `volatile` manager field, and join/drain on terminate.
4. **R-10 teleport singletons:** replace single-slot arriving/departing fields with an explicit
   per-teleport parameter or a queue; add an invariant assertion.

**Test:** one targeted test per item; a start/stop/`reload` soak for R-08.

### 2.8 Static analysis triage
1. Add ErrorProne concurrency checks and SpotBugs (`MT_CORRECTNESS`, `IS2_INCONSISTENT_SYNC`) as
   **non-blocking reporting** first; record the baseline in `docs/audit/STATIC_ANALYSIS.md`.
2. Triage every finding: real / false positive / pre-existing vanilla. Fix only real ones, each
   with a test or a documented justify.
3. Do not "fix" a warning by widening a lock.

### 2.9 Ownership assertions (extend, do not replace)
1. Add a central `ThreadOwnership` utility and a debug-only assert for `ServerLevel`, `Entity`,
   `BlockEntity`, `ChunkAccess`, and `SavedData`.
2. Gate it behind a `static final`/`VarHandle` read of the per-server debug flag so it is free
   when off.
3. Record once-per-site with owner + accessing stack; never flood.
4. Keep the existing `ServerChunkCache` detection working.

**Test:** a test-only illegal entity/block-entity access is caught once; off by default.

### 2.10 Crash / deadlock / livelock review
1. Crash-injection tests: throw in `WORLD_TICK`, in `RECEIVE_TELEPORTS`, and while a thread is
   blocked in exclusive access. Assert: clean shutdown, report names the level, no leaked
   non-daemon threads.
2. Audit semaphore acquisition in the crash path (`acquireUninterruptibly`) for wake-up on
   termination (R-14). Add interrupts or timed acquires in the shutdown path.
3. Document lock order: tick barrier → exclusive access → chunk-load wait. Assert it in debug.
4. `/stop` and `/reload` soak (20+ cycles) with thread-count checks.

**Rollback:** each sub-step is independent; revert a failing crash-path change before moving on.

### 2.11 Stress and differential harness
1. Scripted scenarios (server-side, no client needed):
   - nether-portal spam, ender pearls, minecarts/boats through portals, leashed mobs;
   - redstone clocks/observers/pistons/hoppers, `/execute in <dim>` command chains;
   - mass spawn/despawn, chunk load/unload bursts, join/leave/respawn/teleport storms;
   - `/locate`, map updates, `/forceload`, `/tick freeze|step|sprint`.
2. Run each with `worldthreader:active=false` and `true` on several seeds; compare block states,
   entity positions, and a world hash after N ticks. Any divergence is a bug unless it is the
   documented portal-timing difference in `docs/BEHAVIOR_DIFFERENCES.md`.
3. Record coverage honestly: a fuzz run that finds nothing proves nothing.

**Exit criterion for Phase 2:** every confirmed race has a failing-then-passing test;
`debug` shows zero illegal-access reports in the stress run; no crash-path leaks.

---

## 3. Phase 3 — Safer architecture

1. Introduce the explicit ownership model and the small cross-owner API (`runOnOwner`,
   `readSnapshot`, `exclusive`) in one audited package.
2. Move ad-hoc exclusive-access acquisitions onto that API; log remaining fallbacks once per call
   site (this feeds Phase 4).
3. Add `@DimensionConfined`, `@ServerThreadOnly`, `@ThreadSafe`; wire them into debug asserts.
4. Add the kill switch gamerule and per-dimension opt-out config.
5. Make a dimension-thread failure stop ticking cleanly, save, and crash with the dimension name;
   never leave other threads running against half-ticked state.
6. Use Java 25 features only where they are final and help (`ScopedValue` for per-tick context,
   `VarHandle` fences). No virtual threads for the tick loop.

**Rollback:** the new API is additive; keep the old path behind it until both are tested, then
delete the old path in a separate commit.

---

## 4. Phase 4 — Performance (only after Phase 2 exit)

1. Build the reproducible benchmark world and fixed script. Record MSPT p50/p95/p99 for vanilla,
   current Worldthreader, and this branch on at least two hardware profiles.
2. Measure barrier cost; evaluate phaser vs. spin-then-park hybrid on 2/4/8 dimensions.
3. Count exclusive-access events per call site; fix the top offenders first (Amdahl).
4. Thread naming/affinity hints, core-count cap, sane default when cores < dimensions.
5. Per-dimension MSPT and slowest-dimension reporting.
6. Allocation profiling of hot hand-off paths; false-sharing check on per-dimension counters.
7. Lithium/other perf-mod interplay: do not duplicate their optimizations.

Every optimization needs a before/after number and a statement of added correctness risk.
Roll back any optimization that cannot show a measured win.

**Deliverable:** `docs/BENCHMARKS.md` with method, hardware, raw numbers, and tables/graphs.

---

## 5. Phase 5 — Compatibility

For each of C2ME, ScalableLux, VMP, Ledger, Grim, Carpet, Polymer, BlueMap, FrozenLib, Update
Suppression Crash Fix:
1. Reproduce on 26.3 if a build exists; otherwise **mark untestable with the reason**.
2. Classify: our bug / their bug / inherent conflict.
3. Fix ours; write a precise upstream report with versions and stack trace for theirs.
4. Add a soft-conflict warning or auto-disable for known-bad combinations.
5. Publish the documented cross-thread API/events.

**Deliverable:** `docs/COMPATIBILITY.md` matrix.

---

## 6. Phase 6 — Features (only after 1–5 are green)

In priority order: `/worldthreader status`; `/worldthreader profile <ticks>`; debug JSON report +
strict crash-on-first-violation; config file with gamerule overrides; metrics export. Write the
short design note on why intra-dimension parallelism is out of scope (vanilla update-order
guarantees).

---

## 7. Cross-cutting workflow rules

- One concern per commit; upstream-friendly; keep MIT/2No2Name/DimThread attribution.
- Every confirmed race: **repro → root cause → fix → regression test** in `FINDINGS.md`.
- No bare `synchronized` without a contention estimate.
- Quiet logs in production; verbose only under `debug`.
- Never weaken an assertion or widen a lock to make a test pass.
- List every intentional behavior difference in `docs/BEHAVIOR_DIFFERENCES.md`.
- Stop and ask when safety vs. speed trades off or when a fix would be invasive.

## 8. Deliverable checklist (from `plan.md`)

- [ ] `docs/audit/RISK_REGISTER.md` (this audit — done)
- [ ] `docs/audit/FINDINGS.md` (per-race repro/cause/fix/test — grows during Phase 2)
- [ ] Buildable 26.3 jar + green CI
- [ ] Unit + JCStress/Lincheck + stress + differential tests
- [ ] `docs/BENCHMARKS.md`
- [ ] `docs/ARCHITECTURE.md`
- [ ] Updated `README.md` / `CHANGELOG.md`
- [ ] Final report (fixed / remaining risk / unverified / next steps)
- [ ] `docs/BEHAVIOR_DIFFERENCES.md`

## 9. Definition of done (acceptance)

- 3+ dimensions for a multi-hour soak under the stress harness with `debug` on: zero
  illegal-access reports, zero differential divergences.
- No deadlock across repeated start/stop/crash-injection cycles.
- Measured MSPT improvement vs. the current build on two hardware profiles, or an honest
  statement that none was achieved.
- Every open compatibility issue fixed, reproduced-and-reported upstream, or marked untestable
  with a reason.

## 10. Immediate next actions after approval

1. Answer D1–D5 (§0).
2. Land §1.1 baseline + §1.2 CI (no behavior change).
3. Land §2.1 test infrastructure and §2.2 `Score.pack()` fix (first failing-then-passing test).
4. Proceed in the §2.3 → §2.6 order.
