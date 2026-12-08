# Modrinth listing — Worldthreader Reforked

Project URL: `<MODRINTH_PROJECT_URL>`
Title: **Worldthreader Reforked**  
Version name/number: **4.0.0-beta.2**
Artifact version: **4.0.0-beta.2+mc26.2**
Channel: **BETA**  
License: **MIT**  
Original copyright: retained; modifications © 1Chael; `Worldthreader Reforked is a modified fork of Worldthreader by 2No2Name.`

## Short summary (under 100 chars)

Experimental fork of Worldthreader with per-dimension stats and reliability fixes.

## Body

> **BETA / EXPERIMENTAL. Back up your world. Not for production servers without testing.**
>
> **Unofficial fork**, not endorsed by the original author. Conflicts with original **Worldthreader**; only one may be
> installed. Original project: **Worldthreader by 2No2Name**, MIT, `https://github.com/2No2Name/worldthreader`,
> Modrinth `https://modrinth.com/mod/worldthreader`. Consider messaging original author **2No2Name** first.

**Worldthreader Reforked** ticks dimensions in parallel while synchronizing at barriers to reduce tick imbalance and
preserve many advanced-redstone timings. It keeps the original goal while adding reliability, diagnostics, per-dimension
timing, persistent configuration, `/worldthreader`, resettable windows, bounded waits + watchdog reports, crash cleanup,
safe publication, `EntityReferenceCache`, scoreboard + teleport + startup checks. **No unverifiable performance numbers.**

### What differs from upstream

- `/worldthreader info|active|debug|stats|stats reset|stats <dimension>|watchdog|help`, op level 2, suggestions.
- Per-dimension + main **compute / barrier / exclusive / idle**; **p95 + EWMA**; rolling ~1200 + since-start; reset.
- `activeAtStart`, `debug`, `boundedWaitSeconds`, `watchdogThresholdSeconds`.
- `worldthreader:active`, `worldthreader:debug`, `worldthreader:bounded_wait_seconds` replaced; read-only legacy
  registration retained for old worlds. `worldthreader:additional_entity_tick_after_teleport` retains original key.
- Legacy `worldthreader:active`, `worldthreader:debug`, `worldthreader:bounded_wait_seconds`, and
  `worldthreader:additional_entity_tick_after_teleport` registrations kept read-only for old-world loading.
  `worldthreader:active=false` can seed false only when no new config exists; other old values are ignored; `/gamerule` cannot set removed.
- `activeAtStart` read once at server start; restart to apply; `/worldthreader active` saves next start, never changes running.
- Reliability + diagnostic fixes; no Fix A/B redesign; no gameplay intention beyond documented corrections.
- **Renamed** id/name/resources; Java package `no2.worldthreader`; command remains `/worldthreader`; config moves to
  `config/worldthreader_reforked.json`; stall files `worldthreader_reforked-stall-*.txt`; conflicts original `worldthreader`.

### Install + requirements

- **Minecraft 26.2**, **Fabric Loader 0.19.1+**, **Java 25**, **Fabric API 0.152.2+26.2 or newer 26.2**.
- Fabric API **required**. **Server required**; **client unsupported/optional**; client + single-player works if installed.
  `fabric.mod.json environment="*"` permits either side; Modrinth listing recommendation is server required / client optional.
- Remove original `worldthreader`. Back up world + test first.

### Configuration

```json
{
  "activeAtStart": true,
  "debug": false,
  "boundedWaitSeconds": 60,
  "watchdogThresholdSeconds": 15
}
```

Invalid config uses defaults + one warning. `activeAtStart=false` starts single-threaded. No `worldthreader` claim of parity.

### Known issues + unverified

