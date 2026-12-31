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
