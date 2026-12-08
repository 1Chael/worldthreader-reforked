# Audit progress checkpoint

Current `port/26.2`, Worldthreader 3.1.0 MC26.2. No push. `plan.md`. 

## Known open items
- **Six paused cases** (not verified; not fixed): `in-swap-start`, `in-swap-end`, `in-exclusive-access`, `in-release-level`, `in-reacquire-level`, `between-within-tick-barriers` variant. 
- **R-05** per-dimension thread count + per-dimension scheduling. 
- **R-07..R-10** shared-state deeper verification + residual mod conflicts. 
- **R-11..R-13** paused reliability/probes + bounded-wait follow-up. 
- Non-participant threads (e.g. Ledger) see mid-tick; Fix A not expanding. 
- DimThreads reforks not tested on MC26.2; S8 + perf not run.

## `EntityReferenceCache.snapshot()` hotfix
- CONFIRMED NPE regression R-03 `6efdf20`; `<init>*`; all construction paths; cache null rejection; vanilla non-null fallback; checkCrossDimensionAccess containment.
- Red tests verified on `HEAD`; full test suite **74/0**; corrected containment tests + targeted suite green. **Full `build`, jcstress, smoke, startup stress, `CONTROL-A`: NOT run / stopped**; full-build attempt killed. No Fix A/B; no new locks; no push; `plan.md`.

## `/worldthreader`, per-dimension stats, config replacement
- Command `/worldthreader info|active|debug|stats|stats reset|stats <dimension>|watchdog|help`, op2, suggestions, snapshots, inactive.
- `DimensionStats` + `RollingWindow` + renderer; per-dim compute/barrier/exclusive + p95/EWMA + main; 1200 + totals; reset.
- `WorldThreaderConfig` `config/worldthreader.json`; `activeAtStart`, `debug`, `boundedWaitSeconds`, `watchdogThresholdSeconds`; legacy `worldthreader:active` migration only; `worldthreader:active` read-only registration (conditional); `worldthreader:debug`, `worldthreader:bounded_wait_seconds` removed.

### Verification and migration
- `./gradlew clean build`; `cleanJcstress jcstress`; smoke (3 dimensions); startup stress **1**; **88 test-METHODS / 0 / 0**.
- `DimensionStats.recordTick` measured **32 ns/op, 0 allocated bytes/op** (100k ops after warmup); `RollingWindow.add` **0 bytes/op**; full 3-dim baseline overhead + `%` **UNVERIFIED**, so no `stats on` fallback invoked.
- Real headless active=true: 3 `RUNNING`, `stats` 3 rows; active=false: inactive + no world threads; `active` saved next-start not running; `debug` live + saved; `CLEAN_EXIT`. `stats reset` unit + command registered; reset output headless **UNVERIFIED** in ad-hoc probe.
- Legacy `active=false` (i.e. saved `worldthreader:active=false`) `WorldThreaderConfig.read(missing, false)` unit tested; saved `worldthreader:active` read only when no new config. Actual old-world restart verified on copied original `worldthreader:active=false`. `worldthreader:debug`, `worldthreader:bounded_wait_seconds` replaced; read-only registration retained; legacy `worldthreader:active` read-only migration.
- `CONTROL-A` **not run / stopped**; stress **not 20×**; no push. Commits `095e1e6`, `3e6ee5b`, `37e6819`, `f419d4d` + docs.
- **UNVERIFIED:** full per-tick baseline overhead + `%`, exact `stats reset` headless output in ad-hoc probe, production bisect, other mods, full hang matrix, `CONTROL-B/C`, jcstress per-test iteration count. `CONTROL-A` passed.

## Release prep `release/reforked-beta1`
- Renamed **Worldthreader Reforked**; id `worldthreader_reforked`; version **4.0.0-beta.2+mc26.2**; original Java package + `/worldthreader`.
- Resources/mixins/accesswidener/config/logger/thread/watchdog/startup renamed; conflict original `worldthreader`; legacy `worldthreader:active=false` migration test; neutral icon; MIT + original + 1Chael credit; original repo links.
- Publishing plugin + upstream IDs/tokens + project IDs disabled; commented placeholders only; no push/tag/GitHub rename/upload.
- Verification `clean build`, `cleanJcstress jcstress`, smoke 3D, `CONTROL-A`; **90 test-METHODS / 0**; jar id/version + 71 mixins; inert `FaultInjection`; artifact inspection; secret + local-path scan; jar-only Fabric API server 3D + `info` + `stats`.
- **Not run:** startup stress **20×** (partial 8 + stopped; separate killed attempts not counted), `CONTROL-B/C`, full `CONTROL-A/B/C`, per-tick baseline `%`, other mods/production.
- Jar `worldthreader-reforked-4.0.0-beta.2+mc26.2.jar`; SHA-256 `59370ca6b59664168088c8c32fa17b0ba395d8cc4c9b0f0e7851f0f93871c21c`.
- **STOP at G1.** `plan.md` untracked; `agent-generated reports removed in public-clean`.

## Published `4.0.0-beta.2+mc26.2`
- Released versions: `4.0.0-beta.1` repo checkpoint `9e501c4`; `4.0.0-beta.2+mc26.2`; no other remote releases before publishing.
- Release branch `release/reforked-beta1-clean` pushed `origin release/reforked-beta1-clean:main`; remote `main` + tag **`v4.0.0-beta.2`**; release commit `a60e9b3`.
- GitHub **pre-release**: `https://github.com/1Chael/worldthreader-reforked/releases/tag/v4.0.0-beta.2`.
- Jar `release-artifacts/worldthreader-reforked-4.0.0-beta.2+mc26.2.jar`; SHA-256 `59370ca6b59664168088c8c32fa17b0ba395d8cc4c9b0f0e7851f0f93871c21c`;
  `sha256sum -c`; GitHub downloaded asset + `cmp`; SHA match. Checksum file `release-artifacts/worldthreader-reforked-4.0.0-beta.2+mc26.2.jar.sha256`.
- Sources jar not attached. Backups + `checkpoint/pre-release-beta1`, `backup/release-reforked-beta1`, `backup/pre-commands`, local `fix/crash-ownership`, `release-artifacts/`, `plan.md` not pushed. No force-push; no `--all`/`--mirror`; no upstream/PR; no production server changes.
- **Modrinth:** left to user; `<MODRINTH_PROJECT_URL>` placeholders retained; no `MODRINTH_TOKEN`, project check, upload, edit, or supersede.
- **Open items:** six paused cases; **R-05**; **R-07..R-10**; **R-11..R-13**; no production run of `4.0.0-beta.2` yet; no claim `CONTROL-A/B/C`, startup 20×, jcstress per-test, per-tick `%`, other-mod/production verification, original-name/slug reservation, original-author approval.
- Final scan `totalHits=0`, `patternCounts={}`, `claudeFilesRemaining=0`, `evidenceDumpsRemaining=0`, `scan=CLEAN`, no matching values printed. **Local doc update + one push to `main`; STOP before any further push/tag/upload.**
