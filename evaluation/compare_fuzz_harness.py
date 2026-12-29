"""
Compares two evaluation runs of the same program versions that differ in the harness Jazzer fuzzed
(run_mutation_eval.py --fuzz-harness assert | plain): which paths each run found (by trace content) and which faulty
mutants each oracle finds in each run. In both runs every input is judged by all oracles; only the guidance of the
fuzzer differs.

Writes fuzz_harness.csv (one line per version), the plot path_classes_by_harness and the numbers of the chapter's
section on the second setting (thesis_numbers_harness.txt) to the plain run and prints the tables.

Usage:
  python compare_fuzz_harness.py <run with assert harness> <run with plain harness> [benchmarks...]
"""

import argparse
import os
from collections import Counter

import plots
from common import read_csv, write_csv
from results import ASSERT, CRASH, KEY_ONLY, NO_FAULT, load_benchmark

ORACLES = [("crash", "found_by_crash"), ("asserts", "found_by_asserts"), ("key", "found_by_key")]


def traces(run_dir, version):
    """{trace text: path id} of a version."""
    directory = os.path.join(run_dir, version.program, "runs", version.mutant)
    result = {}
    for row in read_csv(os.path.join(directory, "paths.csv")):
        with open(os.path.join(directory, "traces", row["path"] + ".trace.txt"), encoding="utf-8") as f:
            result[f.read().strip()] = row["path"]
    return result


def compare(assert_run, plain_run, names):
    rows = []
    for name in names:
        plain_versions = {v.mutant: v for v in load_benchmark(plain_run, name).versions}
        for a in load_benchmark(assert_run, name).versions:
            p = plain_versions.get(a.mutant)
            if p is None:
                continue
            ta, tp = traces(assert_run, a), traces(plain_run, p)
            row = {"program": name, "mutant": a.mutant, "equivalent": a.equivalent,
                   "paths_assert": len(ta), "paths_plain": len(tp), "paths_identical": len(ta.keys() & tp.keys()),
                   "paths_only_assert": len(ta.keys() - tp.keys()), "paths_only_plain": len(tp.keys() - ta.keys())}
            for oracle, attribute in ORACLES:
                row["%s_assert" % oracle] = getattr(a, attribute)
                row["%s_plain" % oracle] = getattr(p, attribute)
            rows.append(row)
    return rows


def print_tables(rows):
    faulty = [r for r in rows if not r["equivalent"]]
    print("Faulty mutants found (of %d), by the harness Jazzer fuzzed" % len(faulty))
    print("  %-8s %8s %8s" % ("oracle", "assert", "plain"))
    for oracle, _ in ORACLES:
        print("  %-8s %8d %8d" % (oracle, sum(r[oracle + "_assert"] for r in faulty),
                                  sum(r[oracle + "_plain"] for r in faulty)))
    for setting in ("assert", "plain"):
        only_key = [r for r in faulty if r["key_" + setting] and not r["asserts_" + setting]]
        print("  only KeY (%s): %s" % (setting, ", ".join("%s %s" % (r["program"], r["mutant"]) for r in only_key)
                                       or "none"))
    print("\nVersions where an oracle differs between the settings")
    for r in rows:
        differing = [o for o, _ in ORACLES if r[o + "_assert"] != r[o + "_plain"]]
        if differing:
            print("  %s %s: %s" % (r["program"], r["mutant"], ", ".join(
                "%s %s -> %s" % (o, r[o + "_assert"], r[o + "_plain"]) for o in differing)))
    print("\nPaths: %d identical, %d only with the assert harness, %d only with the plain harness; "
          "%d of %d versions with identical paths" % (
              sum(r["paths_identical"] for r in rows), sum(r["paths_only_assert"] for r in rows),
              sum(r["paths_only_plain"] for r in rows),
              sum(r["paths_only_assert"] == 0 and r["paths_only_plain"] == 0 for r in rows), len(rows)))


def fails(i):
    return i.outcome != "ok" or i.outcome_asserts != "ok"


