# Roadmap — Worldthreader Reforked

Unofficial fork of Worldthreader by 2No2Name. Not endorsed by the original author.
Conflicts with the original `worldthreader` mod: install only one.

## Supported versions

| Minecraft | Status | Notes |
|---|---|---|
| 26.2 | **Current** | Main development line. Boots, tests green, gameplay-tested by users. |
| 26.3 | Ported, gameplay untested | Branch `port/mc26.3`. Compiles, tests green, boots, mixins applied. Portal/pregen gameplay on 26.3 not yet verified. |
| 26.1.x | Next | Port in progress from the dev2 commit, using upstream 26.1.2 as reference. |
| 26.4.x | Next | Port in progress from `port/mc26.3`. |
| 1.21.x | **NOT NOW** | No active port. See below for older users. |

## Older users (1.21.x)

- **1.21.4 – 1.21.11:** use the original Worldthreader by 2No2Name
  (upstream tags `mc1.21.4-2.0.0` … `mc1.21.11-2.7.4`).
- **1.21.0 – 1.21.3:** no known Worldthreader release.

A future 1.21.x port would start from upstream 1.21.11 and port the fork's
fixes onto it; it is not scheduled.

## Development notes

- One jar per Minecraft version; version strings carry the MC version
  (e.g. `4.0.0-beta.4-dev2+mc26.2`).
- "Supported" for a version means: tests green, server boots, all declared
  mixins accounted for, and portal + pregen gameplay checks pass.
