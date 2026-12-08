#!/usr/bin/env bash
# Step 4C hang probe. TEST-ONLY. Never used in production builds. No push. plan.md untouched.
# Injection properties are passed ONLY to the server JVM; JAVA_TOOL_OPTIONS is unset for
# jcmd/gradle/helpers. trap kills leftovers + frees port.
set -uo pipefail

PORT="${1:-25580}"
TIMEOUT="${TIMEOUT:-60}"
TICKS="${TICKS:-5}"
OUTROOT="docs/audit/evidence"
RESULTS="$OUTROOT/hang-probe-results.csv"
mkdir -p "$OUTROOT"
echo "case,predicted,actual,match,evidence_dir" > "$RESULTS"

unset JAVA_TOOL_OPTIONS || true
SERVER_PID=""; GRADLE_PID=""

cleanup() {
    unset JAVA_TOOL_OPTIONS || true
    [ -n "$SERVER_PID" ] && kill -KILL "$SERVER_PID" 2>/dev/null || true
    [ -n "$GRADLE_PID" ] && kill -KILL -"$GRADLE_PID" 2>/dev/null || true
    [ -n "$GRADLE_PID" ] && kill -KILL "$GRADLE_PID" 2>/dev/null || true
    pkill -KILL -f 'fabric.dli.main' 2>/dev/null || true
    fuser -k "${PORT}/tcp" 2>/dev/null || true
}
trap cleanup EXIT

find_server_pid() {
    local p
    for p in $(pgrep java 2>/dev/null); do
        if jps -l 2>/dev/null | grep -E "^$p " | grep -q 'KnotServer'; then echo "$p"; return 0; fi
    done
    pgrep -f 'KnotServer' 2>/dev/null | head -1
}

capture_threads() {
    local pid="$1" dir="$2" i
    for i in 1 2 3; do
        env -u JAVA_TOOL_OPTIONS jcmd "$pid" Thread.print -l > "$dir/jcmd-thread-print-$i.txt" 2>&1 || true
        [ "$i" -lt 3 ] && sleep 10
    done
}

stop_server() {
    local pid="$1" gpid="$2"
    [ -n "$pid" ] && kill -TERM "$pid" 2>/dev/null || true
    kill -TERM -"$gpid" 2>/dev/null || true; sleep 3
    [ -n "$pid" ] && kill -KILL "$pid" 2>/dev/null || true
    kill -KILL -"$gpid" 2>/dev/null || true
    pkill -KILL -f 'fabric.dli.main' 2>/dev/null || true
    wait "$gpid" 2>/dev/null || true
}

