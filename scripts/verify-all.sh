#!/usr/bin/env bash
# Per-branch verify: clean build (incl. tests), one boot, stop. Prints one table.
# Usage: scripts/verify-all.sh [branch ...]   (default: dev port/mc26.1 port/mc26.3 port/mc26.4)
set -uo pipefail
BRANCHES=("${@:-dev port/mc26.1 port/mc26.3 port/mc26.4}")
if [ $# -eq 0 ]; then BRANCHES=(dev port/mc26.1 port/mc26.3 port/mc26.4); fi
printf 'branch\tcommit\tbuild\ttests\tboot\tmixinsApplied/declared\tresult\n'
overall=0
for branch in "${BRANCHES[@]}"; do
  git switch "$branch" >/dev/null 2>&1 || { printf '%s\t-\tswitch-fail\t-\t-\t-\tFAIL\n' "$branch"; overall=1; continue; }
  commit=$(git rev-parse --short HEAD)
  declared=$(python3 -c "import json;m=json.load(open('src/main/resources/worldthreader_reforked.mixins.json'));print(sum(len(m.get(k,[])) for k in ('mixins','client','server')))" 2>/dev/null || echo '?')
  if timeout 300s ./gradlew clean build --no-daemon > /tmp/opencode/verify-build.log 2>&1; then build=OK; else build=FAIL; fi
  tests=$(python3 - <<'PY' 2>/dev/null || echo '?'
from pathlib import Path
import xml.etree.ElementTree as ET
t=f=e=0
for p in Path('build/test-results/test').glob('TEST-*.xml'):
    r=ET.parse(p).getroot(); t+=int(r.attrib.get('tests',0)); f+=int(r.attrib.get('failures',0)); e+=int(r.attrib.get('errors',0))
print(f"{t-f-e}/{t} pass" if t else "none")
PY
)
  boot="FAIL"; applied="?"
  if [ "$build" = OK ]; then
    printf 'eula=true\n' > run/eula.txt
    timeout -k 5s 55s ./gradlew runServer --no-daemon > /tmp/opencode/verify-boot.log 2>&1
    boot=$(python3 - <<'PY'
from pathlib import Path
import re
lines=Path('/tmp/opencode/verify-boot.log').read_text(errors='replace').splitlines()
ready=any('Done (' in l and '! For help' in l for l in lines)
errs=sum(bool(re.search(r'\bERROR\b',l)) for l in lines)
mf=sum('Mixin apply failed' in l or 'MixinApplyError' in l or 'InjectionError' in l for l in lines)
print(f"ready={ready} err={errs} mixinFail={mf}")
PY
)
    applied=$(grep -c "from worldthreader_reforked.mixins.json into" /tmp/opencode/verify-boot.log 2>/dev/null || echo 0)
    pkill -TERM -f 'fabric.dli.main' 2>/dev/null || true
    sleep 2
    pkill -KILL -f 'fabric.dli.main' 2>/dev/null || true
  fi
  case "$boot" in ready=True*) result=OK;; *) result=FAIL; overall=1;; esac
  [ "$build" = OK ] || result=FAIL
  printf '%s\t%s\t%s\t%s\t%s\t%s/%s\t%s\n' "$branch" "$commit" "$build" "$tests" "$boot" "$applied" "$declared" "$result"
done
exit $overall
