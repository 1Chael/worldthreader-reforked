# Static analysis triage — Worldthreader 3.1.0 / MC 26.2

## Tools (existing; not newly added)
- **errorprone 5.2.0** (`net.ltgt.errorprone`, `error_prone_core 2.52.0`): build warnings only (e.g. UnusedMethod/UnusedVariable/BadInstanceof/ReferenceEquality); `./gradlew build` **BUILD SUCCESSFUL**. Non-blocking warnings noted; not silencing.
- **SpotBugs 6.5.13** (`com.github.spotbugs`): `./gradlew spotbugsMain` **BUILD SUCCESSFUL**, report `build/reports/spotbugs/main.html`. **No findings blocking.** (triage list not exhaustively manually reviewed here.)
- No new analysis tool; not a full security review. **`STOP` not triggered.**

## Exclusive-access protocol (focus)
- `WorldThreadingManager` delegates to no-Minecraft-type `ExclusiveAccess`; `ExclusiveAccessPolicy`.
- **No `synchronized` added. No new locks.** Existing `public synchronized void handleCrash`. No bounded reclaim. No hot-path exclusive. No auto-fallback. No gameplay/save change.
- **Fix A** only six injected getters + participant policy; **Fix B** `terminate`/`handleCrash`. **Scoreboard unchanged.**
- `StallWatchdog` report-only (no mutate/interrupt/vanilla; `JDK findDeadlockedThreads` info). `FaultInjection` test-only (`ENABLED` static-final false). `active`/`debug` unchanged. `worldthreader.mixins.json` 71.

## Stress test
- `ExclusiveAccessTest` (@Timeout hard timeout, daemon, deterministic, `@AfterEach terminate`), `ExclusiveAccessPolicyTest`, `FaultInjectionTest`, `FaultInjectionTest2`, `StallWatchdogTest`, `WorldThreaderMixinPluginTest`, `ActiveFalseProofTest`. **unit tests 39/0.**
- `jcstress` (`EntityReferenceCacheJcStress`, `@JCStressTest`; `cleanJcstress jcstress`) **BUILD SUCCESSFUL** (`build/tmp/jcstress/jcstress-results-*.bin.gz`); **not re-counting 16; real `@JCStressTest`=1**. `JCStress` concurrency stress. Hard `timeout` on `./gradlew`.
- `hang-probe.sh` harness contract + controls `CONTROL-A/B/C`; `jcmd Thread.print -l` ×3; watchdog report-only.
- `scripts/smoke-server.sh` **OK MC 26.2**.

## CI (existing `.github/workflows/build.yml`)
- `./gradlew build` (`test` + **spotbugs** + `jcstress`? check; currently `build` line; jcstress separate in our runs). smoke `scripts/smoke-server.sh`. 
- **Not added this round.** Recommend CI `./gradlew build jcstress spotbugsMain` + smoke; report-only spotbugs first. 

## UNVERIFIED
- Full manual SpotBugs triage; errorprone warnings not fixed. No new findings proven. Not a guarantee no data races. 
