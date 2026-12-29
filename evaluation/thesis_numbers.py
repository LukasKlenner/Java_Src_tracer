"""
The numbers that the text of the evaluation chapter (RQ1 effectiveness, RQ2 generalization, RQ3 performance and
multi-trace retracing) states, computed from the results of one run. analyze_mutation_eval.py prints them and saves
them as thesis_numbers.txt; compare_fuzz_harness.py adds those of the second fuzzing setting.

Each line names the statement of the chapter it belongs to, so the text can be updated line by line after a new run.
"""

import json
import os
from collections import Counter, defaultdict
from statistics import median

from common import read_csv
from results import ASSERT, CRASH, KEY_ONLY, NO_FAULT

# order of the rows of the RQ1 table: programs with non-equivalent mutants first
TABLE_ORDER = ["MBTriangle", "MBQuickSort", "MBBubbleSort", "MBLastIndexOf", "MBSubarray", "MBMid", "MBMin", "MBDay",
               "MBInsert", "MBBubble", "MBDefroster"]


class Report:
    def __init__(self):
        self.lines = []

    def section(self, title):
        self.lines.append("")
        self.lines.append("== " + title)

    def add(self, text, *values):
        self.lines.append("  " + (text % values if values else text))

    def text(self):
        return "\n".join(self.lines).lstrip("\n") + "\n"


def is_open(path):
    return path.proof is not None and path.proof.status == "open"


def is_closed(path):
    return path.proof is not None and path.proof.status == "closed"


def has_key_only_path(version):
    """KeY reports a bug on a path whose recorded inputs all pass."""
    return any(p.fault_class == KEY_ONLY for p in version.paths)


def fuzzing_duration(run_dir, benchmarks):
    for benchmark in benchmarks:
        path = os.path.join(run_dir, benchmark.name, "eval_config.json")
        if os.path.isfile(path):
            with open(path, encoding="utf-8") as f:
                return json.load(f)["parameters"]["duration"]
    return None


def fmt(value, digits=2):
    return "-" if value is None else "%.*f" % (digits, value)


def ordered(benchmarks):
    rank = {name: i for i, name in enumerate(TABLE_ORDER)}
    return sorted(benchmarks, key=lambda b: (rank.get(b.name, len(rank)), b.name))


# ---- RQ1 ----

