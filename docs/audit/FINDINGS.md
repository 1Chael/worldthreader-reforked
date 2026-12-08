# FINDINGS

## Startup NPE regression from `a320c61`

- **CONFIRMED source + real `evidence.log`.** `WorldThreadingManager` called
  `worldThreadSet.startAll()` before `exclusiveAccess` assigned; world thread
  `tickBarrier` → `tryGiveAwayExclusiveWorldAccess` NPE `this.exclusiveAccess
  is null`. 3/3 world threads + watchdog crash. 
- `a320c61` delegated exclusive protocol to `ExclusiveAccess`. 
- **Why missed:** `a320c61` verified with short 5s smoke + probes; construction
  races need startup stress. `ExclusiveAccessPolicyTest` policy, not construction
  order. 
- **Fix:** assign `exclusiveAccess` + all fields before `startAll`; `startAll`
  last; `startWatchdog` before; `ExclusiveAccess` no callback in constructor;
  `this` escapes only before threads start. 
- **Watchdog:** world `setUncaughtExceptionHandler` logs + `handleCrash`. 
- **Red test:** `WorldThreadingStartupRaceTest` 10000 reps fails HEAD. 
- **Probe:** `scripts/startup-stress-probe.sh`, `slow-construct` 50ms,
  3+ dims. **Before 3/3 fail; after 20/20 CLEAN.** 
- No Fix A/B; no new locks; no `active` change. 

## `/spawn` `/warp` `/home`
Separate **UNVERIFIED** issue. Do not start until startup NPE committed.

## Production NPE: `EntityReferenceCache.snapshot()` empty cache (R-03 regression, `6efdf20`)

- **CONFIRMED crash:** `Projectile.getOwner` -> `EntityReference.getEntity(Level, Class)` -> injected
  `checkCrossDimensionAccess`; `snapshot()` returns `null`, then `Either.right()` NPE; reached from
  `PersistentEntitySectionManager.processPendingLoads`. Exact other-mod trigger remains UNVERIFIED.
- **CONFIRMED root:** Mixin `@Inject(method="<init>")` did not inject into every overloaded `EntityReference`
  constructor in MC 26.2. `of(StoredEntityType)` could seed; `of(UUID)`, `read`, `readWithOldOwnerConversion`,
  `codec`, `streamCodec`, etc. left `published` empty. `seed`/`refresh` accepted `null`.
- **Fix:** `<init>*`; constructor-return construction + `seed`; `published` starts empty only transiently; reject null
  in `seed`/`refresh`; `snapshot()` reads current, then vanilla `entity`, then non-null `Either.left(new UUID(0L, 0L))`;
  `checkCrossDimensionAccess` catches `RuntimeException`, logs ONE rate-limited warning, returns to vanilla.
- **Tests:** mixin-applied real `EntityReference`, EVERY constructor/factory/codec/read path, cache nulls,
  `checkCrossDimensionAccess`, projectile-style fresh reference, concurrent create/resolve, concurrent safe publication.
- **Why missed:** `EntityReferenceCacheTest` tested cache without mixin wiring; construction + `checkCrossDimensionAccess`
  were not tested across creation paths; production crash had no minimal `of(UUID)` repro.
