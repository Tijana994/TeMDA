#!/usr/bin/env bash
# Seeded-fault experiment reported in the thesis (Chapter 7).
#
# Usage: seeded/run-seeded.sh <path-to-PrivacyDSLv3> <path-to-bisisGDPRCompliance.xmi>
#   <path-to-PrivacyDSLv3>           checkout of https://github.com/Tijana994/PrivacyDSLv3 (bank.xmi and hospital.xmi are taken from its model folder)
#   <path-to-bisisGDPRCompliance.xmi> the BISIS model
#
# PrivacyModel is compiled from the sources, like ci/run-tests.sh, so the results belong to the current rules.
# Every mutant is one change on a fresh copy of a case-study model. It is saved, loaded again and validated
# with all OCL rules. The results are written to seeded/results/<date-time>/.
set -euo pipefail
trap 'echo "ERROR: command failed with exit code $? on line $LINENO: $BASH_COMMAND" >&2' ERR

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PRIVACY="$(cd "$1" && pwd)"
BISIS="$(cd "$(dirname "$2")" && pwd)/$(basename "$2")"
SEP=":"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*)
    SEP=";"
    # Java on Windows needs Windows paths
    ROOT="$(cygpath -m "$ROOT")"; PRIVACY="$(cygpath -m "$PRIVACY")"; BISIS="$(cygpath -m "$BISIS")";;
esac
PROJECT="$ROOT/TeMDA"
BUILD="$ROOT/seeded/build"
OUT="$ROOT/seeded/results/$(date +%Y%m%d-%H%M%S)"

join() { local IFS="$SEP"; echo "$*"; }

echo "== Java"
command -v javac >/dev/null || { echo "ERROR: javac was not found. Put the bin folder of JDK 21 on the PATH." >&2; exit 1; }
javac -version
java -version

rm -rf "$BUILD"
mkdir -p "$BUILD/privacymodel" "$BUILD/seeded" "$OUT"
LIBS=( "$PROJECT"/externallibs/*.jar "$PROJECT"/lib/java21/*.jar )

echo "== Compiling PrivacyModel"
# PrivacyModelTables.java is skipped, as in ci/run-tests.sh
find "$PRIVACY/src-gen" -name "*.java" ! -name "PrivacyModelTables.java" > "$BUILD/privacymodel.txt"
javac -nowarn -encoding UTF-8 -d "$BUILD/privacymodel" -cp "$(join "${LIBS[@]}")" @"$BUILD/privacymodel.txt"

echo "== Compiling the experiment"
CP="$(join "${LIBS[@]}" "$BUILD/privacymodel")"
javac -nowarn -encoding UTF-8 -d "$BUILD/seeded" -cp "$CP" "$ROOT"/seeded/src/seeded/*.java

echo "== Running the mutants"
cp "$PRIVACY/model/bank.xmi" "$PRIVACY/model/hospital.xmi" "$BISIS" "$OUT/"
java -cp "$CP$SEP$BUILD/seeded" seeded.SeededFaults "$OUT" \
  "$PRIVACY/model/bank.xmi" "$PRIVACY/model/hospital.xmi" "$BISIS"