def rq1(report, benchmarks):
    versions = [v for b in benchmarks for v in b.versions]
    faulty = [v for v in versions if not v.equivalent]
    correct = [v for v in versions if v.equivalent]

    report.section("RQ1 table (tab:evaluation:effectiveness)")
    report.add("program: mutants, killed by crash / runtime / KeY / KeY on a passing path (KeY*); open proofs: original, "
               "equivalent flagged / equivalent; paths without KeY result (incl. not retraced)")
    totals = Counter()
    for b in ordered(benchmarks):
        f = b.faulty_mutants
        eq = b.equivalent_mutants
        paths = [p for v in b.versions for p in v.paths]
        no_result = sum(not p.key_has_result for p in paths)
        original_open = sum(is_open(p) for v in b.original for p in v.paths)
        killed = [len(f), sum(v.found_by_crash for v in f), sum(v.found_by_asserts for v in f),
                  sum(v.found_by_key for v in f), sum(has_key_only_path(v) for v in f)]
        report.add("%-14s %-18s original %d, equivalent %d / %d, no result %.0f %% (%d of %d paths)",
                   b.name, " ".join(map(str, killed)) if f else "--", original_open,
                   sum(v.found_by_key for v in eq), len(eq), 100 * no_result / len(paths) if paths else 0,
                   no_result, len(paths))
        for key, value in zip(("mutants", "crash", "runtime", "key", "key_star"), killed):
            totals[key] += value
        totals["original_open"] += original_open
        totals["equivalent_flagged"] += sum(v.found_by_key for v in eq)
        totals["equivalent"] += len(eq)
        totals["no_result"] += no_result
        totals["paths"] += len(paths)
    report.add("%-14s %d %d %d %d %d, original %d, equivalent %d / %d, no result %.1f %% (%d of %d paths)", "Total",
               totals["mutants"], totals["crash"], totals["runtime"], totals["key"], totals["key_star"],
               totals["original_open"], totals["equivalent_flagged"], totals["equivalent"],
               100 * totals["no_result"] / max(totals["paths"], 1), totals["no_result"], totals["paths"])

    report.section("RQ1 answer and text")
    report.add("non-equivalent mutants: %d, equivalent mutants: %d, originals: %d", len(faulty),
               sum(not v.is_original for v in correct), sum(v.is_original for v in correct))
    report.add("killed: crash %d, runtime %d, KeY %d", sum(v.found_by_crash for v in faulty),
               sum(v.found_by_asserts for v in faulty), sum(v.found_by_key for v in faulty))
    report.add("KeY-killed mutants whose open paths all have a failing input: %d; with a path whose inputs all pass: %d",
               sum(v.found_by_key and not has_key_only_path(v) for v in faulty),
               sum(has_key_only_path(v) for v in faulty))
    report.add("missed by KeY: %s", ", ".join("%s %s" % (v.program, v.mutant) for v in faulty if not v.found_by_key)
               or "none")
    correct_unflagged = [v for v in correct if not v.found_by_key]
    report.add("correct versions proven (originals + equivalent mutants without open proof): %d of %d",
               len(correct_unflagged), len(correct))
    report.add("equivalent mutants flagged by KeY (wrong label?): %s",
               ", ".join("%s %s" % (v.program, v.mutant) for v in correct if v.found_by_key) or "none")
    report.add("originals with an open proof: %s",
               ", ".join(v.program for v in correct if v.is_original and v.found_by_key) or "none")

    paths = [(v, p) for v in versions for p in v.paths]
    report.add("closed proofs on a path with a failing input: %d",
               sum(is_closed(p) and p.fault_class in (CRASH, ASSERT) for _, p in paths))

    report.section("RQ1 difficulty of the mutants (fig:evaluation:detection-time)")
    for oracle in ("crash", "runtime", "key"):
        report.add("killed with the start inputs only, %s: %d", oracle, sum(killed_by_start_inputs(v, oracle)
                                                                         for v in faulty))
    runtime_times = [v.detection_s("asserts") for v in faulty if v.found_by_asserts]
    if runtime_times:
        report.add("runtime oracle: killed at 0 s (start input) %d, later %d, last kill after %.1f s",
                   sum(t == 0 for t in runtime_times), sum(t > 0 for t in runtime_times), max(runtime_times))
    crash_times = [v.detection_s("crash") for v in faulty if v.found_by_crash]
    if crash_times:
        report.add("crash oracle: last kill after %.1f s", max(crash_times))
    if runtime_times or crash_times:
        report.add("fuzzer kills no mutant after %.1f s", max(runtime_times + crash_times))

    report.section("RQ1 missed mutants and paths without result")
    not_retraced = [(v, p) for v, p in paths if p.proof is not None and not p.retraced]
    report.add("paths not retraced (stack overflow / out of memory): %d, versions %s, longest trace %d elements",
               len(not_retraced), ", ".join(sorted({"%s %s" % (v.program, v.mutant) for v, _ in not_retraced}))
               or "none", max((p.trace_length for _, p in not_retraced), default=0))
    without = [(v, p) for v, p in paths if p.retraced and not p.key_has_result]
    report.add("retraced paths without result: %d %s", len(without),
               ", ".join("%s %s %s (%s)" % (v.program, v.mutant, p.id, p.proof.status) for v, p in without))
    inputs_without_path = Counter(i.path for v in versions for i in v.inputs if i.path.startswith(("run_", "trace_")))
    report.add("inputs without path: %s", dict(inputs_without_path) or "none")
    for v in faulty:
        if not v.found_by_key:
            reasons = Counter(i.path for i in v.inputs if i.path.startswith(("run_", "trace_")))
            report.add("  missed %s %s: %d paths, %d not retraced, inputs without path %s", v.program, v.mutant,
                       len(v.paths), sum(p.proof is not None and not p.retraced for p in v.paths),
                       dict(reasons) or "none")

    report.section("RQ1 meaning of an open proof")
    open_paths = [p for _, p in paths if is_open(p)]
    report.add("open proofs: %d, Z3 answers %s", len(open_paths), dict(Counter(p.proof.z3_answer for p in open_paths)))
    report.add("  with a failing recorded input: %d, recorded inputs all pass: %d (confirm by hand)",
               sum(p.fault_class in (CRASH, ASSERT) for p in open_paths),
               sum(p.fault_class == KEY_ONLY for p in open_paths))


