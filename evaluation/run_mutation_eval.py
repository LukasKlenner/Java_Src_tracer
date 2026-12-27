"""
Evaluate MutantBench benchmarks: the original program and every valid mutant (see import_mutantbench.py).

For each of these program versions:
  collect  one Jazzer run on <Name>Assert.java from the start inputs of the benchmark (fuzzing.json), which continues
           after findings; every input is run without and with asserts and traced; equal traces are one path
  prove    one KeY proof per path (all in one KeY process), then one multi-trace proof over the same trace files

Written to mutation-out/mutation_<timestamp>/<Name>/:
  eval_config.json  parameters, and for every start of this script the versions of the tools
  runs.csv          one line per evaluated version: mutant, status (ok | failed), error, started, collect_s, prove_s
                    (after an interrupt only the time of the last attempt, collect_s empty if it was complete)
  runs/<mutant>/    jazzer.csv, inputs.csv, paths.csv, proofs.csv (columns: CollectCommand.java, ProveCommand.java),
                    traces/, proofs/ (KeY files), tool.log, jazzer.log
A failed version does not stop the others. If the script is started again, versions that are ok are skipped, failed
ones are repeated, and an interrupted one continues with its first missing proof. analyze_mutation_eval.py evaluates
the results.

Prerequisites: python import_mutantbench.py <Name>; gradlew installDist :runtime:jar

Usage:
  python run_mutation_eval.py MBTriangle MBMin
  python run_mutation_eval.py MBTriangle --mutants 1-20,35 --jobs 2
"""

import argparse
import csv
import json
import os
import shutil
import sys
import threading
import time
from datetime import datetime

import tracer_cli
from common import ORIGINAL, fuzzing_file, read_csv, resolve_run_dir, source_dir, version_dir

RUN_FIELDS = ["mutant", "status", "error", "started", "collect_s", "prove_s"]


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


def collect(sources, output, start_inputs, parameters):
    if os.path.isdir(output):  # left by an interrupted or failed collect
        shutil.rmtree(output)
    tracer_cli.collect(sources, output, start_inputs, parameters["duration"], parameters["jazzer_timeout"],
                       parameters["max_len"], parameters["seed"])


def evaluate_version(bench_dir, mutant, start_inputs, parameters):
    """Returns the line for runs.csv."""
    sources = source_dir(bench_dir, mutant)
    output = version_dir(bench_dir, mutant)
    row = {"mutant": mutant, "status": "ok", "error": "", "started": datetime.now().isoformat(timespec="seconds"),
           "collect_s": "", "prove_s": ""}
    try:
        if not is_collected(output):
            start = time.time()
            collect(sources, output, start_inputs, parameters)
            row["collect_s"] = "%.1f" % (time.time() - start)
        start = time.time()
        tracer_cli.prove(sources, output, parameters["key_timeout"], parameters["key_memory"])
        row["prove_s"] = "%.1f" % (time.time() - start)
    except (tracer_cli.CommandFailed, OSError) as error:
        row["status"] = "failed"
        row["error"] = str(error)
    return row


def evaluate_benchmark(name, args):
    bench_dir = os.path.join(args.run_dir, name)
    mutants = [ORIGINAL]
    for row in read_csv(os.path.join(bench_dir, "mutants.csv")):
        if row["status"] == "valid" and (args.mutants is None or row["id"] in args.mutants):
            mutants.append(row["id"])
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
    }
    tracer_cli.record_config(os.path.join(bench_dir, "eval_config.json"), parameters,
                             {"mutants": len(mutants) - 1, "jobs": args.jobs})
    start_inputs = write_start_inputs(bench_dir, fuzzing["start_inputs"])

    runs = RunsFile(os.path.join(bench_dir, "runs.csv"))
    todo = [m for m in mutants if m not in runs.finished]
    print("%s: %d of %d program versions to evaluate ..." % (name, len(todo), len(mutants)))

    def evaluate(mutant):
        try:
            row = evaluate_version(bench_dir, mutant, start_inputs, parameters)
        except tracer_cli.Interrupted:
            return
        runs.append(row)
        print("  %s: %s %s (collect %s s, prove %s s)" % (
            mutant, row["status"], row["error"], row["collect_s"], row["prove_s"]))

    tracer_cli.run_parallel(evaluate, todo, args.jobs)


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
    parser.add_argument("--jobs", type=int, default=1, help="Program versions evaluated in parallel (default: 1)")
    parser.add_argument("--duration", type=int, default=30, help="Fuzzing time in seconds (default: 30)")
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
    for name in args.benchmarks:
        evaluate_benchmark(name, args)


if __name__ == "__main__":
    main()
