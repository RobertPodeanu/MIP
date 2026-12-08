#!/usr/bin/env bash
# Linux/macOS version of run_benchmarks.ps1. Settings via environment variables, e.g.:
#   RUNS=2 DURATION=20 ./run_benchmarks.sh
#   CONFIGS="g1 g1-c1 g1-aot" DURATION=40 ./run_benchmarks.sh
#   ENTITIES="2000 4000 6000 8000" ./run_benchmarks.sh
set -euo pipefail
cd "$(dirname "$0")"

JAVA="${JAVA:-${JAVA_HOME:+$JAVA_HOME/bin/}java}"
JAVAC="${JAVA%java}javac"
CONFIGS="${CONFIGS:-parallel g1 g1-tuned zgc shenandoah shenandoah-gen}"
MODES="${MODES:-naive pooled}"
ENTITIES="${ENTITIES:-4000}"
RUNS="${RUNS:-10}"
DURATION="${DURATION:-120}"
FPS="${FPS:-60}"
HEAP="${HEAP:-2g}"
JFR="${JFR:-0}"
RESULTS="${RESULTS:-results}"

gc_flags() {
  case "$1" in
    parallel)       echo "-XX:+UseParallelGC" ;;
    g1|g1-aot)      echo "-XX:+UseG1GC" ;;
    g1-tuned)       echo "-XX:+UseG1GC -XX:MaxGCPauseMillis=5" ;;
    zgc)            echo "-XX:+UseZGC" ;;
    shenandoah)     echo "-XX:+UseShenandoahGC" ;;
    shenandoah-gen) echo "-XX:+UseShenandoahGC -XX:ShenandoahGCMode=generational" ;;
    g1-c1)          echo "-XX:+UseG1GC -XX:TieredStopAtLevel=1" ;;
    *) echo "Unknown config: $1" >&2; exit 2 ;;
  esac
}

echo "Compiling with $JAVAC"
"$JAVAC" -d out/classes $(find src -name '*.java')

COMMON="-Xms$HEAP -Xmx$HEAP -XX:+AlwaysPreTouch"
for r in $(seq 1 "$RUNS"); do
  for mode in $MODES; do
    for n in $ENTITIES; do
      for cfg in $CONFIGS; do
        dir="$RESULTS/${mode}_e$n/$cfg"
        [ -f "$dir/run$r.csv" ] && { echo "skip (done) run $r $mode $n $cfg"; continue; }
        mkdir -p "$dir"
        jvm="$COMMON $(gc_flags "$cfg") -Xlog:gc*:file=$dir/gc_run$r.log:uptime,level,tags"
        if [ "$cfg" = "g1-aot" ]; then
          cache="$RESULTS/aot/${mode}_e$n.aot"
          if [ ! -f "$cache" ]; then
            echo "Training run for AOT cache $cache"
            mkdir -p "$RESULTS/aot"
            "$JAVA" $COMMON -XX:+UseG1GC -XX:AOTCacheOutput="$cache" -cp out/classes gamebench.Main \
              --mode "$mode" --entities "$n" --duration 30 --out "$RESULTS/aot/training_${mode}_e$n.csv" > /dev/null
          fi
          jvm="$jvm -XX:AOTCache=$cache"
        fi
        [ "$JFR" = "1" ] && jvm="$jvm -XX:StartFlightRecording=filename=$dir/run$r.jfr,settings=profile"
        echo "run $r  $mode  entities=$n  $cfg"
        "$JAVA" $jvm -cp out/classes gamebench.Main --mode "$mode" --entities "$n" \
          --duration "$DURATION" --fps "$FPS" --out "$dir/run$r.csv" > "$dir/stdout_run$r.txt"
      done
    done
  done
done
echo "Done. Next: python3 analyze.py --results $RESULTS"
