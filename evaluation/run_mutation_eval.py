"""
Evaluate MutantBench benchmarks: the original program and every valid mutant (see import_mutantbench.py).

For each of these program versions:
  collect  one Jazzer run on <Name>Assert.java (--fuzz-harness plain: on <Name>.java) from the start inputs of the
           benchmark (fuzzing.json), which continues after findings; every input is run without and with asserts and
           traced; equal traces are one path
  prove    one KeY proof per path (all in one KeY process), then one multi-trace proof over the same trace files

First all versions of all given benchmarks are collected (--jazzer-jobs at a time), then they are proved (--key-jobs
at a time, default 1), so no KeY time is measured while Jazzer runs.

--sample N: at most N of the valid mutants (after --mutants) per benchmark, chosen at random from the benchmark's name
and --sample-seed, so the same ones are chosen in every run with the same mutants.csv (e.g. both fuzzing settings).

--reuse-proofs <run>: before the proofs of a version, every path whose trace is identical to a path of the same version
in the other evaluation run (same sources, same functions.csv) gets that path's per-trace result, and only the other
paths are proved. The reused lines are listed in runs/<mutant>/reused_proofs.csv; their times are those of the other
run.

Written to mutation-out/mutation_<timestamp>/<Name>/:
  eval_config.json  parameters, and for every start of this script the versions of the tools
  runs.csv          one line per evaluated version: mutant, status (ok | failed), error, started, collect_s, prove_s
                    (after an interrupt only the time of the last attempt, collect_s empty if it was complete)
  runs/<mutant>/    jazzer.csv, inputs.csv, paths.csv, proofs.csv (columns: CollectCommand.java, ProveCommand.java),
                    traces/, proofs/ (KeY files), tool.log, jazzer.log, reused_proofs.csv (--reuse-proofs)
A failed version does not stop the others. If the script is started again, versions that are ok are skipped, failed
ones are repeated, and an interrupted one continues with its first missing proof. analyze_mutation_eval.py evaluates
the results.

Prerequisites: python import_mutantbench.py <Name>; gradlew installDist :runtime:jar

Usage:
  python run_mutation_eval.py MBTriangle MBMin
  python run_mutation_eval.py MBTriangle --mutants 1-20,35 --jazzer-jobs 4
  python run_mutation_eval.py MBTriangle MBQuickSort --sample 30   (at most 30 random valid mutants per benchmark)
"""

import argparse
import csv
import json
import os
import random
import shutil
import sys
import threading
import time
from datetime import datetime

import tracer_cli
from common import ORIGINAL, fuzzing_file, read_csv, resolve_run_dir, source_dir, version_dir

RUN_FIELDS = ["mutant", "status", "error", "started", "collect_s", "prove_s"]

# the header of proofs.csv, as ProveCommand writes it
PROOF_FIELDS = ["mode", "path", "status", "open_goals", "nodes", "wall_ms", "startup_ms", "automode_ms", "z3_ms",
                "z3_answer", "paths", "trace_length", "prefix_tree_nodes"]


class RunsFile:
    """runs.csv; lines are appended as soon as a version is finished."""

    def __init__(self, path):
        self.path = path
        self.lock = threading.Lock()
        self.finished = set()
        for row in read_csv(path):
            if row["status"] == "ok":
                self.finished.add(row["mutant"])

    def append(self, row):
        with self.lock:
            is_new = not os.path.isfile(self.path)
            with open(self.path, "a", encoding="utf-8", newline="") as f:
                writer = csv.DictWriter(f, fieldnames=RUN_FIELDS)
                if is_new:
                    writer.writeheader()
                writer.writerow(row)


def load_fuzzing(name):
    path = fuzzing_file(name)
    if not os.path.isfile(path):
        sys.exit("Missing %s - add the benchmark to create_start_inputs.py" % path)
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def write_start_inputs(bench_dir, start_inputs):
    """Writes the start inputs as files, which Jazzer needs. Returns their directory."""
    directory = os.path.join(bench_dir, "start-inputs")
    os.makedirs(directory, exist_ok=True)
    for number, hex_bytes in enumerate(start_inputs):
        with open(os.path.join(directory, "%02d" % number), "wb") as f:
            f.write(bytes.fromhex(hex_bytes))
    return directory