def harness_numbers(assert_run, plain_run, names, rows):
    """The numbers of the section on fuzzing without the runtime oracle (evaluation:plain-fuzzing)."""
    lines = []
    add = lines.append
    add("== Paths of both settings (all versions)")
    add("  versions with identical paths: %d of %d" % (
        sum(r["paths_only_assert"] == 0 and r["paths_only_plain"] == 0 for r in rows), len(rows)))
    add("  paths identical %d, only with asserts %d, only without %d" % (
        sum(r["paths_identical"] for r in rows), sum(r["paths_only_assert"] for r in rows),
        sum(r["paths_only_plain"] for r in rows)))
    for r in rows:
        if r["paths_only_assert"] or r["paths_only_plain"]:
            add("    %s %s: only with asserts %d, only without %d" % (r["program"], r["mutant"],
                                                                     r["paths_only_assert"], r["paths_only_plain"]))

    benchmarks = {"assert": [load_benchmark(assert_run, n) for n in names],
                  "plain": [load_benchmark(plain_run, n) for n in names]}
    add("== Path classes of the non-equivalent mutants (fig:evaluation:path-classes-by-harness)")
    for setting, run_benchmarks in benchmarks.items():
        paths = [p for b in run_benchmarks for v in b.faulty_mutants for p in v.paths]
        classes = [p.fault_class for p in paths]
        add("  %-6s paths %d: crash %d, runtime %d, only KeY %d, no bug %d" % (
            setting, len(paths), classes.count(CRASH), classes.count(ASSERT), classes.count(KEY_ONLY),
            classes.count(NO_FAULT)))

    faulty = [r for r in rows if not r["equivalent"]]
    add("== Killed mutants (tab:evaluation:harness-mutants), of %d" % len(faulty))
    for oracle, _ in ORACLES:
        add("  %-8s with asserts %d, without %d" % (oracle, sum(r[oracle + "_assert"] for r in faulty),
                                                     sum(r[oracle + "_plain"] for r in faulty)))
    for setting in ("assert", "plain"):
        only_key = [r for r in faulty if r["key_" + setting] and not r["asserts_" + setting]]
        add("  only KeY (%s): %d" % (setting, len(only_key)))

    add("== Mutants killed only by KeY in one setting")
    versions = {setting: {(v.program, v.mutant): v for b in bs for v in b.versions}
                for setting, bs in benchmarks.items()}
    run_dirs = {"assert": assert_run, "plain": plain_run}
    for setting, other in (("assert", "plain"), ("plain", "assert")):
        for r in faulty:
            if not (r["key_" + setting] and not r["asserts_" + setting]):
                continue
            key = (r["program"], r["mutant"])
            v, w = versions[setting][key], versions[other][key]
            open_paths = [p for p in v.paths if p.proof is not None and p.proof.status == "open"]
            other_traces = traces(run_dirs[other], w)
            mine = {path_id: text for text, path_id in traces(run_dirs[setting], v).items()}
            other_paths = {p.id: p for p in w.paths}
            other_classes = Counter(other_paths[other_traces[mine[p.id]]].fault_class for p in open_paths
                                    if mine[p.id] in other_traces)
            add("  %s %s (%s): %d open paths, %d inputs collected, %d of them violate the runtime oracle" % (
                r["program"], r["mutant"], setting, len(open_paths), len(v.inputs), sum(fails(i) for i in v.inputs)))
            add("    in the %s setting: %d of the open paths found, classes %s; %d inputs collected, %d violate the "
                "runtime oracle" % (other, sum(other_classes.values()), dict(other_classes), len(w.inputs),
                                    sum(fails(i) for i in w.inputs)))
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("assert_run", help="Run with --fuzz-harness assert (directory with <Name>/runs/)")
    parser.add_argument("plain_run", help="Run with --fuzz-harness plain")
    parser.add_argument("benchmarks", nargs="*", help="Benchmark names (default: all in both runs)")
    args = parser.parse_args()
    names = args.benchmarks or sorted(n for n in os.listdir(args.plain_run)
                                      if os.path.isfile(os.path.join(args.plain_run, n, "runs.csv"))
                                      and os.path.isfile(os.path.join(args.assert_run, n, "runs.csv")))
    rows = compare(args.assert_run, args.plain_run, names)
    print_tables(rows)
    plots.plot_path_classes_by_harness([load_benchmark(args.assert_run, n) for n in names],
                                       [load_benchmark(args.plain_run, n) for n in names],
                                       os.path.join(args.plain_run, "path_classes_by_harness"))
    write_csv(os.path.join(args.plain_run, "fuzz_harness.csv"), rows)
    numbers = harness_numbers(args.assert_run, args.plain_run, names, rows)
    print("\nNumbers of the section on the second setting\n" + numbers)
    with open(os.path.join(args.plain_run, "thesis_numbers_harness.txt"), "w", encoding="utf-8") as f:
        f.write(numbers)
    print("Saved " + os.path.join(args.plain_run, "thesis_numbers_harness.txt"))


if __name__ == "__main__":
    main()