def killed_by_start_inputs(version, oracle):
    starts = [i for i in version.inputs if i.name.startswith("start-")]
    if oracle == "crash":
        return any(i.outcome != "ok" for i in starts)
    if oracle == "runtime":
        return any(i.outcome != "ok" or i.outcome_asserts != "ok" for i in starts)
    names = {i.name for i in starts}
    return any(is_open(p) and any(i.name in names for i in p.inputs) for p in version.paths)


# ---- RQ2 ----

def rq2(report, run_dir, benchmarks):
    versions = [v for b in benchmarks for v in b.versions]
    faulty = [v for v in versions if not v.equivalent]

    report.section("RQ2 paths (fig:evaluation:path-classification)")
    faulty_paths = [p for v in faulty for p in v.paths]
    classes = Counter(p.fault_class for p in faulty_paths)
    report.add("paths of the non-equivalent mutants: %d; crash %d, additionally runtime %d, only KeY %d, no bug %d",
               len(faulty_paths), classes[CRASH], classes[ASSERT], classes[KEY_ONLY], classes[NO_FAULT])
    passing = [p for p in faulty_paths if p.fault_class in (KEY_ONLY, NO_FAULT)]
    if passing:
        report.add("recorded inputs all pass: %d; KeY open %d (%.0f %%), closed %d, without result %d", len(passing),
                   classes[KEY_ONLY], 100 * classes[KEY_ONLY] / len(passing), sum(is_closed(p) for p in passing),
                   sum(not p.key_has_result for p in passing))
    equivalent = [v for v in versions if v.equivalent and not v.is_original]
    report.add("only-KeY paths of equivalent mutants: %d %s",
               sum(p.fault_class == KEY_ONLY for v in equivalent for p in v.paths),
               ", ".join("%s %s" % (v.program, v.mutant) for v in equivalent if has_key_only_path(v)))
    original_paths = [p for v in versions if v.is_original for p in v.paths]
    report.add("paths of the originals: %d, only KeY %d", len(original_paths),
               sum(p.fault_class == KEY_ONLY for p in original_paths))
    by_version = Counter("%s %s" % (v.program, v.mutant) for v in versions for p in v.paths
                         if p.fault_class == KEY_ONLY)
    report.add("only-KeY paths per version (confirm each with an input): %s", dict(by_version) or "none")

    report.section("RQ2 mutants")
    report.add("killed only by KeY: %s", ", ".join("%s %s" % (v.program, v.mutant) for v in faulty
                                                   if v.found_by_key and not v.found_by_asserts) or "none")
    both = [v for v in faulty if v.found_by_key and v.found_by_asserts]
    differing = [v for v in both if v.detection_s("key") != v.detection_s("asserts")]
    report.add("killed by KeY and runtime: %d, first faulty path found at the same time as the first runtime violation: "
               "%d", len(both), len(both) - len(differing))
    for v in differing:
        report.add("  %s %s: KeY path after %.1f s, runtime violation after %.1f s", v.program, v.mutant,
                   v.detection_s("key"), v.detection_s("asserts"))
    reports = [v.key_report_s() for v in faulty if v.found_by_key and v.key_report_s() is not None]
    if reports:
        report.add("time until KeY reports the bug (one proof at a time, from the start of Jazzer): median %.1f s, "
                   "max %.1f s, n %d", median(reports), max(reports), len(reports))
    for b in benchmarks:
        executions = [int(row["executions"]) for v in b.faulty_mutants
                      for row in read_csv(os.path.join(run_dir, b.name, "runs", v.mutant, "jazzer.csv"))
                      if row["executions"]]
        if executions:
            report.add("%s: median executions per non-equivalent mutant %.1f million", b.name,
                       median(executions) / 1e6)

    report.section("RQ2 consistency")
    failing_not_open = [(v, p) for v in versions for p in v.paths
                        if p.fault_class in (CRASH, ASSERT) and not is_open(p)]
    report.add("paths with a failing input that KeY does not classify as faulty: %d (not retraced %d, closed %d, "
               "no result %d)", len(failing_not_open),
               sum(p.proof is not None and not p.retraced for _, p in failing_not_open),
               sum(is_closed(p) for _, p in failing_not_open),
               sum(p.retraced and not p.key_has_result for _, p in failing_not_open))


