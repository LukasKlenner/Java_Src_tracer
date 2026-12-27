"""Paths, benchmark layout and small file helpers shared by the evaluation scripts."""

import csv
import os
import sys
from datetime import datetime

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
PROJECT_ROOT = os.path.dirname(SCRIPT_DIR)
BENCHMARKS_DIR = os.path.join(SCRIPT_DIR, "mutation", "benchmarks")  # mutated by Major
MUTANTBENCH_DIR = os.path.join(SCRIPT_DIR, "benchmarks", "mutantBench")  # mutants of MutantBench
MUTATION_OUT = os.path.join(SCRIPT_DIR, "mutation-out")

RUN_DIR_PREFIX = "mutation_"
TIMESTAMP_FORMAT = "%Y-%m-%d_%H.%M.%S"

ORIGINAL = "original"  # id of the unmutated program


# ---- benchmark layout ----

def harness_file(name):
    return name + ".java"


def assert_harness_file(name):
    return name + "Assert.java"


def impl_file(name):
    return name + "Impl.java"


def benchmark_files(name):
    return [harness_file(name), assert_harness_file(name), impl_file(name)]


def fuzzing_file(name):
    """max_len and start inputs of a MutantBench benchmark, see create_start_inputs.py."""
    return os.path.join(MUTANTBENCH_DIR, name, "fuzzing.json")


def source_dir(bench_dir, mutant):
    if mutant == ORIGINAL:
        return os.path.join(bench_dir, "original")
    return os.path.join(bench_dir, "mutants", mutant)


def version_dir(bench_dir, mutant):
    """Everything recorded for one program version (the original or a mutant)."""
    return os.path.join(bench_dir, "runs", mutant)


# ---- run directories (one per import) ----

def new_run_dir():
    path = os.path.join(MUTATION_OUT, RUN_DIR_PREFIX + datetime.now().strftime(TIMESTAMP_FORMAT))
    if os.path.exists(path):
        sys.exit("Run directory already exists: " + path)
    os.makedirs(path)
    return path


def resolve_run_dir(run=None):
    """`run` is a path or a directory name in mutation-out; None selects the latest one."""
    if run:
        path = run if os.path.isdir(run) else os.path.join(MUTATION_OUT, run)
        if not os.path.isdir(path):
            sys.exit("Run directory not found: " + run)
        return os.path.abspath(path)
    names = [d for d in os.listdir(MUTATION_OUT) if d.startswith(RUN_DIR_PREFIX)]
    if not names:
        sys.exit("No imported mutants in " + MUTATION_OUT)
    return os.path.join(MUTATION_OUT, max(names))


# ---- files ----

def read_text(path):
    with open(path, encoding="utf-8", newline="") as f:
        return f.read()


def write_text(path, text):
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text)


def read_csv(path):
    """Rows as dicts; no rows if the file does not exist."""
    if not os.path.isfile(path):
        return []
    with open(path, encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def write_csv(path, rows):
    """Writes dicts; the columns are all their keys in order of appearance, a missing key or None is empty, floats
    have 3 decimals."""
    if not rows:
        return
    fieldnames = list(dict.fromkeys(key for row in rows for key in row))
    with open(path, "w", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=fieldnames)
        writer.writeheader()
        for row in rows:
            cells = {}
            for key, value in row.items():
                cells[key] = "%.3f" % value if isinstance(value, float) else value
            writer.writerow(cells)
    print("Saved " + path)
