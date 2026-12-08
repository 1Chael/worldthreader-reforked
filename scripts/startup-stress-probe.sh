#!/usr/bin/env bash
# Startup stress. Measurement-only. No push. No killing non-ours. No new locks.
set -uo pipefail
PORT="${PORT:-25597}"
RUNS="${RUNS:-20}"
TIMEOUT="${TIMEOUT:-90}"
OUT="${OUT:-docs/audit/evidence/startup-npe}"
RESULTS="$OUT/startup-stress-results.csv"
mkdir -p "$OUT" run
echo eula=true > run/eula.txt
echo "case,run,result,ready,fired,npe,uncaught,clean" > "$RESULTS"

# deterministic slow-construct on OUR server JVM only
JTO="-Dworldthreader.faultInjection.enabled=true -Dworldthreader.faultInjection.phase=slow-construct -Dworldthreader.faultInjection.oneShot=true -Dworldthreader.faultInjection.slowConstructMs=50"

for r in $(seq 1 "$RUNS"); do
  rm -rf run/world
  LOG="build/startup-stress-$r.log"; : > "$LOG"
  FIFO="$OUT/startup-$r.fifo"; rm -f "$FIFO"; mkfifo "$FIFO"
  env -u JAVA_TOOL_OPTIONS JAVA_TOOL_OPTIONS="$JTO" setsid timeout "$TIMEOUT" ./gradlew runServer --no-daemon --console=plain \
      --args="--port $PORT --nogui" < "$FIFO" > "$LOG" 2>&1 &
  gpid=$!
  exec 3>"$FIFO"
  ready=0
  for _ in $(seq 1 "$TIMEOUT"); do grep -q "Done (" "$LOG" && { ready=1; break; }; kill -0 "$gpid" 2>/dev/null || break; sleep 1; done
  sleep 2
  printf 'stop\n' >&3 || true; exec 3>&- || true
  for _ in $(seq 1 30); do kill -0 "$gpid" 2>/dev/null || break; sleep 1; done
  kill -KILL -"$gpid" 2>/dev/null || true; wait "$gpid" 2>/dev/null || true
  fired=no; npe=no; unc=no; clean=no; result=CLEAN
  grep -q 'FAULT-INJECT fired phase=slow-construct' "$LOG" && fired=yes
  grep -q 'this.exclusiveAccess" is null\|exclusiveAccess.*null' "$LOG" && npe=yes
  grep -q 'Uncaught exception in thread "worldthreader_minecraft' "$LOG" && unc=yes
  [ "$ready" = "1" ] || result=INVALID_READY
  [ "$fired" = "yes" ] || result=INVALID_NO_FIRE
  [ "$npe" = "no" ] || result=NPE
  [ "$unc" = "no" ] || result=UNCAUGHT
  [ "$result" = "CLEAN" ] && clean=yes
  echo "after,$r,$result,$ready,$fired,$npe,$unc,$clean" >> "$RESULTS"
  cp "$LOG" "$OUT/server-$r.log" 2>/dev/null || true
  rm -f "$FIFO"
done
echo "results: $RESULTS"