# ---- RQ3 ----

def first_proved(version):
    """The path whose per-trace proof ran first in the KeY process of the version, so it includes KeY's start."""
    retraced = [p for p in version.paths if p.retraced and not p.proof.reused]
    return retraced[0] if retraced else None


def rq3(report, benchmarks):
    versions = [v for b in benchmarks for v in b.versions]
    closed = [(v, p) for v in versions for p in v.paths if is_closed(p) and not p.proof.reused]
    if not closed:
        return
    first = [p.proof for v, p in closed if first_proved(v) is p]
    rest = [p.proof for v, p in closed if first_proved(v) is not p]
    proofs = [p.proof for _, p in closed]

    report.section("RQ3 closed per-trace proofs")
    report.add("closed proofs: %d, trace length %d to %d elements, median total time %.2f s", len(proofs),
               min(p.trace_length for p in proofs), max(p.trace_length for p in proofs),
               median(p.wall_s for p in proofs))
    if first:
        report.add("first proof of a version (includes the start of KeY): n %d, median %.1f s, max %.1f s", len(first),
                   median(p.wall_s for p in first), max(p.wall_s for p in first))
    if rest:
        report.add("other proofs: n %d, loading median %.2f s, proof search + Z3 median %.2f s", len(rest),
                   median(p.wall_s - p.automode_s for p in rest), median(p.automode_s for p in rest))
    report.add("proof search + Z3 at most %.1f s", max(p.automode_s for p in proofs))
    xs, ys = [p.nodes for p in proofs], [p.automode_s for p in proofs]
    if len(set(xs)) > 1:
        mean_x, mean_y = sum(xs) / len(xs), sum(ys) / len(ys)
        slope = sum((x - mean_x) * (y - mean_y) for x, y in zip(xs, ys)) / sum((x - mean_x) ** 2 for x in xs)
        report.add("linear fit of the proof search: %.2f s per proof + %.2f ms per proof node", mean_y - slope * mean_x,
                   1000 * slope)
    open_proofs = [p.proof for v in versions for p in v.paths if is_open(p) and not p.proof.reused]
    if open_proofs:
        report.add("open proofs: n %d, median total time %.1f s, median time in Z3 %.1f s", len(open_proofs),
                   median(p.wall_s for p in open_proofs), median(p.z3_s for p in open_proofs))

    defroster = [b for b in benchmarks if b.name == "MBDefroster" and b.original]
    if defroster:
        original = defroster[0].original[0]
        report.add("Defroster original: %d paths; multi-trace proof %s nodes, %s s total, %s s auto mode",
                   len(original.paths), original.multi_proof.nodes if original.multi_proof else "-",
                   fmt(original.multi_proof.wall_s if original.multi_proof else None, 1),
                   fmt(original.multi_proof.automode_s if original.multi_proof else None, 1))


# ---- multi-trace ----