- Beta; no full production-stability guarantee; no benchmark claims; measure on your hardware + workload.
- **A crash could throw a secondary C2ME `Async update chunks` error because thread ownership was not restored; fixed in the next build.**
- **A crash can fail the shutdown save, so keep backups.**
- **beta.1 could crash an empty paused server after `boundedWaitSeconds`; workaround: raise `boundedWaitSeconds` in the config or disable `pause-when-empty-seconds` in `server.properties`.**
- Six paused fault-injection hang cases; R-05; R-07..R-10; R-11..R-13; full hang matrix; `CONTROL-A/B/C`;
  `CONTROL-A` preflight passed; **not full** `CONTROL-A/B/C` matrix.
- Clean build + jcstress + 3-dim smoke + startup stress results must be quoted only from actual runs;
  startup stress 20× stopped per request on pre-rename preflight; rename verification separately recorded.
- Full per-tick baseline + `%` **UNVERIFIED**. `DimensionStats.recordTick` **32 ns + 0 B/op** measured; not a full per-tick claim.
- Large modpacks + C2ME + VMP + Lithium + Ledger + ServerCore + Vanish + Arcade + Spark + production only partly tested.
- **Ledger** / non-participant threads see mid-tick state; serialization belongs upstream.
- Production bisect + other-mod interactions + real original-name/slug reservation + original-author approval **UNVERIFIED**.
  Actual copied original `worldthreader:active=false` restart passed; `CONTROL-A` passed. No DimThreads code. No upload or publishing by this repo prep.
- No secrets, tokens, personal data, local paths, or server names should be attached.

### Bug reports

Attach **`crash-reports/worldthreader_reforked-stall-*.txt`**, `logs/latest.log`, `logs/worldthreader_reforked-startup.txt`,
MC/Fabric/Fabric API versions, full mod list, `config/worldthreader_reforked.json`, reproduction steps, `activeAtStart`
state, output of `/worldthreader info`, `/worldthreader stats`, `/worldthreader watchdog`; test with original Worldthreader
removed and `activeAtStart=false`, then other mods. Redact names, IPs, UUIDs, paths, secrets, tokens, server names.
Report this fork's bugs here; do not report unrelated mods until reproduced without this fork + without original Worldthreader.

### Tags + categories + environment

- **Categories/tags:** Optimization, Utility, Reliability, Diagnostics; **Fabric** loader; **server-side**;
  suggested Modrinth tag slugs `optimization`, `utility`, `reliability`, `diagnostic`, `server`, `fabric` (final tag picker
  must match Modrinth's offered tags).
- **Environment:** server **required**; client **unsupported/optional**; Fabric `environment="*"`; game version 26.2.

### Version entry

- **Name:** Worldthreader Reforked 4.0.0-beta.2
- **Number:** 4.0.0-beta.2
- **Channel:** BETA
- **Changelog:** see `CHANGELOG.md` `4.0.0-beta.2+mc26.2`
- **Game versions:** 26.2
- **Loaders:** Fabric
- **Dependencies:** Fabric API required; Fabric Loader 0.19.1+; Java 25
- **Primary file:** `worldthreader-reforked-4.0.0-beta.2+mc26.2.jar`
- **Local jar path:** `release-artifacts/worldthreader-reforked-4.0.0-beta.2+mc26.2.jar`
- **SHA-256:** `59370ca6b59664168088c8c32fa17b0ba395d8cc4c9b0f0e7851f0f93871c21c`
- **Sources jar:** `build/libs/worldthreader-reforked-4.0.0-beta.2+mc26.2-sources.jar` (optional; verify before upload)
- **Source:** `https://github.com/1Chael/worldthreader-reforked`
- **Issues:** `https://github.com/1Chael/worldthreader-reforked/issues`
- **Wiki:** `https://github.com/1Chael/worldthreader-reforked/wiki`

### Credits + disclosure

Original **Worldthreader** by **2No2Name**, MIT; original repo `https://github.com/2No2Name/worldthreader`.
Modifications **1Chael**. Inspiration from the **DimThreads** family; **no DimThreads code used**.
Fork, release-prep, diagnostic + feature work are **AI-assisted**; only evidence listed as run counts; all other items
are marked UNVERIFIED. Inherited original icon byte-matched `origin/develop` + replaced neutral; no banner/logo shipped; visual check unverified.
