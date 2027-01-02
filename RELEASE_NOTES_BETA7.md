# Worldthreader Reforked 4.0.0-beta.7

**BETA / EXPERIMENTAL. Back up worlds before use.** Install only the JAR matching the exact Minecraft version.

## Minecraft variants and source commits

| Minecraft | Beta 7 package source commit |
|---|---|
| 26.1 | `584d0712c2ec0fa5f25f830038217203846827b6` |
| 26.1.1 | `456e80908dd359d4cbfbaab2d2a7427fc58ce999` |
| 26.1.2 | `830910e4d05f3881a177f75b86119679d78ba1fb` |
| 26.2 | `265f3b0bf63e6de049ba7b6a177327733f50b682` |
| 26.3 | `a512f683f5762834436865c01da59bce05534d90` |
| 26.4 | `2e3e96aa5c9db3441ed527ccbb1808cee2b21c73` |
| 26.4.1 | `decca9c3fccd2204732f6cf9e930db456517886c` |

## Verification

Each of the seven variants completed a clean Gradle build and reported 155 JUnit tests passed, with no failures, errors, or skipped tests. The packaged JARs were checked for SHA256, embedded Minecraft and mod versions, and source commit provenance. SHA256 values are provided in `SHA256SUMS`.

These results cover compilation, packaging, and JUnit tests. None of the newly built Beta 7 JARs was boot-smoked. SpotBugs subprocesses for main, test, and jcstress reported exit 1; Gradle completed because `ignoreFailures` is enabled. SpotBugs findings remain open and are not a pass.

## Known limits

Autosave-only durability, recovery from a hard-parked worker, real-client transfer behavior, and broader runtime stress coverage remain incomplete or unverified. Do not assume these behaviors are validated by this release. Back up worlds before use and report issues through the project issue tracker.
