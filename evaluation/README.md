# Evaluation scripts

Scripts for the evaluation chapter of the thesis: mutants of MutantBench programs are fuzzed with Jazzer, every
recorded path is retraced with KeY, and the results of the oracles (crash, runtime asserts, KeY) are compared.
Every script describes its options and output files in its docstring (`python <script> --help`); this file gives
the overview and the usual order.

## Prerequisites

- Java 21, and the tracer built from the project root:
  `./gradlew installDist :runtime:jar :runtime-binary:jar` (`run_final.sh` does this itself)
- `tools/jazzer/jazzer.exe` and `tools/key/key-3.1.0-dev-exe.jar` in the project root, `z3` on the `PATH`
- A checkout of [MutantBench](https://github.com/MutantBench/MutantBench) next to `src-tracer-java`
  (default `../../MutantBench` from the project root; otherwise `import_mutantbench.py --mutantbench <dir>`)
- Python 3.10+ with the packages of `requirements.txt`:
  ```bash
  python -m venv .venv && source .venv/Scripts/activate    # Linux/macOS: .venv/bin/activate
  pip install -r requirements.txt
  ```

All scripts are run from this folder (`run_final.sh` from anywhere). Results go to `mutation-out/<run>/`.

## Layout

| Path | Content |
|---|---|
| `benchmarks/mutantBench/MB<Name>/` | One benchmark per program: `<Name>Impl.java` (method under test with its JML contract, the only file that is mutated), `<Name>.java` (Jazzer harness), `<Name>Assert.java` (the same harness with Java asserts equivalent to the contract, the runtime oracle), `fuzzing.json` (maximum input length and start inputs) |
| `benchmarks/fullVerification/`, `benchmarks/keyExamples/` | Programs and proof files of the specification-effort experiment (`run_spec_effort.py`) |
| `mutation-out/` | Results, one directory per run |
| `mutation/` | Old benchmarks for Major-generated mutants (`generate_mutants.py`), not used by the final evaluation |

The harnesses read one `int` from every four bytes of the fuzzer input (big-endian); arrays have up to six
elements. `MBDay` and `MBDefroster` map single bytes to their domain. `MBGcd` is excluded from the evaluation.

## Main evaluation (RQ1–RQ3)

### Everything at once

```bash
evaluation/run_final.sh final                    # all valid mutants (many hours)
SAMPLE=30 evaluation/run_final.sh final          # at most 30 random mutants per program (seed 1)
PROGRAMS=MBMin EXTRA="--mutants 1" evaluation/run_final.sh smoke    # smoke test, a few minutes
```

It builds the tool, imports the mutants, and evaluates them in two settings:

1. `mutation-out/<run>/assert/`: Jazzer fuzzes the Assert harness; per-trace and multi-trace proofs.
2. `mutation-out/<run>/plain/`: Jazzer fuzzes the plain harness; per-trace proofs only, results of traces that are
   identical to a trace of the first setting are reused.

Then it analyzes both runs and compares them. The script is resumable: start it again with the same run name and it
continues where it stopped. Parameters (fuzzing time 30 s, KeY limits, …) are set at the top of the script.

### Step by step

```bash
mkdir -p mutation-out/myrun
python import_mutantbench.py MBTriangle MBMin --run mutation-out/myrun      # mutants, mutants.csv
python run_mutation_eval.py MBTriangle MBMin --run mutation-out/myrun \
    --duration 30 --sample 30                                              # collect + prove every version
python analyze_mutation_eval.py --run mutation-out/myrun                   # tables, plots, thesis_numbers.txt
```

`run_mutation_eval.py` first collects all versions (Jazzer, `--jazzer-jobs` at a time, default 8) and then proves
them (`--key-jobs` at a time, default 1, so KeY times are not measured under Jazzer's load). Useful options:

| Option | Effect |
|---|---|
| `--mutants 1-20,35` | Only these mutant ids (the original is always included) |
| `--sample N [--sample-seed 1]` | At most N random valid mutants per program, the same ones in every run |
| `--fuzz-harness assert\|plain` | Harness Jazzer fuzzes (default `assert`) |
| `--proof-mode both\|per-trace\|multi-trace` | Which proofs are run (default `both`) |
| `--collect-only` | Only fuzz and trace; a later start without it proves |
| `--reuse-proofs <run>` | Take over the per-trace results of identical traces from another run |

A run directory remembers its parameters (`eval_config.json`); starting it again with different ones is refused.

Per program version, `runs/<version>/` holds `jazzer.csv`, `inputs.csv`, `paths.csv`, `proofs.csv` (columns
documented in `CollectCommand.java` and `ProveCommand.java`), the traces and the KeY files.

### Analysis

| Script | Output |
|---|---|
| `analyze_mutation_eval.py [--run <run>]` | `summary.csv`, `paths.csv`, `key_only.csv` (KeY-only findings to confirm by hand), `multi_trace.csv`, plots, and `thesis_numbers.txt`: every number the chapter states, one line per statement |
| `compare_fuzz_harness.py <assert run> <plain run>` | Paths and kills of the two fuzzing settings, plot `path_classes_by_harness`, `thesis_numbers_harness.txt` |

`plots.py`, `results.py` and `thesis_numbers.py` are used by these scripts and are not run on their own.

## Further experiments

| Script | Purpose |
|---|---|
| `run_scaling.py` | Proof time over trace length on the original programs (random arrays of growing length, no fuzzing) |
| `run_spec_effort.py` | Specification effort: retracing compared with bounded and full verification of the same contract |
| `run_overhead.py` | Tracing overhead (RQ5): run time and trace length of the original programs uninstrumented, instrumented without and with implicit exceptions, text and binary runtime. Workloads in `overhead/workloads/`, Java side `srctracer.OverheadBenchmark`. Needs `gradlew installDist :runtime:jar :runtime-binary:jar`; run it alone on the machine |

All write a new `mutation-out/<name>_<timestamp>/` and continue an interrupted run with `--resume <dir>`.

## Maintenance

- `create_start_inputs.py [--array-elements N]` regenerates the `fuzzing.json` files (two basic start inputs per
  program: all values 0, and 1, 2, 3, …). After a change, all versions of the program must be evaluated again.
- After changing a harness or a contract, import the program again into a new run.
- `tracer_cli.py` and `common.py` are helpers (running the Java tool, paths).