def is_collected(output):
    """paths.csv is written last, so it tells whether collect was complete."""
    return os.path.isfile(os.path.join(output, "paths.csv"))


class Benchmark:
    """The versions of one benchmark that are not finished yet, with their parameters and runs.csv."""

    def __init__(self, bench_dir, todo, parameters, start_inputs, runs, reuse_dir=None):
        self.bench_dir = bench_dir
        self.reuse_dir = reuse_dir  # this benchmark in the run of --reuse-proofs
        self.todo = todo
        self.parameters = parameters
        self.start_inputs = start_inputs
        self.runs = runs


class Version:
    """One program version during this start of the script; `row` becomes its line in runs.csv."""

    def __init__(self, benchmark, mutant):
        self.benchmark = benchmark
        self.mutant = mutant
        self.sources = source_dir(benchmark.bench_dir, mutant)
        self.output = version_dir(benchmark.bench_dir, mutant)
        self.row = {"mutant": mutant, "status": "ok", "error": "",
                    "started": datetime.now().isoformat(timespec="seconds"), "collect_s": "", "prove_s": ""}

    @property
    def name(self):
        return "%s %s" % (os.path.basename(self.benchmark.bench_dir), self.mutant)

    def fail(self, error):
        self.row["status"] = "failed"
        self.row["error"] = str(error)
        self.benchmark.runs.append(self.row)
        print("  %s: failed %s" % (self.name, error))


def collect(version):
    """Phase 1. A failed version is written to runs.csv and not proved."""
    if is_collected(version.output):
        return
    parameters = version.benchmark.parameters
    if os.path.isdir(version.output):  # left by an interrupted or failed collect
        shutil.rmtree(version.output)
    start = time.time()
    try:
        tracer_cli.collect(version.sources, version.output, version.benchmark.start_inputs, parameters["duration"],
                           parameters["jazzer_timeout"], parameters["max_len"], parameters["seed"],
                           parameters["fuzz_harness"])
    except (tracer_cli.CommandFailed, OSError) as error:
        version.fail(error)
        return
    version.row["collect_s"] = "%.1f" % (time.time() - start)
    print("  %s: collected (%s s)" % (version.name, version.row["collect_s"]))


