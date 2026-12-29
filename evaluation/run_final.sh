#!/bin/bash
# Final evaluation: all valid MutantBench mutants of the 11 programs (MBGcd excluded), in both fuzzing settings.
#
#   1. build the tracer, the runtime and key-prover
#   2. import the mutants once into <run>/assert and copy them to <run>/plain (identical sources, so proofs can be reused)
#   3. assert setting: Jazzer fuzzes <Name>Assert.java; per-trace proofs (one KeY process per version) and the
#      multi-trace proof for every version
#   4. plain setting: Jazzer fuzzes <Name>.java with the same parameters; per-trace proofs only, and the results of
#      identical traces are taken from the assert setting
#   5. analyze both runs (analysis.log, thesis_numbers.txt, plots) and compare them (thesis_numbers_harness.txt,
#      path_classes_by_harness)
#
# Everything is resumable: start the script again with the same run name and it continues where it stopped (finished
# versions are skipped, an interrupted version continues with its first missing proof).
#
# Usage (from anywhere):  evaluation/run_final.sh [run name, default: final]
# Smoke test:  PROGRAMS=MBMin EXTRA="--mutants 1" evaluation/run_final.sh smoke
# Random subset:  SAMPLE=30 evaluation/run_final.sh final  (at most 30 mutants per program)
# Results: evaluation/mutation-out/<run name>/{assert,plain}/
set -eo pipefail
cd "$(dirname "$0")"

PROGRAMS=${PROGRAMS:-"MBBubble MBBubbleSort MBDay MBDefroster MBInsert MBLastIndexOf MBMid MBMin MBQuickSort MBSubarray MBTriangle"}
EXTRA=${EXTRA:-}  # further options of run_mutation_eval.py for both settings, e.g. --mutants 1-3 (smoke test)
SAMPLE=${SAMPLE:-}  # at most this many random mutants per program (the same in both settings); empty: all
RUN=mutation-out/${1:-final}
ASSERT=$RUN/assert
PLAIN=$RUN/plain

# the same for both settings
SELECTION=${SAMPLE:+--sample $SAMPLE --sample-seed 1}
FUZZING="--duration 30 --seed 1 --jazzer-timeout 5 --jazzer-jobs 8"
PROVING="--key-timeout 120 --key-memory 4g --key-jobs 1"

log() { echo "[$(date +%H:%M:%S)] $*"; }

log "Building"
(cd .. && ./gradlew --quiet installDist :runtime:jar :runtime-binary:jar)

mkdir -p "$ASSERT" "$PLAIN"
for p in $PROGRAMS; do
  if [ ! -f "$ASSERT/$p/mutants.csv" ]; then
    log "Importing $p"
    python import_mutantbench.py "$p" --run "$ASSERT"
  fi
  if [ ! -f "$PLAIN/$p/mutants.csv" ]; then
    mkdir -p "$PLAIN/$p"
    for entry in original mutants invalid mutants.csv; do
      if [ -e "$ASSERT/$p/$entry" ]; then cp -r "$ASSERT/$p/$entry" "$PLAIN/$p/"; fi
    done
  fi
done

log "Setting 1: fuzzing the harness with asserts"
python run_mutation_eval.py $PROGRAMS --run "$ASSERT" --fuzz-harness assert --proof-mode both $SELECTION $FUZZING $PROVING $EXTRA \
  2>&1 | tee -a "$ASSERT/run.log"
python analyze_mutation_eval.py --run "$ASSERT" 2>&1 | tee "$ASSERT/analysis.log"

log "Setting 2: fuzzing the harness without asserts"
python run_mutation_eval.py $PROGRAMS --run "$PLAIN" --fuzz-harness plain --proof-mode per-trace \
  --reuse-proofs "$ASSERT" $SELECTION $FUZZING $PROVING $EXTRA 2>&1 | tee -a "$PLAIN/run.log"
python analyze_mutation_eval.py --run "$PLAIN" 2>&1 | tee "$PLAIN/analysis.log"

log "Comparing both settings"
python compare_fuzz_harness.py "$ASSERT" "$PLAIN" 2>&1 | tee "$PLAIN/compare.log"

log "ALL DONE: $RUN"
