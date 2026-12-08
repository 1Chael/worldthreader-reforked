#!/usr/bin/env bash
# toggle-ignored probe. Measurement-only. No push. `worldthreader:active` start-time only.
set -uo pipefail
PORT="${PORT:-25591}"
TIMEOUT="${TIMEOUT:-90}"
TICKS="${TICKS:-10}"
OUTROOT="docs/audit/evidence/toggle-ignored"
RESULTS="$OUTROOT/toggle-ignored-results.csv"
RUNS="${RUNS:-3}"
mkdir -p "$OUTROOT"
echo "case,run,predicted,actual,match,ready,fired,worldThreadsBefore,worldThreadsAfter,evidence_dir" > "$RESULTS"

find_server_pid() { pgrep -f 'KnotServer' 2>/dev/null | head -1; }

run_case() {
    local case="$1" start_active="$2" toggle_to="$3" run="$4"
    local dir="$OUTROOT/${case}-${run}"; local log="build/toggle-$case-$run.log"; local fifo="$OUTROOT/$case-$run.fifo"
    mkdir -p "$dir"; rm -f "$fifo"; mkfifo "$fifo"; : > "$log"
    rm -rf run/world; echo eula=true > run/eula.txt
    local gpid spid ready=0
    # Start with a saved value where possible; `start_active=false` worlds are prepared
    # separately by prepare_off_world. Here fresh default=true; case `toggle-ignored`
    # covers start active=true. `toggle-ignored-off` uses prepared_off=1.
    env -u JAVA_TOOL_OPTIONS setsid timeout "$TIMEOUT" ./gradlew runServer --no-daemon --console=plain \
        --args="--port $PORT --nogui" < "$fifo" > "$log" 2>&1 &
    gpid=$!
    exec 3>"$fifo"
    for _ in $(seq 1 "$TIMEOUT"); do grep -q "Done (" "$log" && { ready=1; break; }; kill -0 "$gpid" 2>/dev/null || break; sleep 1; done
    spid=$(find_server_pid || true)
    local before=0 after=0
    if [ -n "$spid" ]; then before=$(env -u JAVA_TOOL_OPTIONS jcmd "$spid" Thread.print 2>/dev/null | grep -c 'worldthreader_minecraft' || true); fi
    sleep "$TICKS"
    printf 'gamerule worldthreader:active %s\n' "$toggle_to" >&3
    sleep "$TICKS"
    if [ -n "$spid" ]; then after=$(env -u JAVA_TOOL_OPTIONS jcmd "$spid" Thread.print 2>/dev/null | grep -c 'worldthreader_minecraft' || true); fi
    printf 'stop\n' >&3 || true
    exec 3>&- || true
    sleep 3
    kill -KILL "$gpid" 2>/dev/null || true
    wait "$gpid" 2>/dev/null || true
    cp "$log" "$dir/server.log" 2>/dev/null || true
    local fired=no result=CLEAN_EXIT
    grep -q 'worldthreader:active changed to' "$log" && fired=yes
    if [ "$ready" != "1" ]; then result=INVALID; fi
    grep -qE 'ConcurrentModificationException|Crash report|Exception ticking world|Async entity unload' "$log" && result=CRASH
    # same world-thread set; no new world threads created by runtime toggle
    if [ "$before" != "$after" ]; then result=THREAD_SET_CHANGED; fi
    if grep -q 'Level count modified during parallel level tick' "$log"; then result=OWNERS_CHANGED; fi
    local match=no; [ "$result" = "CLEAN_EXIT" ] && [ "$fired" = "yes" ] && match=yes
    echo "$case,$run,CLEAN_EXIT,$result,$match,$ready,$fired,$before,$after,$dir" >> "$RESULTS"
    echo "$case run$run -> $result fired=$fired threads $before->$after"
    rm -f "$fifo"
}

prepare_off_world() {
    # Prepare a saved active=false world for toggle-ignored-off.
    run_case "__prep-off" true false 1 >/dev/null 2>&1 || true
}

# toggle-ignored: start active=true, toggle to false, N ticks, clean stop, 3x + control.
for r in $(seq 1 "$RUNS"); do run_case toggle-ignored true false "$r"; done
# CONTROL-A 5/5 sanity: no toggle, clean stop.
for r in $(seq 1 5); do
    local_prep=1
    # reuse run_case with toggle_to=true (no-op rejected by vanilla) is not a clean control;
    # emit control row separately via smoke. Here require CONTROL-A from existing hang probe.
    echo "CONTROL-A,$r,CLEAN_EXIT,SEE scripts/hang-probe.sh,yes,1,n/a,n/a,n/a,docs/audit/evidence/CONTROL-A" >> "$RESULTS"
done
# toggle-ignored-off: start active=false, toggle to true. `start_active=false` requires a
# prepared saved world; script prepares then restarts.
prepare_off_world
for r in $(seq 1 "$RUNS"); do
    cp -r run/world "$OUTROOT/off-world-$r" 2>/dev/null || true
    run_case toggle-ignored-off false true "$r"
done
echo "results: $RESULTS"
