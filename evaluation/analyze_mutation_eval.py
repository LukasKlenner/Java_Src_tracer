"""
Analyze the results of run_mutation_eval.py. Only program versions whose evaluation is complete are counted.

Printed and saved to the run directory:
  summary.csv      per program: mutants found by crashes, asserts and KeY, only by KeY; false alarms on the original
                   and on mutants labelled equivalent; paths without a KeY result
  paths.csv        every path of every version: what flags it as faulty, and its proof
  key_only.csv     mutants found by KeY but not by the fuzzer with asserts, with an input of each open path, to be
                   confirmed by hand
  multi_trace.csv  per version: one proof per trace compared with one proof over all traces
  thesis_numbers.txt  the numbers the text of the evaluation chapter states (thesis_numbers.py)
  path_classes, detection_time, multi_trace (.png, .pdf)  see plots.py

Usage:
  python analyze_mutation_eval.py                      all evaluated programs of the latest run
  python analyze_mutation_eval.py MBTriangle --run mutation_2026-12-22_12.03.43
"""

import argparse
import os
import sys
from statistics import median

import plots
import thesis_numbers
from common import read_csv, resolve_run_dir, write_csv
from results import ASSERT, CRASH, KEY_ONLY, NO_FAULT, load_benchmark, shared_prefix


# ---- mutants ----

def summarize(benchmark):
    faulty = benchmark.faulty_mutants
    equivalent = benchmark.equivalent_mutants
    original = benchmark.original
    paths = [p for v in benchmark.versions for p in v.paths]
    return {
        "program": benchmark.name,
        "mutants": len(faulty),
        "found_by_crash": sum(v.found_by_crash for v in faulty),
        "found_by_asserts": sum(v.found_by_asserts for v in faulty),
        "found_by_key": sum(v.found_by_key for v in faulty),
        "only_key": sum(is_found_only_by_key(v) for v in faulty),
        "only_asserts": sum(v.found_by_asserts and not v.found_by_key for v in faulty),
        "original_flagged_by_asserts": original[0].found_by_asserts if original else None,
        "original_flagged_by_key": original[0].found_by_key if original else None,
        "equivalent": len(equivalent),
        "equivalent_flagged_by_asserts": sum(v.found_by_asserts for v in equivalent),
        "equivalent_flagged_by_key": sum(v.found_by_key for v in equivalent),
        "paths": len(paths),
        "paths_without_key_result": sum(p.retraced and not p.key_has_result for p in paths),
        "paths_not_retraced": sum(p.proof is not None and not p.retraced for p in paths),
        "inputs_without_path": count_inputs_without_path(benchmark),
        "failed": len(benchmark.failed),
        "not_run": benchmark.mutants_not_run,
    }


def is_found_only_by_key(version):
    return version.found_by_key and not version.found_by_asserts


def count_inputs_without_path(benchmark):
    """Inputs that reach the method under test but have no trace, e.g. because of an endless loop."""
    count = 0
    for version in benchmark.versions:
        for i in version.inputs:
            if i.path.startswith(("run_", "trace_")):
                count += 1
    return count


def key_only_rows(benchmark):
    """One row per open path of a version that neither the fuzzer nor any input with asserts flags."""
    rows = []
    for version in benchmark.versions:
        if version.is_original or not is_found_only_by_key(version):
            continue
        for path in version.paths:
            if path.fault_class == KEY_ONLY:
                rows.append({"program": version.program, "mutant": version.mutant, "equivalent": version.equivalent,
                             "path": path.id, "input_hex": path.inputs[0].bytes_hex, "operator": version.operator,
                             "line": version.line, "transformation": version.transformation})
    return rows


# ---- paths ----

def path_rows(benchmark):
    rows = []
    for version in benchmark.versions:
        for path in version.paths:
            proof = path.proof
            rows.append({
                "program": version.program, "mutant": version.mutant, "equivalent": version.equivalent,
                "path": path.id, "trace_length": path.trace_length, "inputs": len(path.inputs),
                "class": path.fault_class, "key_status": proof.status if proof else None,
                "z3_answer": proof.z3_answer if proof else None, "nodes": proof.nodes if proof else None,
                "wall_s": proof.wall_s if proof else None, "automode_s": proof.automode_s if proof else None,
                "z3_s": proof.z3_s if proof else None,
            })
    return rows


