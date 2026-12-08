# Improvement proposals — analysis only

**Not implemented.** No production changes. No Fix A/B. No `active`. No locks/exclusive. No push to Worldthreader. No claims without measurement. 

## Ranked `(benefit × confidence)/risk`

1. **P0 `try/finally` + barrier terminal cleanup + phase attribution.** CONFIRMED DimThreads `swapThreadsAndRun` no `finally`; WT `barrier` safe-point. Verify `releaseLevel/reacquireLevel`, `tryGiveAway`, `setMultiThreadedPhase`, `terminate`. Benefit reliability. Risk shared protocol. Red injected exception + `slow-construct`. **No new lock; approval.** Not safe preapproval. 
2. **P1 Construction safe-publication stress in CI.** CONFIRMED `a320c61`; committed `8421092` + `242ee72`. Proposal add `scripts/startup-stress-probe.sh`. Benefit prevent startup NPE. Low risk. **Safe investigation; implement separately only if asked.** 
3. **P1 Per-world-thread health state + detailed stall report.** CONFIRMED `StallWatchdog`, `phase`, barrier + exclusive state. Propose `RUNNING/WAITING/FAILED`, last exception, slowest. Benefit diagnosis. Low risk. **No auto-fallback.** 
4. **P2 Bounded waits with existing `terminate`, preserve safe failure.** CONFIRMED no `awaitCompletion(timeout)`. Risk crash vs corruption. **Approval** + red hang test. 
5. **P2 Measure `tickBarrier` + `withinTickBarrier` + exclusive + per-dimension work.** CONFIRMED log L590. Proposal test-only `System.nanoTime`, no per-tick allocation; benchmark. 
6. **P3 Slim mixin split.** 71 WT vs 8 DimThreads; no proof which removable. Proposal `core`,`dimension`,`scoreboard`,`poi`,`command`,`compat`. **No hot-path.** 
7. **P3 Compatibility matrix + per-mod guidance.** C2ME,Lithium,Ledger,EC,Carpet,Spark,POI,Arcade. **No patch other mods.** EC `+wt1` local separate. 
8. **P4 Optional per-dimension quarantine / skip-crash.** DimThreads `dimthread_skip_crashing`, `IGNORE_TICK_CRASH`, world-corruption warning. Benefit uptime; **approval** + parity + crash containment. **No `skipCrashing`.** 

## Benchmark protocol

Fixed seed; MC26.2; 3 dims; vanilla vs WT HEAD; fixed duration; same world; synthetic per-dimension entity storm; 5 runs; fresh JVM; interleaved. MSPT mean/p95/max; `tickBarrier`, `withinTickBarrier`, exclusive hold + request, per-dimension busy; imbalance `slowest-fastest`. Host specs. **No result**. 

## Not throwing away WT protections

Keep cross-dim `TeleportInbox`, player swap, entity reference, failed teleports, scoreboard, POI, safety scan (not touching Fix A/B), `active` start-time. 
