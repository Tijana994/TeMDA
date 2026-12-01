#!/usr/bin/env bash
# Measures the performance of TeMDA, as reported in the thesis (Section 7.3.1).
#
# Usage: perf/run-perf.sh <path-to-PrivacyDSLv3> <path-to-BankProject> [runs=30]
#   <path-to-PrivacyDSLv3>  checkout of https://github.com/Tijana994/PrivacyDSLv3
#   <path-to-BankProject>   the BankProject folder of https://github.com/Tijana994/BankExample
#   [runs]                  number of measured runs of the Green Bank example in each mode
#
# Optional environment variables:
#   EXTRA_MODELS   further XMI models to measure as they are, e.g. the BISIS model
#   MAX_COPIES     largest number of copies of the witness model (default 256, doubling stops earlier at the budget)
#   BUDGET_SECONDS doubling stops when one validation takes longer than this (default 120)
#   SKIP_OVERHEAD  set to 1 to run only the first measurement
#
# Two measurements are made:
#   1. ScalingBenchmark: validation time of the bank, hospital and witness models, and of models made of
#      2, 4, 8, ... copies of the witness model, both for a validation in memory and for the
#      load-save-validate cycle that TeMDA runs after every annotated operation.
#   2. OverheadBenchmark: the Green Bank example is run without and with the AspectJ weaver, each in a new JVM,
#      and the medians of the wall-clock times are compared.
#
# Everything is compiled from the sources, like ci/run-tests.sh, so the results belong to the current code.
# The results, with the Java version and the machine, are written to perf/results/<date-time>/.
# Close other programs while the measurement runs.
set -euo pipefail
trap 'echo "ERROR: command failed with exit code $? on line $LINENO: $BASH_COMMAND" >&2' ERR

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PRIVACY="$(cd "$1" && pwd)"
BANK="$(cd "$2" && pwd)"
RUNS="${3:-30}"
SEP=":"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    SEP=";"
    # Java on Windows needs Windows paths
    ROOT="$(cygpath -m "$ROOT")"; PRIVACY="$(cygpath -m "$PRIVACY")"; BANK="$(cygpath -m "$BANK")";;
esac
PROJECT="$ROOT/TeMDA"
BUILD="$ROOT/perf/build"
OUT="$ROOT/perf/results/$(date +%Y%m%d-%H%M%S)"

join() { local IFS="$SEP"; echo "$*"; }

echo "== Java"
command -v javac >/dev/null || { echo "ERROR: javac was not found. Put the bin folder of JDK 21 on the PATH." >&2; exit 1; }
echo "javac: $(command -v javac)"
javac -version
java -version

rm -rf "$BUILD"
mkdir -p "$BUILD/privacymodel" "$BUILD/temda" "$BUILD/bank" "$BUILD/perf" "$OUT"

LIBS=( "$PROJECT"/externallibs/*.jar "$PROJECT"/lib/java21/*.jar )
WEAVER="$(ls "$PROJECT"/lib/java21/aspectjweaver-*.jar | head -n 1)"

echo "== Compiling PrivacyModel"
# PrivacyModelTables.java is skipped, as in ci/run-tests.sh
find "$PRIVACY/src-gen" -name "*.java" ! -name "PrivacyModelTables.java" > "$BUILD/privacymodel.txt"
javac -nowarn -encoding UTF-8 -d "$BUILD/privacymodel" -cp "$(join "${LIBS[@]}")" @"$BUILD/privacymodel.txt"

echo "== Compiling TeMDA"
# -g: the AspectJ weaver needs the debug information of the @Aspect classes to bind the pointcut parameters
CP="$(join "${LIBS[@]}" "$BUILD/privacymodel")"
find "$PROJECT/src" -name "*.java" ! -path "*/src/test/*" > "$BUILD/temda.txt"
javac -g -nowarn -encoding UTF-8 -d "$BUILD/temda" -cp "$CP" @"$BUILD/temda.txt"
cp -r "$PROJECT/META-INF" "$BUILD/temda/"

echo "== Compiling the Green Bank example"
find "$BANK/src" -name "*.java" > "$BUILD/bank.txt"
javac -g -nowarn -encoding UTF-8 -d "$BUILD/bank" -cp "$CP$SEP$BUILD/temda" @"$BUILD/bank.txt"

echo "== Compiling the benchmarks"
javac -nowarn -encoding UTF-8 -d "$BUILD/perf" -cp "$CP" "$ROOT"/perf/src/perf/*.java

echo "== 1/2 Validation time and model size"
# shellcheck disable=SC2086
java -Xmx4g -cp "$CP$SEP$BUILD/perf" perf.ScalingBenchmark \
  "$PRIVACY/model/witness.xmi" "$OUT/scaling" "${MAX_COPIES:-256}" 10 "${BUDGET_SECONDS:-120}" \
  "$PRIVACY/model/bank.xmi" "$PRIVACY/model/hospital.xmi" ${EXTRA_MODELS:-}

if [ "${SKIP_OVERHEAD:-0}" = "1" ]; then
  echo "== 2/2 skipped (SKIP_OVERHEAD=1)"
else
  echo "== 2/2 Time added by the aspects to the Green Bank example"
  java -cp "$BUILD/perf" perf.OverheadBenchmark "$OUT/overhead" "$RUNS" "$WEAVER" \
    "$(join "${LIBS[@]}" "$BUILD/privacymodel" "$BUILD/temda" "$BUILD/bank")" bank.BankProject
fi

echo
echo "Results are in $OUT"
