# Worldthreader — 26.2 compatibility matrix (Phase 0/5 seed)

Target: **Minecraft 26.2, Fabric**. This file records *versions that exist*, not claims of
compatibility. Reproduction status is updated in Phase 5.

| Mod | 26.2 Fabric build | Source checked | Status |
|---|---|---|---|
| C2ME | `0.4.2-alpha.0.43+26.2` | Modrinth version page (published 2026-08-14) | available, untested |
| ScalableLux | `0.3.0-alpha.0.0+26.2` | Modrinth versions page | available, untested |
| VMP (Very Many Players) | `0.2.0+beta.7.236+26.2` | Modrinth version page | available, untested |
| FrozenLib | `2.5-mc26.2` | Modrinth version page | available, untested |
| Ledger | not checked yet | — | Phase 5 |
| Grim | not checked yet | — | Phase 5 |
| Carpet | not checked yet | — | Phase 5 |
| Polymer | not checked yet | — | Phase 5 |
| BlueMap | not checked yet | — | Phase 5 |
| Update Suppression Crash Fix | not checked yet | — | Phase 5 |

Rules:

- If a 26.2 build does not exist when Phase 5 starts, mark the mod **"untestable on 26.2"** with the
  reason. Do not guess behavior or block on it.
- Any reproduction must record exact mod version, Fabric Loader version, Fabric API version,
  world seed, and the full stack trace.
- Classification: our bug / their bug / inherent conflict. Fix ours; report the rest upstream.


## Worldthreader `active` start-time + C2ME/Ledger evidence

- `worldthreader:active` is start-time only; runtime toggle no longer switches
  modes. To disable Worldthreader set `active=false` and restart. No new startup
  config. 
- **Ledger** triggers Worldthreader Fix A warning on a real server:
  `DefaultDispatcher-worker-1` non-participant -> vanilla non-exclusive;
  `DatabaseManager` calls `MinecraftServer.overworld`; can see mid-tick. **Not
  fixed here; Fix A/B untouched.** 
- **C2ME + Ledger + Arcade real crash** `crash-2026-12-06_12.56.09`: user
  runtime `worldthreader:active=false` led to `ConcurrentModificationException`
  (`c2me-fixes-general-threading-issues` `Async ticking server chunk manager` /
  `Async entity unload`). **Cause tier: INFERRED, not verified.** Making active
  start-time only does not prove C2ME compatibility. 
- Evidence dumps removed for public-clean; retained audit summary.
