"""
Scaling experiment: how the time of a KeY proof grows with the trace length.

For the original version of each program and growing array length, random arrays are traced and every distinct path is
proven on its own. Nothing is fuzzed, so all traces come from a correct program and only their length differs.

Written to mutation-out/scaling_<timestamp>/:
  eval_config.json                   parameters and versions of the tools
  <Program>/n<length>/               start-inputs/ and the files of the collect and prove commands
  scaling.csv                        one line per proof
  scaling.png                        see plots.py

Usage:
  python run_scaling.py
  python run_scaling.py MBBubbleSort --lengths 1,2,3 --inputs 2
  python run_scaling.py --resume scaling_2026-12-22_16.00.00
"""

import argparse
import os
import random
import sys
from datetime import datetime

import plots
import tracer_cli
from common import MUTANTBENCH_DIR, MUTATION_OUT, TIMESTAMP_FORMAT, write_csv
from results import load_proofs

PROGRAMS = ["MBBubbleSort", "MBLastIndexOf", "MBQuickSort"]
INPUT_TIMEOUT_S = 5


def random_input(program, length, rng):
    """Harness input for a random array of the given length."""
    array = rng.randbytes(length)
    if program == "MBLastIndexOf":
        # searched value, then the start index: the last element, so the whole array may be searched
        return rng.randbytes(1) + bytes([max(length - 1, 0)]) + array
    return array


def write_inputs(program, length, count, directory):
    """The same inputs for every start of this script."""
    os.makedirs(directory, exist_ok=True)
    rng = random.Random("%s %d" % (program, length))
    for number in range(count):
        with open(os.path.join(directory, "%02d" % number), "wb") as f:
            f.write(random_input(program, length, rng))


def run_length(program, length, out_dir, args):
    """Traces and proves the inputs of one array length."""
    directory = os.path.join(out_dir, program, "n%d" % length)
    sources = os.path.join(MUTANTBENCH_DIR, program)
    start_inputs = os.path.join(directory, "start-inputs")
    write_inputs(program, length, args.inputs, start_inputs)
    if not os.path.isfile(os.path.join(directory, "paths.csv")):
        # duration 0: only run the start inputs
        tracer_cli.collect(sources, directory, start_inputs, duration=0, jazzer_timeout=INPUT_TIMEOUT_S,
                           max_len=length + 2, seed=1)
    tracer_cli.prove(sources, directory, args.key_timeout, args.key_memory, proof_mode="per-trace")


def scaling_rows(out_dir, programs, lengths):
    rows = []
    for program in programs:
        for length in lengths:
            proofs, _ = load_proofs(os.path.join(out_dir, program, "n%d" % length))
            for path, proof in proofs.items():
                has_time = proof.automode_s is not None
                rows.append({
                    "program": program, "array_length": length, "path": path, "trace_length": proof.trace_length,
                    "status": proof.status, "wall_s": proof.wall_s, "automode_s": proof.automode_s,
                    "strategy_s": proof.automode_s - proof.z3_s if has_time else None,
                    "z3_s": proof.z3_s, "nodes": proof.nodes,
                })
    return rows


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("programs", nargs="*", default=PROGRAMS, help="default: " + " ".join(PROGRAMS))
    parser.add_argument("--lengths", default="1,2,3,4,5,6,8,10", help="Array lengths (default: 1,2,3,4,5,6,8,10)")
    parser.add_argument("--inputs", type=int, default=5, help="Random arrays per length (default: 5)")
    parser.add_argument("--key-timeout", type=int, default=120, help="Seconds per proof (default: 120)")
    parser.add_argument("--key-memory", default="4g", help="Heap per KeY process (default: 4g)")
    parser.add_argument("--jobs", type=int, default=1, help="Array lengths evaluated in parallel (default: 1)")
    parser.add_argument("--resume", help="Continue this directory in mutation-out")
    args = parser.parse_args()
    unknown = [p for p in args.programs if p not in PROGRAMS]
    if unknown:
        sys.exit("No inputs defined for: " + ", ".join(unknown))

    tracer_cli.check_installed()
    out_dir = os.path.join(MUTATION_OUT, args.resume or "scaling_" + datetime.now().strftime(TIMESTAMP_FORMAT))
    os.makedirs(out_dir, exist_ok=True)
    lengths = [int(n) for n in args.lengths.split(",")]
    parameters = {"programs": args.programs, "lengths": lengths, "inputs": args.inputs,
                  "key_timeout": args.key_timeout, "key_memory": args.key_memory}
    tracer_cli.record_config(os.path.join(out_dir, "eval_config.json"), parameters, {"jobs": args.jobs})

    def run(task):
        program, length = task
        try:
            run_length(program, length, out_dir, args)
            print("  %s, array length %d: done" % task)
        except tracer_cli.CommandFailed as error:
            print("  %s, array length %d: %s" % (program, length, error))
        except tracer_cli.Interrupted:
            pass

    tasks = [(program, length) for program in args.programs for length in lengths]
    print("Writing to " + out_dir)
    tracer_cli.run_parallel(run, tasks, args.jobs)

    rows = scaling_rows(out_dir, args.programs, lengths)
    if not rows:
        sys.exit("No proofs")
    write_csv(os.path.join(out_dir, "scaling.csv"), rows)
    plots.plot_scaling(rows, os.path.join(out_dir, "scaling.png"))


if __name__ == "__main__":
    main()
