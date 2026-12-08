# Worldthreader Reforked

> **BETA / EXPERIMENTAL.** This is an **unofficial fork**, not endorsed by the original author. Back up your world.
> It is not for production servers without testing. No performance benchmark claims.

**Worldthreader Reforked** keeps Worldthreader's per-dimension parallel ticking while adding reliability, diagnostics,
`/worldthreader` controls, per-dimension + main timing statistics, bounded waits, safe cleanup, and persistent configuration.
Java packages remain `no2.worldthreader`; Fabric mod id is `worldthreader_reforked`; command root remains `/worldthreader`.
**It conflicts with original `worldthreader`; only one may be installed.** Version `4.0.0-beta.2+mc26.2`.

## What differs from upstream Worldthreader

- `/worldthreader info`, `active`, `debug`, `stats`, `stats reset`, `stats <dimension>`, `watchdog`, `help` (op level 2).
- Per-dimension compute/barrier/exclusive timing; rolling ~1200 ticks + since-start; p95 + EWMA; main-thread timing;
  idle/speedup/share; allocation-free per-tick collection; stall + debug reports.
- `worldthreader:active`, `worldthreader:debug`, `worldthreader:bounded_wait_seconds` are replaced.
- `worldthreader:active`, `worldthreader:debug`, `worldthreader:bounded_wait_seconds`, and original
  `worldthreader:additional_entity_tick_after_teleport` may remain registered read-only; old values are ignored and
  `/gamerule` cannot set removed rules. `worldthreader:active` alone can seed migration when no new config exists.
- `activeAtStart`, `debug`, `boundedWaitSeconds`, `watchdogThresholdSeconds` persist in `config/worldthreader_reforked.json`.
- `activeAtStart` is read once at server start; restart to apply. `debug` is live per server.
- `worldthreader:active=false` saved in an old world can seed `activeAtStart=false` only when no new config exists.
- Reliability, diagnostic, startup-order, barrier, exclusive-access cleanup, `EntityReferenceCache`, scoreboard,
  teleport, safe-publication, bounded-wait fixes inherited from upstream Worldthreader; no Fix A/B redesign.

## Install

1. Requires **Minecraft Java Edition 26.2**, **Fabric Loader >=0.19.1**, **Java 25**.
2. Requires **Fabric API 0.152.2+26.2 or newer 26.2 build**.
3. Install only **Worldthreader Reforked**; remove/uninstall original **Worldthreader**.
4. Put the jar in `mods/`. Server-side installation is sufficient; client + single-player installation works.
   Modrinth environment: server required; client unsupported/optional; `fabric.mod.json` uses `environment="*"`.
5. Back up worlds. Original **Worldthreader** conflicts with `worldthreader_reforked`.

## Commands

Requires Fabric API; permission **op level 2**.

- `/worldthreader info`
- `/worldthreader active [true|false]` — saved next start; **never changes currently running mode**
- `/worldthreader debug [true|false]`
- `/worldthreader stats`
- `/worldthreader stats reset`
- `/worldthreader stats <dimension>` e.g. `minecraft:overworld`, `minecraft:the_nether`, `minecraft:the_end`
- `/worldthreader watchdog`
- `/worldthreader help`
- `/gamerule worldthreader:additional_entity_tick_after_teleport <true/false>` — default false

## Configuration

`config/worldthreader_reforked.json`:

```json
{
  "activeAtStart": true,
  "debug": false,
  "boundedWaitSeconds": 60,
  "watchdogThresholdSeconds": 15
}
```

Invalid JSON/shape/value falls back to defaults with one warning. `boundedWaitSeconds` and `watchdogThresholdSeconds`
must be positive. `active` remains start-time only. `/worldthreader active` writes `activeAtStart`; it does not rebuild
or stop currently running world threads. Runtime changes to legacy `worldthreader:active`, if shown by vanilla, are ignored.

## Known issues

- Beta; no full production-stability guarantee. Original Worldthreader conflicts.
- **A crash could throw a secondary C2ME `Async update chunks` error because thread ownership was not restored; fixed in the next build.**
- **A crash can fail the shutdown save, so keep backups.**
- **beta.1 could crash an empty paused server after `boundedWaitSeconds`; workaround: raise `boundedWaitSeconds` in the config or disable `pause-when-empty-seconds` in `server.properties`.**
- Six paused fault-injection hang cases; R-05; R-07..R-10; R-11..R-13.
- Large-modpack, other-mod, C2ME, VMP, Lithium, Ledger, ServerCore, Vanish, Arcade, Spark, production retests only partly tested.
- **Ledger** / other non-participant threads can see mid-tick state under Fix A; correct serialization belongs upstream.
- Full per-tick baseline overhead + percentage, real old-world full restart, production bisect, full hang matrix, full
  fault-injection matrix, jcstress per-test counts, `CONTROL-A/B/C`, no performance claims without measurement + spread.
- Original assets replaced with a neutral placeholder because inherited artwork could not be cleared here.

## Bug reports

Include `crash-reports/worldthreader_reforked-stall-*.txt`, `logs/latest.log`, `logs/worldthreader_reforked-startup.txt`,
MC/Fabric/Fabric API versions, complete mod list, `config/worldthreader_reforked.json`, reproduction steps, whether it
happens with original Worldthreader removed + `activeAtStart=false`, and whether it happens without other mods.
Redact names, IPs, UUIDs, paths, secrets, tokens, server names before sharing. Report bugs to **this fork's tracker**,
not upstream until reproduced without this fork.

## Credits

- Original **Worldthreader** by **2No2Name**, MIT; original repo `https://github.com/2No2Name/worldthreader`;
  Modrinth `https://modrinth.com/mod/worldthreader`; CurseForge `https://www.curseforge.com/minecraft/mc-mods/worldthreader`.
- Original copyright remains in `LICENSE`; this fork adds modifications by **1Chael**.
- Inspiration from the **DimThreads** family; **no DimThreads code used**.
- Fork + release prep + diagnostic/feature work on this branch are **AI-assisted**; tests/evidence are reported only
  where run, and unverified items are labeled.

## License

MIT. See `LICENSE`. Original copyright notice retained; `Worldthreader Reforked is a modified fork of Worldthreader by 2No2Name.`