def contradicting_paths(benchmark):
    """Paths whose proof is closed although one of their inputs fails: the contract and the asserts differ, or
    tracing or retracing is wrong."""
    names = []
    for version in benchmark.versions:
        for path in version.paths:
            is_faulty = path.fault_class in (CRASH, ASSERT)
            if is_faulty and path.proof is not None and path.proof.status == "closed":
                names.append("mutant %s %s" % (version.mutant, path.id))
    return names


# ---- multi-trace ----

def verdict(proofs):
    """open if any proof is open, closed if all are, otherwise no_result"""
    statuses = [proof.status for proof in proofs]
    if "open" in statuses:
        return "open"
    if all(status == "closed" for status in statuses):
        return "closed"
    return "no_result"


def proofs_until_verdict(proofs):
    """The proofs needed for the verdict: up to the first open one, otherwise all."""
    needed = []
    for proof in proofs:
        needed.append(proof)
        if proof.status == "open":
            break
    return needed


def total(times):
    """None if a time is unknown, because the timeout stopped its proof."""
    return None if None in times else sum(times)


def multi_trace_rows(benchmark):
    rows = []
    for version in benchmark.versions:
        per_trace = [p.proof for p in version.paths if p.retraced]  # the paths of the multi-trace proof
        multi = version.multi_proof
        if not per_trace or multi is None or any(p.reused for p in per_trace):
            continue  # with reused results, the per-trace times are not those of one process
        needed = proofs_until_verdict(per_trace)
        rows.append({
            "program": version.program, "mutant": version.mutant, "paths": len(per_trace),
            "shared_prefix": shared_prefix(multi), "trace_elements": multi.trace_length,
            "per_trace_verdict": verdict(per_trace), "multi_trace_verdict": verdict([multi]),
            # time to the verdict; with a bug, only the proofs up to the first open one count
            "per_trace_wall_s": sum(p.wall_s for p in needed), "multi_trace_wall_s": multi.wall_s,
            "per_trace_automode_s": total([p.automode_s for p in needed]), "multi_trace_automode_s": multi.automode_s,
            "per_trace_strategy_s": total([p.strategy_s for p in needed]), "multi_trace_strategy_s": multi.strategy_s,
            "per_trace_nodes": sum(p.nodes or 0 for p in needed), "multi_trace_nodes": multi.nodes,
        })
    return rows


# ---- printing ----

def print_table(headers, rows):
    lines = [headers]
    for row in rows:
        lines.append([str(cell) for cell in row])
    widths = [max(len(line[i]) for line in lines) for i in range(len(headers))]
    for line in lines:
        cells = [cell.ljust(width) for cell, width in zip(line, widths)]
        print("  " + "  ".join(cells))


def print_summaries(summaries):
    print("\nMutants found (not labelled equivalent)")
    rows = []
    for s in summaries:
        if s["mutants"] == 0:
            rows.append([s["program"]] + ["-"] * 6)
        else:
            rows.append([s["program"], s["mutants"], s["found_by_crash"], s["found_by_asserts"], s["found_by_key"],
                         s["only_key"], s["only_asserts"]])
    print_table(["program", "mutants", "crash", "asserts", "KeY", "only KeY", "only asserts"], rows)

    print("\nFalse alarms (or wrong labels)")
    rows = []
    for s in summaries:
        rows.append([s["program"], s["original_flagged_by_asserts"], s["original_flagged_by_key"], s["equivalent"],
                     s["equivalent_flagged_by_asserts"], s["equivalent_flagged_by_key"]])
    print_table(["program", "original: asserts", "original: KeY", "equivalent", "asserts", "KeY"], rows)

    print("\nCompleteness")
    rows = []
    for s in summaries:
        rows.append([s["program"], s["paths"], s["paths_without_key_result"], s["paths_not_retraced"],
                     s["inputs_without_path"], s["failed"], s["not_run"]])
    print_table(["program", "paths", "without KeY result", "not retraced (resource error)", "inputs without path",
                 "failed", "not run"], rows)