run_case() {
    local case="$1" phase="$2" predicted="$3" dimension="${4:-}" expect_fired="${5:-}"
    local dir="$OUTROOT/$case"; local log="build/hang-probe-$case.log"
    # disk preflight on the PROJECT directory
    local pavail; pavail=$(df -Pk "$(pwd)" | awk 'NR==2{print $4}')
    if [ "${pavail:-0}" -lt 3145728 ]; then echo "PREFLIGHT shortfall ${pavail}kb<3GB" >&2; echo "$case,PREFLIGHT_FAIL" >> "$RESULTS"; return 1; fi
    rm -rf "$dir" run/world 2>/dev/null
    mkdir -p "$dir"; echo "eula=true" > run/eula.txt; rm -rf run/world
    # clear stale crash-reports / stall reports / dumps BEFORE each run
    rm -f run/crash-reports/*.txt 2>/dev/null || true
    rm -f run/crash-reports/worldthreader-stall-*.txt 2>/dev/null || true
    rm -f "$dir"/jcmd-*.txt 2>/dev/null || true
    mkdir -p run/crash-reports
    local run_start; run_start=$(date +%s)
    : > "$log"

    local -a props=()
    if [ "$phase" != "none" ]; then
        props=(-Dworldthreader.faultInjection.enabled=true
               -Dworldthreader.faultInjection.phase="$phase"
               -Dworldthreader.faultInjection.oneShot=true)
        [ -n "$dimension" ] && props+=(-Dworldthreader.faultInjection.dimension="$dimension")
    fi

    local jto=""
    [ "${#props[@]}" -gt 0 ] && jto="$(printf '%s ' "${props[@]}")"

    env -u JAVA_TOOL_OPTIONS JAVA_TOOL_OPTIONS="$jto" \
        setsid ./gradlew runServer --no-daemon --console=plain \
            --args="--port $PORT --nogui" > "$log" 2>&1 &
    local gpid=$!; GRADLE_PID=$gpid

    local ready=0
    for _ in $(seq 1 "$TIMEOUT"); do
        grep -q "Done (" "$log" && { ready=1; break; }
        kill -0 "$gpid" 2>/dev/null || break
        sleep 1
    done

    SERVER_PID=$(find_server_pid || true); local spid="${SERVER_PID:-}"
    sleep "$TICKS"

    local result exitcode="n/a" crash="no-crash-report"

    if [ "$phase" = "none" ] || [[ "$case" == external-exclusive* ]] || [ "$expect_fired" = "0" ]; then
        # CONTROL-A + external-exclusive: injection props set, but issue clean stop after ready: injection props may be set; issue clean stop. CLEAN_EXIT iff process exits.
        # CLEAN stop: kill ONLY the server process (graceful); do NOT kill gradle ourselves -> avoids 143=KILLED_BY_PROBE
        [ -n "$spid" ] && kill -TERM "$spid" 2>/dev/null || true
        local w=0
        while kill -0 "$gpid" 2>/dev/null; do sleep 1; w=$((w+1)); [ "$w" -ge "$TIMEOUT" ] && break; done
        if kill -0 "$gpid" 2>/dev/null; then [ -n "$spid" ] && kill -TERM "$spid" 2>/dev/null || true; sleep 3; fi
        if kill -0 "$gpid" 2>/dev/null; then result="HANG"; else wait "$gpid"; exitcode=$?; result="CLEAN_EXIT"; fi
        # contract: 143/137 caused by our own kill = KILLED_BY_PROBE, never CLEAN_EXIT
        [ "${exitcode:-0}" = "143" ] || [ "${exitcode:-0}" = "137" ] && result="KILLED_BY_PROBE"
        # ready=0 => INVALID, never CLEAN_EXIT
        [ "$ready" -eq 1 ] || result="INVALID"
        # injection cases must show a fired line unless expect_fired=0
        if [ "$expect_fired" = "1" ] && ! grep -q "FAULT-INJECT fired" "$log"; then result="INVALID"; fi
    else
        if ! kill -0 "$gpid" 2>/dev/null; then
            wait "$gpid"; exitcode=$?; result="CLEAN_EXIT"
        else
            local w=0
            while kill -0 "$gpid" 2>/dev/null; do sleep 1; w=$((w+1)); [ "$w" -ge "$TIMEOUT" ] && { result="HANG"; break; }; done
            if [ "${result:-}" != "HANG" ]; then wait "$gpid"; exitcode=$?; result="CLEAN_EXIT"; fi
            [ "${result:-}" = "HANG" ] && { [ "$ready" -eq 1 ] && result="HANG" || result="PARTIAL"; [ -n "$spid" ] && capture_threads "$spid" "$dir"; }
        fi
    fi

    grep -qE "Crash report|crash report has been saved|fault injection" "$log" && crash="crash-report-present" || true
    ls run/crash-reports/worldthreader-stall-*.txt >/dev/null 2>&1 && crash="${crash}+watchdog" || true

    cp "$log" "$dir/server.log" 2>/dev/null || true
    # copy only files newer than run start
    find run/crash-reports -name 'worldthreader-stall-*.txt' -newermt "@$run_start" -exec cp {} "$dir/" \; 2>/dev/null || true
    find run/crash-reports -name 'crash-*.txt' -newermt "@$run_start" -exec cp {} "$dir/" \; 2>/dev/null || true
    find run -name '*thread-print*' -newermt "@$run_start" -exec cp {} "$dir/" \; 2>/dev/null || true
    printf 'case=%s\nphase=%s\npredicted=%s\nactual=%s\nready=%s\nexitcode=%s\ncrash=%s\n' \
        "$case" "$phase" "$predicted" "$result" "$ready" "$exitcode" "$crash" > "$dir/RESULT.txt"

    stop_server "$spid" "$gpid"
    local match="no"; [ "$predicted" = "$result" ] && match="yes"
    echo "$case,$predicted,$result,$match,$dir" >> "$RESULTS"
    echo "  $case -> $result (predicted $predicted) evidence=$dir"
}

echo "controls + matrix; timeout=${TIMEOUT}s port=$PORT"
run_case CONTROL-A none CLEAN_EXIT
run_case CONTROL-B inject-hang HANG "" 1
# CONTROL-C: external-exclusive ENABLED but fake target phase -> nothing fires -> CLEAN_EXIT; regression for maybeHang bug
run_case CONTROL-C __fake__ CLEAN_EXIT "" 0
run_case external-exclusive external-exclusive CLEAN_EXIT "" 1
run_case external-exclusivegetFunctions external-exclusivegetFunctions CLEAN_EXIT "" 1
run_case external-exclusiveoverworld external-exclusiveoverworld CLEAN_EXIT "" 1
for phase in before-first-barrier before-within-tick between-within-tick-barriers in-swap-start in-swap-end in-exclusive-access in-release-level in-reacquire-level; do
    run_case "$phase" "$phase" UNKNOWN
done
run_case in-swap-start-nether in-swap-start UNKNOWN "minecraft:the_nether"
run_case in-swap-start-overworld in-swap-start UNKNOWN "minecraft:overworld"
run_case in-release-level-while-exclusive in-release-level UNKNOWN
echo "results: $RESULTS"
