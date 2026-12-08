# Release steps — Worldthreader Reforked 4.0.0-beta.1+mc26.2

Prepare-only checkpoint. **Nothing below has been run.** Requires explicit approval at G1/G2/G3. No tokens in this file.

## 0. Verify local artifact

```bash
cd /path/to/worldthreader   # your fork checkout; NOT upstream
git status --short
JAR=release-artifacts/worldthreader-reforked-4.0.0-beta.1+mc26.2.jar
SOURCES=build/libs/worldthreader-reforked-4.0.0-beta.1+mc26.2-sources.jar
test -f "$JAR"
sha256sum "$JAR"
# expected SHA-256: 2a9b2b5563ff43643028df509bb1cdfa21cb193c3d82f92649e216106e268923
sha256sum -c release-artifacts/worldthreader-reforked-4.0.0-beta.1+mc26.2.jar.sha256
unzip -l "$JAR" | head
```

Local checkpoint (already created locally; shown, not run here):

```bash
git tag checkpoint/pre-release-beta1 HEAD       # checkpoint stays local
git branch backup/release-reforked-beta1 HEAD
```

## 1. Scan result + branch

Full-history scan `git log -p --all`, including any historical evidence dumps, found hits; push **orphan** branch, not original:

```bash
BRANCH=release/reforked-beta1-clean
# Or, only if a re-scan of `git log -p --all` is CLEAN:
# BRANCH=release/reforked-beta1
git switch "$BRANCH"
git log -p "$BRANCH"   # inspect without printing any secrets; scanner output locations only
git diff --check
```

Never rewrite or delete `release/reforked-beta1`, `port/26.2`, `feat/commands-stats`, `checkpoint/pre-release-beta1`,
`backup/release-reforked-beta1`, `backup/pre-commands`, `origin/*`, `fork/*`, `plan.md`, or `agent-generated reports removed in public-clean`.

## 2. G2 — GitHub rename + push + GitHub pre-release (approval required; DO NOT RUN from this prep)

Run in **your** `1Chael/worldthreader` fork checkout, **not** cloned `2No2Name/worldthreader` upstream:

```bash
gh repo rename worldthreader-reforked
git remote set-url origin <new-url>
# In THIS checkout, where `origin`=upstream `2No2Name/worldthreader` and `fork`=`1Chael/worldthreader-reforked`,
# update `fork`, not `origin`, unless `origin` itself points at your renamed fork.
git remote set-url fork https://github.com/1Chael/worldthreader-reforked.git   # this checkout only; illustrative

# Push orphan/clean branch; no force-push. Replace `origin` with `fork` for this checkout if appropriate.
git push -u origin "$BRANCH"
git tag v4.0.0-beta.1
git push origin v4.0.0-beta.1                 # `checkpoint/pre-release-beta1` remains local
gh release create v4.0.0-beta.1 \
  --prerelease \
  --title "Worldthreader Reforked 4.0.0-beta.1" \
  --notes-file docs/MODRINTH_LISTING.md \
  "$JAR"
# Add optional `"$SOURCES"` to the `gh release create` argument list only after verifying it.
```

Requirement commands verbatim for your setup:

```bash
gh repo rename worldthreader-reforked
git remote set-url origin <new-url>
git push ...
git tag v4.0.0-beta.1
git push origin v4.0.0-beta.1
gh release create v4.0.0-beta.1 --prerelease ... <jar>    # fill your CLI details; no token printing
```

GitHub rename consequences to check before pushing:

- GitHub normally redirects old URLs; old links can still work unless someone claims the old name; update local remotes.
- Existing clones can usually fetch through redirects but should `git remote set-url origin <new-url>`.
- An open draft PR from `1Chael/worldthreader` will point at your renamed head repo; verify PR head repo, head branch, base `2No2Name/worldthreader`, base branch, and diff; printed `1Chael/worldthreader...` links rely on redirects until updated.
- A separate upstream draft PR uses `origin` for upstream + `fork` for your fork in this checkout; verify remote names before pushing.

## 3. G3 — Modrinth checklist (you upload; no upload performed)

Project `<MODRINTH_PROJECT_URL>`.

- **Project fields:** title `Worldthreader Reforked`; slug `worldthreader-reforked`; project type `mod`;
  summary `Experimental fork of Worldthreader with per-dimension stats and reliability fixes.`;
  body `docs/MODRINTH_LISTING.md`; license `MIT`, original `Copyright (c) 2020`, modifications `Copyright (c) 2026 1Chael`,
  `Worldthreader Reforked is a modified fork of Worldthreader by 2No2Name.`; unofficial fork; original author `2No2Name`;
  original source `https://github.com/2No2Name/worldthreader`; new source/issues/wiki `https://github.com/1Chael/worldthreader-reforked`;
  contact `1Chael`; no impersonation; conflict original `worldthreader`.
- **Version entry:** name `Worldthreader Reforked 4.0.0-beta.1`; number `4.0.0-beta.1`; **BETA** channel;
  release type pre-release; game versions `26.2`; loader `Fabric`; version `4.0.0-beta.1+mc26.2`;
  changelog `CHANGELOG.md` `4.0.0-beta.1+mc26.2`; dependencies **Fabric API required**; Fabric Loader `0.19.1+`;
  Java 25; Fabric API `0.152.2+26.2` or newer 26.2; conflict original `worldthreader`.
- **Primary file:** `worldthreader-reforked-4.0.0-beta.1+mc26.2.jar`; local `release-artifacts/...`; **SHA-256 `2a9b2b5563ff43643028df509bb1cdfa21cb193c3d82f92649e216106e268923`**;
  verify SHA before upload; sources jar optional; no test-only classes or private data.
- **Environment:** server **required**; client **unsupported/optional**; verify Modrinth environment matches
  `fabric.mod.json environment="*"` + project recommendation; server-side installation enough.
- **Categories/tags:** Optimization, Utility, Reliability, Diagnostics; Fabric; server-side; BETA; match Modrinth offered slugs.
- **Screenshots/banner:** neutral placeholder only; do not use inherited original artwork. Original icon checked against
  `origin/develop`; replacement icon verified in jar. No banner shipped.
- **Submit:** paste listing, set fields, attach primary jar, submit BETA; **do not upload from this repo prep**.

## 4. One-line comment for upstream draft PR

```text
Cross-link: unofficial experimental fork prepared at <MODRINTH_PROJECT_URL> + release/reforked-beta1-clean; separate MIT refork, no merge requested, testing/compatibility feedback welcome.
```
