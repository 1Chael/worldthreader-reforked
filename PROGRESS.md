# PROGRESS — `worldthreader:active` start-time only

No push. `plan.md` untouched. `PORT=26.2`. 

## Step 1 done
`docs/audit/evidence/real-crash-active-false/ANALYSIS.md` + `c2me-crash-report.
txt` + `log-extracts.txt`. **Feasible:** `ACTIVE` readable first `tickChildren`;
`WorldThreadingManager` lazy; no startup config. 

## Next
Red test `ActiveStartOnlyTest`. Commit. Implement latch. 


## Verification
build 43/0; jcstress OK; smoke OK. `REPORT.md`. 
## Probe
`scripts/toggle-ignored-probe.sh`; **not run**; no live claims.


## Essential Commands dimension change
Evidence `docs/audit/evidence/essential-commands-dimension/`. `ANALYSIS.md`. No code changed; no root cause proven. Need latest.log + live repro.

## EC source read
Tag 0.41.0-mc26.2 read. H1 stale player INFERRED; not reproduced; no red; no fix.

## Startup NPE `a320c61`
Confirmed constructor order; safe-publication fix; uncaught handler; red 10000; stress 20/20. Separate EC issue not started.

## EC `/spawn` upstream route
`UPSTREAM_ISSUE.md`, `WORLDTHREADER-FINDING.md`. CONFIRMED `PlayerData`, `PlayerList.respawn`, `PlayerListMixin`, WT swap; INFERRED stale. No WT/EC code. `active` start-time only. Vanilla `/tp` works. Rejoin workaround. Propose event parity; **STOP AND ASK**. User wants EC patch, but instructed no WT/EC code.

## Cheap ordering check
CONFIRMED `PlayerList.respawn` `restoreFrom` + WT `PlayerListMixin` calls it; not confirmed skip/reorder. `CHEAP-CHECK.md`. No fix. Upstream issue route.

## EC `+wt1` local patch
No WT change. Branch `fix/stale-player-after-dimension-change`. `PlayerData.getLivePlayer` UUID + refresh; PlayerTeleporter/TeleportManager/QueuedTeleport/PlayerData.onTickEnd; offline cancel; `+wt1`. Build green. `/spawn`,`/warp` partial live; `/home` not verified. No push.

## DimThreads analysis continued
71-row mixin inventory generated; proposal doc; comparison complete; analysis only.

- `BarrierFinally` + `WorldThreadingManager.barrier` + `ServerWorldTicking` `finally`; safe release/reacquire; red→green.

- `WorldThreadHealth` RUNNING/FAILED/TERMINATED + lastException; stall + crash; mark lifecycle.

- debug metrics: barrier wait, exclusive hold, per-dim tick; once/min debug; atomic; no per-tick.

- `worldthreader:bounded_wait_seconds` default60; barrier + exclusive tryAcquire timeout; watchdog + handleCrash; no silent.

- verify: build + jcstress + smoke + startup20 + CONTROL-A + between-within-tick-barriers PASS.

- ship cleanup 1: quiet logs (one-line stall + file + 60s; Fix A 3-line preview/debug; startup 3 lines; no printStackTrace/stderr; metrics debug).

- ship cleanup 2: FaultInjection/test-only inert proof; `javap` jar; no `wt-identity`; not moved.

- ship cleanup 3: changelog; `docs/audit/PROGRESS`; `.gitignore`; real test method count; version unchanged.
