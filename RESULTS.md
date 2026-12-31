# RESULTS — autonomous run
## Crash (inactive Enderman NPE)
- Status: in progress

## Crash fix (done)
- Red test InactiveManagerNullTest failed on old code (missing helper), passes after fix.
- Audit: only NeutralMobMixin lacked null guard; beta.3 has same bug (STATIC from tag).
- Live check: active=false, angry Enderman (AngryAt set), sprint 1200 ticks — Sprint completed, no NPE.
- Merged: fix/inactive-manager-nulls -> dev (edabc08).

## Benchmark protocol update
- Baseline reuse allowed while build/world/settings unchanged; rerun once per session.
- Screen at 15 dims x3 runs; confirm 3+15 x5 only if beats noise by >5%.
- Production server (fabric-server-launch.jar, MC 26.2, loader 0.19.1) for true jar-removed control.
- Note: gamerule maxEntityCramming does not parse on 26.2; dropped from bench pack.

## Bench load update
- User suggests Carpet fake players (fabric-carpet-26.2+v260616.jar in PatchPolymer test-server mods) as bot load: real ServerPlayer ticking, no client.
- Plan: add carpet jar to production bench server mods; template setup spawns one fake player per dimension and teleports it into that dimension's load area.

## Baseline 15 dims installed (production server, fixed heap 2G, AlwaysPreTouch, Ryzen 5 6600H 6c/12t @ ~2GHz)
- Sprint mspt: 12.35 / 12.07 / 12.75 (median 12.35, spread 5.5%)
- tickBreakdown avg: total 11.55ms cpu 5.83 barrier 4.82 (barrier2 post-tick sync 4.20) exclusive 0.05 other 0.87
- acquisitionsPerTick: MinecraftServer.acquireSingleThreadedWorldAccess=0.067
- Trial 3 dims: inst 2.11ms vs off 1.74ms (off ERROR is saved gamerules parse, stripped per-run now)
- Floor: pending off15 run. Rough estimate from user np-15 (different settings): ~66ms/12 cores = 5.5ms.

## Floor + torture + slot experiment
- Off (jar removed) 15 dims: 58.48ms -> rough floor 58.48/6 physical cores = 9.7ms. Current 12.35ms = ~27% above floor.
- Torture baseline (installed): WT-PASS counters + entities.
- Slot-limit experiment (exp/slot-limit, NEEDS REVIEW, not merged): torture PASS at slot=6 and slot=1 (no deadlock).
- Screening at 15 (slot 6/8/12 x3 runs each) in progress; pass bar: median < 11.73ms (5% under baseline median, beyond 5.5% noise spread check).

## Slot-limit screen at 15 dims — DISCARDED
- slot6 median 12.61ms, slot8 12.55ms, slot12 12.32ms vs baseline 12.35ms (noise spread 5.5%).
- No value beats baseline by 5%. Discarded per loop rules; branch exp/slot-limit kept unmerged, labelled NEEDS REVIEW.
- Torture passed at slot=6 and slot=1 before screening.

## Heap 3G screen — DISCARDED
- heap3 median 12.53ms vs baseline 12.35ms. No gain. (GC was only ~1.1% of JFR time.)

## Ring-off screen — DISCARDED as optimization; timestamp reuse kept as hygiene
- ringoff median 12.39ms vs baseline 12.35ms. No gain.
- Third consecutive failed experiment (slot-limit, heap3G, ring-off) -> stop rule met.
- Kept: timestamp reuse in WorldThreadProgress (behavior-neutral), merged to dev. Ring toggle dropped before merge.
- JFR at 15 (jfr15x.jfr): readable by jdk25 jfr tool. GC total pause 0.762s/69s (~1.1%). ExecutionSample hotspots are vanilla blockstate/collision (PalettedContainer.get, BlockCollisions) = entity movement work. ThreadPark: 9818/10989 parks are Phaser$QNode.
- Floor: off15 58.48ms / 6 physical cores = 9.7ms rough floor vs current 12.35ms (~27% above). Not within 20% by rough formula, but stop rule is the 3-fail rule.
- 6/9/12 confirmation runs: NOT RUN (stop rule met first).

## Beta.5 prep (31 Dec)
- Crash safety: markers in overworld+nether survived inject-hang crash + restart (MARKER-*-OK, no save errors).
- Player data (test mod: UUID map, cached player, mixin field, Fabric attachment, CCA): without WT all survive; with WT swap identity changes, UUID map + CCA survive, mixin field LOST, Fabric attachments were LOST -> fixed by copying Entity.dataAttachments on swap (verified live ATTACHOK after tp+portal; red test first). Rest lost: ServerPlayer.camera (fake-player artifact), previousDimension/Location (expected).
- Removed-mixin analysis (26.4): dispense result-returning API, console queue+server-thread source creation — no shared-field writes, no fix needed.
- Timer cost: ~0.41us/tick/dim from clock calls (microbench); in-vivo on/off unverified.
- verify-all beta5: all branches 138/138 tests, boot ready. Variant boots 26.1/26.1.1/26.4 ready.