def read_text(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def same_files(dir_a, dir_b):
    """True if both directories contain the same files with the same contents (not recursive)."""
    if not os.path.isdir(dir_a) or not os.path.isdir(dir_b):
        return False
    names = sorted(n for n in os.listdir(dir_a) if os.path.isfile(os.path.join(dir_a, n)))
    if names != sorted(n for n in os.listdir(dir_b) if os.path.isfile(os.path.join(dir_b, n))):
        return False
    return all(read_text(os.path.join(dir_a, n)) == read_text(os.path.join(dir_b, n)) for n in names)


def traces_by_content(output):
    """{trace text: path} of the paths of a collected version."""
    traces = {}
    for row in read_csv(os.path.join(output, "paths.csv")):
        traces[read_text(os.path.join(output, "traces", row["path"] + ".trace.txt")).strip()] = row["path"]
    return traces


def reuse_proofs(version):
    """Copies the per-trace results of identical traces from the run of --reuse-proofs into proofs.csv, so prove
    skips these paths. Returns the number of reused results."""
    other_bench = version.benchmark.reuse_dir
    other = version_dir(other_bench, version.mutant)
    if not is_collected(other) or not same_files(version.sources, source_dir(other_bench, version.mutant)):
        return 0
    if read_text(os.path.join(version.output, "functions.csv")) != read_text(os.path.join(other, "functions.csv")):
        return 0  # the traces refer to other function ids
    other_proofs = {}
    for row in read_csv(os.path.join(other, "proofs.csv")):  # the last line of a path counts
        if row["mode"] == "per_trace":
            other_proofs[row["path"]] = row
    other_traces = traces_by_content(other)
    proofs_csv = os.path.join(version.output, "proofs.csv")
    done = {row["path"] for row in read_csv(proofs_csv) if row["mode"] == "per_trace" and row["status"] != "key_error"}
    reused = []
    for trace, path in traces_by_content(version.output).items():
        row = other_proofs.get(other_traces.get(trace))
        if path in done or row is None or row["status"] == "key_error":
            continue
        reused.append(({**row, "path": path}, {"path": path, "source_run": os.path.dirname(other_bench),
                                               "source_path": row["path"]}))
    if not reused:
        return 0
    for file, fields, rows in ((proofs_csv, PROOF_FIELDS, [r for r, _ in reused]),
                               (os.path.join(version.output, "reused_proofs.csv"), ["path", "source_run", "source_path"],
                                [s for _, s in reused])):
        is_new = not os.path.isfile(file)
        with open(file, "a", encoding="utf-8", newline="") as f:
            writer = csv.DictWriter(f, fieldnames=fields, extrasaction="ignore")
            if is_new:
                writer.writeheader()
            writer.writerows(rows)
    return len(reused)


def prove(version):
    """Phase 2: the proofs of a collected version; writes its line of runs.csv."""
    if not is_collected(version.output):
        return  # collect failed
    parameters = version.benchmark.parameters
    start = time.time()
    try:
        if version.benchmark.reuse_dir:
            print("  %s: %d per-trace result(s) reused" % (version.name, reuse_proofs(version)))
        tracer_cli.prove(version.sources, version.output, parameters["key_timeout"], parameters["key_memory"],
                         None if version.benchmark.proof_mode == "both" else version.benchmark.proof_mode)
    except (tracer_cli.CommandFailed, OSError) as error:
        version.fail(error)
        return
    version.row["prove_s"] = "%.1f" % (time.time() - start)
    version.benchmark.runs.append(version.row)
    print("  %s: ok (collect %s s, prove %s s)" % (version.name, version.row["collect_s"], version.row["prove_s"]))


def interruptible(function):
    def call(version):
        try:
            function(version)
        except tracer_cli.Interrupted:
            pass
    return call


def prepare_benchmark(name, args):
    """Records the configuration; returns the benchmark with the versions still to evaluate."""
    bench_dir = os.path.join(args.run_dir, name)
    candidates = [row["id"] for row in read_csv(os.path.join(bench_dir, "mutants.csv"))
                  if row["status"] == "valid" and (args.mutants is None or row["id"] in args.mutants)]
    if args.sample is not None and len(candidates) > args.sample:
        chosen = set(random.Random("%s %d" % (name, args.sample_seed)).sample(candidates, args.sample))
        candidates = [m for m in candidates if m in chosen]
    mutants = [ORIGINAL] + candidates
    if not os.path.isdir(source_dir(bench_dir, ORIGINAL)):
        sys.exit("%s is not in %s - run import_mutantbench.py first" % (name, args.run_dir))

    fuzzing = load_fuzzing(name)
    parameters = {
        "duration": args.duration,
        "seed": args.seed,
        "jazzer_timeout": args.jazzer_timeout,
        "max_len": fuzzing["max_len"],
        "start_inputs": fuzzing["start_inputs"],
        "key_timeout": args.key_timeout,
        "key_memory": args.key_memory,
        "fuzz_harness": args.fuzz_harness,
        "sample": args.sample,
        "sample_seed": args.sample_seed if args.sample is not None else None,
    }
    tracer_cli.record_config(os.path.join(bench_dir, "eval_config.json"), parameters,
                             {"mutants": len(mutants) - 1, "jazzer_jobs": args.jazzer_jobs, "key_jobs": args.key_jobs,
                              "reuse_proofs": args.reuse_proofs, "proof_mode": args.proof_mode},
                             defaults={"fuzz_harness": "assert", "sample": None, "sample_seed": None})
    start_inputs = write_start_inputs(bench_dir, fuzzing["start_inputs"])

    runs = RunsFile(os.path.join(bench_dir, "runs.csv"))
    todo = [m for m in mutants if m not in runs.finished]
    print("%s: %d of %d program versions to evaluate" % (name, len(todo), len(mutants)))
    reuse_dir = None
    if args.reuse_proofs:
        reuse_dir = os.path.join(os.path.abspath(args.reuse_proofs), name)
        if not os.path.isdir(reuse_dir):
            sys.exit("%s is not in %s" % (name, args.reuse_proofs))
    benchmark = Benchmark(bench_dir, todo, parameters, start_inputs, runs, reuse_dir)
    benchmark.proof_mode = args.proof_mode
    return benchmark


def parse_ids(text):
    """'1,5-7' -> {'1', '5', '6', '7'}"""
    ids = set()
    for part in text.split(","):
        first, _, last = part.partition("-")
        for number in range(int(first), int(last or first) + 1):
            ids.add(str(number))
    return ids


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("benchmarks", nargs="+", help="Benchmark names, e.g. MBTriangle")
    parser.add_argument("--run", help="Output directory of import_mutantbench.py (default: latest)")
    parser.add_argument("--mutants", type=parse_ids, help="Mutant ids, e.g. 1,5-9 (default: all valid ones)")
    parser.add_argument("--sample", type=int, metavar="N",
                        help="At most N random valid mutants per benchmark (default: all), see --sample-seed")
    parser.add_argument("--sample-seed", type=int, default=1, help="Seed of --sample (default: 1)")
    parser.add_argument("--jazzer-jobs", type=int, default=8,
                        help="Versions collected (fuzzed and traced) in parallel (default: 8)")
    parser.add_argument("--key-jobs", type=int, default=1,
                        help="Versions proved in parallel, each with its own KeY process (default: 1)")
    parser.add_argument("--duration", type=int, default=15, help="Fuzzing time in seconds (default: 15)")
    parser.add_argument("--fuzz-harness", choices=["assert", "plain"], default="assert",
                        help="Harness Jazzer fuzzes: <Name>Assert.java or <Name>.java (default: assert)")
    parser.add_argument("--proof-mode", choices=["both", "per-trace", "multi-trace"], default="both",
                        help="Proofs per version (default: both)")
    parser.add_argument("--collect-only", action="store_true",
                        help="Only collect; a later start without this option proves the collected versions")
    parser.add_argument("--reuse-proofs", metavar="RUN",
                        help="Evaluation run (directory with <Name>/runs/) whose per-trace results are reused for "
                             "identical traces")
    parser.add_argument("--seed", type=int, default=1, help="Jazzer's random seed (default: 1)")
    parser.add_argument("--jazzer-timeout", type=int, default=5, help="Seconds per input (default: 5)")
    parser.add_argument("--key-timeout", type=int, default=120,
                        help="Seconds per KeY proof and path; the multi-trace proof gets this once per path "
                             "(default: 120)")
    parser.add_argument("--key-memory", default="4g", help="Heap per KeY process (default: 4g)")
    args = parser.parse_args()

    tracer_cli.check_installed()
    args.run_dir = resolve_run_dir(args.run)
    print("Using the mutants in " + args.run_dir)
    benchmarks = [prepare_benchmark(name, args) for name in args.benchmarks]
    versions = [Version(benchmark, mutant) for benchmark in benchmarks for mutant in benchmark.todo]
    print("Collecting %d program versions, %d at a time ..." % (len(versions), args.jazzer_jobs))
    tracer_cli.run_parallel(interruptible(collect), versions, args.jazzer_jobs)
    if args.collect_only:
        return  # runs.csv gets the versions when they are proved
    print("Proving, %d version(s) at a time ..." % args.key_jobs)
    tracer_cli.run_parallel(interruptible(prove), versions, args.key_jobs)


if __name__ == "__main__":
    main()
