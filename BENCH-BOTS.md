# Step 2 benchmark — run it with your bots

Goal: whole-tick cost at 3, 6, 12, 15 dimensions, mod **installed** vs **off**,
same bot load in every dimension. You handle the bots; this mod jar measures.

## Jar

`jars-26x/worldthreader-reforked-4.0.0-beta.4-dev2-timing+mc26.2.jar`
SHA-256 `1a8c4d76fc1497d3c997c21675ea8be338ec004ed4f0390738af8aa9e11b8c72`
(commit `236dc1e`, branch `feat/tick-timing` — includes the Step 1 breakdown).

Install it in the server's `mods/` folder as usual. Only one of
`worldthreader` / `worldthreader_reforked` may be present.

## Dimensions

Total dimensions = 3 vanilla + N extra. Extra dimensions must exist at
server start (restart per count). Datapack method used here:

- World folder `datapacks/wtbench/` with `pack.mcmeta`
  (`"pack_format": 81` worked on 26.2) and
  `data/wtbench/dimension/bench<i>.json`:
  `{"type":"minecraft:overworld","generator":{"type":"minecraft:flat","settings":{"layers":[{"block":"minecraft:bedrock"},{"block":"minecraft:stone","height":1}],"biome":"minecraft:plains"}}}`
- Flat worlds generate fast and are identical; delete
  `dimensions/wtbench/*` when changing the count.

Runtime add/remove also works via mods that fire Fabric level LOAD/UNLOAD
events (manager rebuilds outside the multithreaded phase), but restart is
the reliable path for benchmarks.

## Bots

One bot per dimension, kept online and active in every dimension
(same activity in each: stand/walk in a forceloaded chunk).
Keep the *same* bots/activity across all runs below.

## Runs (per dimension count: 3, 6, 12, 15)

For each count, with bots connected in every dimension:

1. **Installed:** leave config default (`activeAtStart: true`).
   Run `/tick sprint 7200` three times. After each sprint finishes run
   `/worldthreader stats` and save the output.
2. **Off:** set `"activeAtStart": false` in
   `config/worldthreader_reforked.json`, restart with the same bots,
   repeat the three sprints. (Stats command is unavailable when off —
   the sprint line is the measure.)
3. At **15 installed**, also record JFR for one sprint run:
   start the server with
   `-XX:StartFlightRecording=filename=bench15.jfr,settings=profile`
   as a JVM option.

## What to send back

Per count and mode:

- The three `Sprint completed with … ticks per second, or … ms per tick`
  log lines (median = middle value).
- Installed runs: the `tickBreakdown totalMs=… cpuMs=… barrierMs=…
  exclusiveMs=… otherMs=… barrier0Ms=…` line and the
  `acquisitionsPerTick …` line from `/worldthreader stats`.
- `latest.log` (or the relevant excerpts) and `bench15.jfr`.

Everything else (bot names/tooling, how you keep them busy) is up to you —
just keep it identical across runs.
