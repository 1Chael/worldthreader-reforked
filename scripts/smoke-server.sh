#!/usr/bin/env bash
# Headless dedicated-server smoke test.
#
# Starts the dev server, waits for it to finish loading all dimensions ("Done ("),
# lets it tick for a few seconds, then terminates it and scans the log for mixin
# or server-thread failures.
set -uo pipefail

PORT="${1:-25566}"

# Pick a free port if the requested one is busy (e.g. a leftover server from a prior run).
port_free() { python3 - "$1" <<'PY'
import socket,sys
s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
try:
    s.bind(("127.0.0.1", int(sys.argv[1]))); s.close(); print("ok")
except OSError:
    sys.exit(1)
PY
}

if ! port_free "$PORT"; then
    for _candidate in $(seq 25566 25660); do
        if port_free "$_candidate"; then PORT="$_candidate"; break; fi
    done
fi

# Kill leftovers from earlier probe runs (no -f; match process name only).
pkill KnotServer 2>/dev/null || true
fuser -k "${PORT}/tcp" 2>/dev/null || true
LOG="${2:-build/smoke-server.log}"

mkdir -p run
echo "eula=true" > run/eula.txt
rm -rf run/world
: > "$LOG"

setsid ./gradlew runServer --no-daemon --console=plain \
    --args="--port ${PORT} --nogui" > "$LOG" 2>&1 &
GRADLE_PID=$!

READY=0
for _ in $(seq 1 240); do
    if grep -q "Done (" "$LOG"; then
        READY=1
        break
    fi
    if ! kill -0 "$GRADLE_PID" 2>/dev/null; then
        break
    fi
    sleep 1
done

if [ "$READY" -ne 1 ]; then
    echo "FAIL: server did not reach 'Done ('"
    tail -n 120 "$LOG"
    kill -TERM -"$GRADLE_PID" 2>/dev/null || true
    exit 1
fi

# Let it tick for a few seconds so tick-parallel paths and the barrier run.
sleep 5

kill -TERM -"$GRADLE_PID" 2>/dev/null || true
for _ in $(seq 1 60); do
    kill -0 "$GRADLE_PID" 2>/dev/null || break
    sleep 1
done
kill -KILL -"$GRADLE_PID" 2>/dev/null || true
wait "$GRADLE_PID" 2>/dev/null || true

ERROR_PATTERN='Failed to apply mixin|Mixin apply failed|Exception in thread "Server thread"|Could not execute entrypoint|Unable to launch|A fatal error has been detected'
if grep -qE "$ERROR_PATTERN" "$LOG"; then
    echo "FAIL: server log contains errors"
    grep -nE "$ERROR_PATTERN" "$LOG"
    exit 1
fi

if ! grep -q "Starting minecraft server version 26.2" "$LOG"; then
    echo "FAIL: did not start Minecraft 26.2"
    grep -n "Starting minecraft server version" "$LOG" || true
    exit 1
fi

echo "OK: Minecraft 26.2 started, loaded dimensions, ticked, and stopped"