def print_paths(benchmarks):
    print("\nPaths by what flags them (all versions of a program)")
    rows = []
    for benchmark in benchmarks:
        classes = [p.fault_class for v in benchmark.versions for p in v.paths]
        rows.append([benchmark.name] + [classes.count(c) for c in (CRASH, ASSERT, KEY_ONLY, NO_FAULT)])
    print_table(["program", "crash", "additionally asserts", "only KeY", "no fault"], rows)
    for benchmark in benchmarks:
        for name in contradicting_paths(benchmark):
            print("  WARNING: closed proof, but an input fails: %s %s" % (benchmark.name, name))


def print_multi_trace(rows):
    print("\nOne proof per trace compared with one proof over all traces (time to the verdict)")
    if not rows:
        return
    table = []
    for result in ("closed", "open"):
        same = [r for r in rows if r["per_trace_verdict"] == result and r["multi_trace_verdict"] == result]
        if same:
            table.append([result, len(same), median_ratio(same, "wall_s"), median_ratio(same, "automode_s"),
                          median_ratio(same, "strategy_s"), median_ratio(same, "nodes")])
    print_table(["verdict of both", "versions", "median per-trace / multi: wall", "auto mode", "auto mode without z3",
                 "nodes"], table)
    different = [r for r in rows if r["per_trace_verdict"] != r["multi_trace_verdict"]]
    for r in different:
        print("  different verdict: %s %s: per trace %s, multi-trace %s" % (
            r["program"], r["mutant"], r["per_trace_verdict"], r["multi_trace_verdict"]))


def median_ratio(rows, quantity):
    """Rows without a value are left out: the auto-mode time is unknown if a proof before the first open one timed out."""
    ratios = []
    for r in rows:
        per_trace, multi_trace = r["per_trace_" + quantity], r["multi_trace_" + quantity]
        if per_trace is not None and multi_trace:
            ratios.append(per_trace / multi_trace)
    return "%.2f" % median(ratios) if ratios else "-"


# ---- main ----

def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("benchmarks", nargs="*", help="Benchmark names (default: all evaluated ones)")
    parser.add_argument("--run", help="Output directory of import_mutantbench.py (default: latest)")
    args = parser.parse_args()

    run_dir = resolve_run_dir(args.run)
    names = args.benchmarks
    if not names:
        names = [d for d in sorted(os.listdir(run_dir)) if read_csv(os.path.join(run_dir, d, "runs.csv"))]
    benchmarks = [load_benchmark(run_dir, name) for name in names]
    benchmarks = [b for b in benchmarks if b.versions]
    if not benchmarks:
        sys.exit("No complete evaluation in " + run_dir)

    summaries = [summarize(b) for b in benchmarks]
    paths = [row for b in benchmarks for row in path_rows(b)]
    key_only = [row for b in benchmarks for row in key_only_rows(b)]
    multi_trace = [row for b in benchmarks for row in multi_trace_rows(b)]

    print_summaries(summaries)
    print_paths(benchmarks)
    print_multi_trace(multi_trace)
    print("\nMutants found only by KeY (to be confirmed): %d open path(s)" % len(key_only))
    for row in key_only:
        print("  %(program)s %(mutant)s %(path)s input %(input_hex)s: %(transformation)s" % row)
    print()

    write_csv(os.path.join(run_dir, "summary.csv"), summaries)
    write_csv(os.path.join(run_dir, "paths.csv"), paths)
    write_csv(os.path.join(run_dir, "key_only.csv"), key_only)
    write_csv(os.path.join(run_dir, "multi_trace.csv"), multi_trace)
    plots.plot_path_classes(benchmarks, os.path.join(run_dir, "path_classes"))
    duration = thesis_numbers.fuzzing_duration(run_dir, benchmarks) or 15
    plots.plot_detection_time(benchmarks, os.path.join(run_dir, "detection_time"), duration_s=duration)
    plots.plot_multi_trace(multi_trace, os.path.join(run_dir, "multi_trace"))
    plots.plot_multi_trace_overlap(multi_trace, os.path.join(run_dir, "multi_trace_overlap"))

    numbers = thesis_numbers.compute(run_dir, benchmarks, multi_trace)
    print("\nNumbers of the evaluation chapter\n" + numbers)
    with open(os.path.join(run_dir, "thesis_numbers.txt"), "w", encoding="utf-8") as f:
        f.write(numbers)
    print("Saved " + os.path.join(run_dir, "thesis_numbers.txt"))


if __name__ == "__main__":
    main()