def multi_trace(report, rows):
    if not rows:
        return
    report.section("Multi-trace results (tab:evaluation:multi-trace-results)")
    pairs = Counter((r["per_trace_verdict"], r["multi_trace_verdict"]) for r in rows)
    report.add("versions compared: %d", len(rows))
    for (per_trace, multi), count in sorted(pairs.items()):
        report.add("per trace %s, multi-trace %s: %d", per_trace, multi, count)

    closed = [r for r in rows if r["per_trace_verdict"] == r["multi_trace_verdict"] == "closed"
              and r["per_trace_automode_s"] is not None and r["multi_trace_automode_s"] is not None]
    if closed:
        report.section("Multi-trace, no bug reported (fig:evaluation:multi-trace)")
        factors = [r["per_trace_wall_s"] / r["multi_trace_wall_s"] for r in closed]
        report.add("versions: %d; factor per-trace / multi-trace total time: median %.2f, min %.2f, max %.2f",
                   len(closed), median(factors), min(factors), max(factors))
        totals = {}
        for mode in ("per_trace", "multi_trace"):
            wall = sum(r[mode + "_wall_s"] for r in closed) / 60
            startup = sum(r[mode + "_wall_s"] - r[mode + "_automode_s"] for r in closed) / 60
            search = sum(r[mode + "_strategy_s"] for r in closed) / 60
            z3 = sum(r[mode + "_automode_s"] - r[mode + "_strategy_s"] for r in closed) / 60
            totals[mode] = (wall, startup, search, z3)
            report.add("%-11s total %.2f min = start of KeY and loading %.2f + proof search %.2f + Z3 %.2f", mode,
                       wall, startup, search, z3)
        saved = [a - b for a, b in zip(totals["per_trace"], totals["multi_trace"])]
        report.add("saved: total %.2f min, of it loading %.2f, proof search %.2f (%.0f %%)", saved[0], saved[1],
                   saved[2], 100 * saved[2] / totals["per_trace"][2] if totals["per_trace"][2] else 0)
        paths = sum(r["paths"] for r in closed)
        report.add("mean loading time per additional path of the per-trace proofs: %.2f s",
                   (totals["per_trace"][1] - totals["multi_trace"][1]) * 60 / max(paths - len(closed), 1))
        report.add("median factor of the auto mode per version: %.2f",
                   median(r["per_trace_automode_s"] / r["multi_trace_automode_s"] for r in closed))
        per_nodes = sum(r["per_trace_nodes"] for r in closed)
        multi_nodes = sum(r["multi_trace_nodes"] for r in closed)
        elements = sum(r["trace_elements"] for r in closed)
        shared = sum(r["trace_elements"] * r["shared_prefix"] for r in closed)
        report.add("proof nodes saved %.0f %%, trace elements shared %.0f %%", 100 * (1 - multi_nodes / per_nodes),
                   100 * shared / elements)

        report.section("Multi-trace per program (fig:evaluation:multi-trace-overlap)")
        by_program = defaultdict(list)
        for r in closed:
            by_program[r["program"]].append(r)
        for program, mine in sorted(by_program.items()):
            def total(key):
                return sum(r[key] for r in mine)
            report.add("%-14s n %2d: shared %3.0f %%, nodes saved %3.0f %%, auto mode saved %3.0f %%, total time saved "
                       "%3.0f %%", program, len(mine),
                       100 * sum(r["trace_elements"] * r["shared_prefix"] for r in mine) / total("trace_elements"),
                       100 * (1 - total("multi_trace_nodes") / total("per_trace_nodes")),
                       100 * (1 - total("multi_trace_automode_s") / total("per_trace_automode_s")),
                       100 * (1 - total("multi_trace_wall_s") / total("per_trace_wall_s")))

    opened = [r for r in rows if r["per_trace_verdict"] == r["multi_trace_verdict"] == "open"]
    if opened:
        report.section("Multi-trace, bug reported")
        report.add("versions: %d; median factor total time %.2f", len(opened),
                   median(r["per_trace_wall_s"] / r["multi_trace_wall_s"] for r in opened))
        automode = [r["per_trace_automode_s"] / r["multi_trace_automode_s"] for r in opened
                    if r["per_trace_automode_s"] is not None and r["multi_trace_automode_s"]]
        if automode:
            report.add("median factor auto mode %.2f", median(automode))


def compute(run_dir, benchmarks, multi_trace_rows):
    report = Report()
    report.section("Run")
    report.add("%s; fuzzing time %s s per version", run_dir, fuzzing_duration(run_dir, benchmarks))
    rq1(report, benchmarks)
    rq2(report, run_dir, benchmarks)
    rq3(report, benchmarks)
    multi_trace(report, multi_trace_rows)
    return report.text()
