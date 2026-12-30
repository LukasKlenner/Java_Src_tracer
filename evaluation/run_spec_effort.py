"""
Specification effort (RQ4): retracing, bounded verification and full verification of the same functional contract.

For every program:
  retracing  Jazzer fuzzes the Assert harness (collect), and every path is proven on its own and all paths in one
             proof (prove). The proof obligations are then proven again with the integer semantics of --int-rules,
             unless prove already wrote them with these semantics.
  bounded    One proof per input size: the contract of the method under test gets a precondition that fixes the
             size (see PROGRAMS), and the unmodified calculus expands all loops and calls (retracing off).
  full       The proof files of benchmarks/fullVerification (KeY's own specification and settings, or our own loop
             invariant), in plain auto mode: proof scripts are not run, only the integer semantics, the assertion
             semantics (if a file leaves it open) and the rule application limit are set.

All proofs run through KeyProver with the limits of the main evaluation (z3 per goal, rule application limit,
time limit per proof), one KeY process at a time.

Written to mutation-out/spec_effort_<timestamp>/:
  eval_config.json             parameters and versions of the tools
  <Program>/collect/           files of the collect and prove commands
  <Program>/retracing/         the per-trace and multi-trace proofs of the retracing variant
  <Program>/bounded/n<k>/      one bounded proof per size
  <Program>/full/<proof>/      one directory per proof file of the full verification
  proofs.csv                   one line per proof
  clauses.csv                  additional JML clauses of the full verification, by kind
  summary.csv                  one line per program, the table of the thesis

Usage:
  python run_spec_effort.py
  python run_spec_effort.py KEHIndex MBLastIndexOf --duration 10
  python run_spec_effort.py --resume spec_effort_2026-12-29_19.00.00
  python run_spec_effort.py --clauses-only
"""

import argparse
import csv
import glob
import json
import os
import posixpath
import re
import shutil
import statistics
import sys
from datetime import datetime

import tracer_cli
from common import MUTANTBENCH_DIR, MUTATION_OUT, PROJECT_ROOT, SCRIPT_DIR, TIMESTAMP_FORMAT, write_csv

KEY_EXAMPLES_DIR = os.path.join(SCRIPT_DIR, "benchmarks", "keyExamples")
FULL_DIR = os.path.join(SCRIPT_DIR, "benchmarks", "fullVerification")
KEY_PROVER_LIB = os.path.join(PROJECT_ROOT, "key-prover", "build", "install", "key-prover", "lib")

IGNORE_OVERFLOW = "arithmeticSemanticsIgnoringOF"


class Program:
    def __init__(self, sources, impl, sizes, bound, full_sources, full_proofs, counted_methods=None):
        self.sources = sources  # benchmark directory (harness, Assert harness, implementation, fuzzing.json)
        self.impl = impl  # implementation file in `sources`, with the contract of the method under test only
        self.sizes = sizes  # input sizes of the bounded variant: the sizes the harness can produce
        self.bound = bound  # size -> JML precondition that fixes it
        self.full_sources = full_sources  # directory below FULL_DIR with the specified sources
        self.full_proofs = full_proofs  # proof files in full_sources; None: generated (method under test only)
        self.counted_methods = counted_methods  # methods whose specification is counted (None: the whole file)


PROGRAMS = {
    "MBLastIndexOf": Program(os.path.join(MUTANTBENCH_DIR, "MBLastIndexOf"), "MBLastIndexOfImpl.java", range(0, 7),
                             lambda k: "array == null || array.length == %d" % k, "MBLastIndexOf", None),
    "KERemoveDup": Program(os.path.join(KEY_EXAMPLES_DIR, "KERemoveDup"), "RemoveDup.java", range(0, 7),
                           lambda k: "a.length == %d" % k, "KERemoveDup",
                           ["removeDup.key", "contains.key", "arrayPart.key"]),
    # the harness sorts a[1..] with a[0] as the smallest element, so the size is the length of a[1..]
    "KEPairInsertionSort": Program(os.path.join(KEY_EXAMPLES_DIR, "KEPairInsertionSort"), "PairInsertionSort.java",
                                   range(1, 7), lambda k: "a.length == %d && left == 1 && right == %d" % (k + 1, k),
                                   "KEPairInsertionSort", ["project.key"]),
    "KEHIndex": Program(os.path.join(KEY_EXAMPLES_DIR, "KEHIndex"), "HIndex.java", range(0, 7),
                        lambda k: "a.length == %d" % k, "KEHIndex", ["compute.key"], counted_methods=["compute"]),
    "KEQueens": Program(os.path.join(KEY_EXAMPLES_DIR, "KEQueens"), "Queens.java", range(1, 7),
                        lambda k: "n == %d" % k, "KEQueens",
                        ["Queens_nQueens.key", "Queens_isConsistent.key", "Queens_search.key"]),
    "KEQuicksort": Program(os.path.join(KEY_EXAMPLES_DIR, "KEQuicksort"), "Quicksort.java", range(0, 7),
                           lambda k: "array.length == %d" % k, "KEQuicksort",
                           ["toplevel.key", "sort.key", "split.key"]),
}


# ---- proof files ----

def set_json_option(text, key, value):
    """Sets "key" : "value" (choices) or "key" : value (numbers) in a proof file of the new settings format."""
    quoted = isinstance(value, str)
    pattern = r'("%s"\s*:\s*)("[^"]*"|\d+)' % re.escape(key)
    replacement = r'\g<1>"%s"' % value if quoted else r"\g<1>%d" % value
    new, count = re.subn(pattern, replacement, text)
    if count == 0:
        raise ValueError("no setting %s" % key)
    return new


def set_choices(text, choices, step_limit):
    """Sets the given choices and the rule application limit in a proof file of either settings format. A choice
    given as (value, False) is only added if the file does not set it."""
    if re.search(r'"Choice"\s*:', text):  # new format (JSON)
        for name, (value, force) in choices.items():
            if re.search(r'"%s"\s*:' % name, text):
                if force:
                    text = set_json_option(text, name, "%s:%s" % (name, value))
            else:
                text = re.sub(r'("Choice"\s*:\s*\{)', r'\g<1>\n        "%s" : "%s:%s",' % (name, name, value), text, 1)
        return set_json_option(text, "MaximumNumberOfAutomaticApplications", step_limit)

    # old format: "[Choice]DefaultChoices=name-name:value , ..." and "[Strategy]Maximum...=n" in \settings, or no
    # settings at all (\withOptions name:value; is turned into a choice)
    with_options = re.findall(r"\\withOptions\s+([^;]*);", text)
    text = re.sub(r"\\withOptions\s+[^;]*;\s*", "", text)
    if "\\settings" not in text:
        text = '\\settings {\n    "[Choice]DefaultChoices=\n     [Strategy]MaximumNumberOfAutomaticApplications=0"\n}\n\n' + text
    match = re.search(r"\[Choice\]DefaultChoices=([^\n\"]*)", text)
    if match is None:
        text = re.sub(r'(\\settings\s*\{\s*")', r"\g<1>[Choice]DefaultChoices=\n", text, 1)
        match = re.search(r"\[Choice\]DefaultChoices=([^\n\"]*)", text)
    entries = [e.strip() for e in match.group(1).split(",") if e.strip()]
    for option in with_options:
        for item in option.split(","):
            name, value = item.strip().split(":")
            entries.append("%s-%s:%s" % (name, name, value))
    for name, (value, force) in choices.items():
        existing = [i for i, e in enumerate(entries) if e.startswith(name + "-")]
        if existing and not force:
            continue
        entries = [e for e in entries if not e.startswith(name + "-")] + ["%s-%s:%s" % (name, name, value)]
    text = text[:match.start(1)] + " , ".join(entries) + text[match.end(1):]
    if re.search(r"\[Strategy\]MaximumNumberOfAutomaticApplications=\d+", text):
        return re.sub(r"(\[Strategy\]MaximumNumberOfAutomaticApplications=)\d+", r"\g<1>%d" % step_limit, text)
    return re.sub(r"(\[Choice\]DefaultChoices=[^\n\"]*)",
                  r"\g<1>\n     [Strategy]MaximumNumberOfAutomaticApplications=%d" % step_limit, text, 1)


def add_precondition(source, clause):
    """Inserts the clause after the line that opens the (only) normal_behavio(u)r contract."""
    match = re.search(r"normal_behavio(u)?r[^\n]*\n", source)
    return source[:match.end()] + "      @ requires %s;\n" % clause + source[match.end():]


def plain_proof_file(retracing_file, loop_option):
    """The proof file of a retracing proof, turned into a proof of the unmodified calculus (same settings)."""
    text = open(retracing_file, encoding="utf-8").read()
    text = text.replace('"Java Profile with Tracing"', '"Java Profile"')
    text = set_json_option(text, "retracing", "retracing:off")
    text = set_json_option(text, "LOOP_OPTIONS_KEY", loop_option)
    text = re.sub(r"\s*\\trace(File|FunctionDB)\s+\"[^\"]*\";", "", text)
    return text


# ---- KeyProver ----

def java_executable():
    """Java of JAVA_HOME, as the start script of the tracer uses it. A bare "java" is not enough on Windows, where the
    search of CreateProcess finds a java.exe in System32 (often an old version) before the PATH."""
    home = os.environ.get("JAVA_HOME")
    if home:
        for name in ("java.exe", "java"):
            if os.path.isfile(os.path.join(home, "bin", name)):
                return os.path.join(home, "bin", name)
    return shutil.which("java") or "java"


def key_prover(files, args, timeout_s, log_path):
    """Proves the files in one KeY process; returns {file: closed | open | timeout | failed}."""
    command = [java_executable(), "-Xmx" + args.key_memory, "-cp", os.path.join(KEY_PROVER_LIB, "*"),
               "srctracer.keyprover.KeyProver", str(args.z3_timeout * 1000), str(timeout_s)] + files
    with open(log_path, "w", encoding="utf-8") as log:
        process = tracer_cli.start_process(command, log)
        process.wait()
    with tracer_cli._lock:
        tracer_cli._running.discard(process)
    if tracer_cli._stopping.is_set():
        raise tracer_cli.Interrupted()
    results, current = {}, None
    for line in open(log_path, encoding="utf-8", errors="replace"):
        if line.startswith("KeyProver: proving "):
            current = os.path.normcase(os.path.abspath(line[len("KeyProver: proving "):].strip()))
        elif line.startswith("KeyProver: failed ") and current:
            results[current] = "failed"
        elif line.startswith("KeyProver: ") and current:
            outcome = line[len("KeyProver: "):].split(",")[0]
            results[current] = "closed" if outcome == "closed" else "timeout" if "(timeout)" in outcome else "open"
    return {f: results.get(os.path.normcase(os.path.abspath(f)), "failed") for f in files}


def statistics_of(proof_file):
    """Nodes and times (s) from statistics.csv next to the proof file, or None."""
    path = os.path.join(os.path.dirname(proof_file), "statistics.csv")
    if not os.path.isfile(path):
        return None
    values = {}
    for line in open(path, encoding="utf-8"):
        if ";" in line:
            key, value = line.strip().split(";", 1)
            values.setdefault(key, value)
    return {"nodes": int(values["Nodes"].replace(",", "")),
            "z3_s": int(values.get("Z3 time", "0")) / 1000,
            "load_s": int(values.get("Load time", "0")) / 1000}


def automode_seconds(proof_file):
    """KeY writes the auto mode time as "123ms", "1.2s" or "2min" in its first line; the millisecond line follows."""
    path = os.path.join(os.path.dirname(proof_file), "statistics.csv")
    for line in open(path, encoding="utf-8"):
        if line.startswith("Automode time;") and line.strip().endswith("ms") and not re.search(r"\d\.\d", line):
            return int(line.strip().split(";")[1][:-2]) / 1000
    return None


def prove_all(files, args, timeout_s, log_path):
    """Proves the files that have no result yet (resume)."""
    todo = [f for f in files if not os.path.isfile(os.path.join(os.path.dirname(f), "result.txt"))]
    if todo:
        for file, status in key_prover(todo, args, timeout_s, log_path).items():
            open(os.path.join(os.path.dirname(file), "result.txt"), "w").write(status)


def result_row(program, variant, size, name, file):
    status = open(os.path.join(os.path.dirname(file), "result.txt")).read().strip()
    stats = statistics_of(file)
    return {"program": program, "variant": variant, "size": size, "proof": name, "status": status,
            "nodes": stats and stats["nodes"], "automode_s": stats and automode_seconds(file),
            "z3_s": stats and stats["z3_s"], "load_s": stats and stats["load_s"]}


# ---- variants ----

def write_start_inputs(sources, directory):
    with open(os.path.join(sources, "fuzzing.json"), encoding="utf-8") as f:
        fuzzing = json.load(f)
    os.makedirs(directory, exist_ok=True)
    for number, hex_bytes in enumerate(fuzzing["start_inputs"]):
        with open(os.path.join(directory, "%02d" % number), "wb") as f:
            f.write(bytes.fromhex(hex_bytes))
    return fuzzing["max_len"]


def retracing(name, program, out, args):
    """collect and prove, then the proof obligations again with the integer semantics of --int-rules."""
    collect_dir = os.path.join(out, "collect")
    start_inputs = os.path.join(out, "start-inputs")
    max_len = write_start_inputs(program.sources, start_inputs)
    if not os.path.isfile(os.path.join(collect_dir, "paths.csv")):
        tracer_cli.collect(program.sources, collect_dir, start_inputs, args.duration, args.jazzer_timeout, max_len,
                           args.seed)
    if not os.path.isfile(os.path.join(collect_dir, "proofs.csv")):
        tracer_cli.prove(program.sources, collect_dir, args.key_timeout, args.key_memory)
    retracing_dir = os.path.join(out, "retracing")
    if not os.path.isdir(retracing_dir):
        shutil.copytree(os.path.join(collect_dir, "proofs"), retracing_dir,
                        ignore=shutil.ignore_patterns("statistics.csv", "*.proof", "key.log"))
        for file in glob.glob(os.path.join(retracing_dir, "*", "proof.key")):
            text = open(file, encoding="utf-8").read()
            text = set_json_option(text, "intRules", "intRules:" + args.int_rules)
            text = set_json_option(text, "MaximumNumberOfAutomaticApplications", args.step_limit)
            open(file, "w", encoding="utf-8").write(text)
    per_trace = sorted(glob.glob(os.path.join(retracing_dir, "per_trace-*", "proof.key")))
    multi = os.path.join(retracing_dir, "multi_trace-all", "proof.key")
    prove_all(per_trace, args, args.key_timeout, os.path.join(out, "retracing-per-trace.log"))
    if os.path.isfile(multi):
        # the multi-trace proof gets the limits of all paths, as in prove
        prove_all([multi], args, args.key_timeout * len(per_trace), os.path.join(out, "retracing-multi-trace.log"))
    rows = [result_row(name, "retracing", None, os.path.basename(os.path.dirname(f))[len("per_trace-"):], f)
            for f in per_trace]
    if os.path.isfile(multi):
        rows.append(result_row(name, "retracing-multi", None, "all", multi))
    return rows, per_trace


def bounded_and_full_files(name, program, out, template, args):
    """Writes the proof files of the bounded and the full variant; returns [(variant, size, proof name, file)]."""
    files = []
    impl = open(os.path.join(program.sources, program.impl), encoding="utf-8").read()
    bounded_template = plain_proof_file(template, "LOOP_EXPAND")
    bounded_template = set_json_option(bounded_template, "intRules", "intRules:" + args.int_rules)
    bounded_template = set_json_option(bounded_template, "MaximumNumberOfAutomaticApplications", args.step_limit)
    for size in program.sizes:
        directory = os.path.join(out, "bounded", "n%d" % size)
        os.makedirs(os.path.join(directory, "java_source"), exist_ok=True)
        with open(os.path.join(directory, "java_source", program.impl), "w", encoding="utf-8") as f:
            f.write(add_precondition(impl, program.bound(size)))
        with open(os.path.join(directory, "proof.key"), "w", encoding="utf-8") as f:
            f.write(bounded_template)
        files.append(("bounded", size, "n%d" % size, os.path.join(directory, "proof.key")))

    full_sources = os.path.join(FULL_DIR, program.full_sources)
    full_dir = os.path.join(out, "full")
    if program.full_proofs is None:
        # our own specification: the settings of the bounded variant, but loop invariants instead of unrolling
        directory = os.path.join(full_dir, "main")
        os.makedirs(os.path.join(directory, "java_source"), exist_ok=True)
        shutil.copy(os.path.join(full_sources, program.impl), os.path.join(directory, "java_source"))
        text = set_json_option(bounded_template, "LOOP_OPTIONS_KEY", "LOOP_SCOPE_INV_TACLET")
        text = set_json_option(text, "METHOD_OPTIONS_KEY", "METHOD_CONTRACT")
        with open(os.path.join(directory, "proof.key"), "w", encoding="utf-8") as f:
            f.write(text)
        files.append(("full", None, "main", os.path.join(directory, "proof.key")))
        return files

    # KeY's files: sources next to them, one directory per proof file so that the results do not overwrite each other
    os.makedirs(full_dir, exist_ok=True)
    for entry in os.listdir(full_sources):
        source = os.path.join(full_sources, entry)
        if entry.endswith(".java"):
            shutil.copy(source, full_dir)
        elif os.path.isdir(source):
            shutil.copytree(source, os.path.join(full_dir, entry), dirs_exist_ok=True)
    choices = {"intRules": (args.int_rules, True), "assertions": ("on", False)}
    for proof in program.full_proofs:
        directory = os.path.join(full_dir, os.path.splitext(proof)[0])
        os.makedirs(directory, exist_ok=True)
        text = open(os.path.join(full_sources, proof), encoding="utf-8").read()
        text = re.sub(r'\\javaSource\s+"([^"]*)"', lambda m: '\\javaSource "%s"' % posixpath.normpath("../" + m.group(1)),
                      text)
        text = set_choices(text, choices, args.step_limit)
        with open(os.path.join(directory, proof), "w", encoding="utf-8") as f:
            f.write(text)
        files.append(("full", None, os.path.splitext(proof)[0], os.path.join(directory, proof)))
    return files


# ---- additional clauses of the full verification ----

CLAUSE_KINDS = ["requires", "ensures", "signals", "assignable", "accessible", "measured_by", "loop_invariant",
                "maintaining", "decreases", "decreasing", "ghost", "assert"]


def jml_blocks(source):
    """The JML annotations of a Java source with their position, without comments inside them and without the
    bodies of proof scripts (\\by { ... }), whose nested assertions belong to the script."""
    blocks = []
    for match in re.finditer(r"/\*@(.*?)\*/|//@([^\n]*)", source, re.S):
        text = match.group(1) if match.group(1) is not None else match.group(2)
        text = re.sub(r"//[^\n]*", "", text)
        scripts = 0
        while True:
            start = re.search(r"\\by\s*\{", text)
            if not start:
                break
            depth, i = 1, start.end()
            while depth:
                depth += {"{": 1, "}": -1}.get(text[i], 0)
                i += 1
            text = text[:start.start()] + text[i:]
            scripts += 1
        blocks.append((match.start(), text, scripts + len(re.findall(r"\\by\s+auto", text))))
    return blocks


def count_clauses(source):
    counts = dict.fromkeys(CLAUSE_KINDS, 0)
    scripts = 0
    for _, text, block_scripts in jml_blocks(source):
        for kind in CLAUSE_KINDS:
            counts[kind] += len(re.findall(r"(?<![\w\\])%s\b" % kind, text))
        scripts += block_scripts
    return counts, scripts


def method_range(source, method):
    """The part of the source from the JML annotations before the method to its end."""
    start = re.search(r"\b%s\s*\(" % re.escape(method), source).start()
    end = source.find("\n    }\n", start)
    before = source.rfind("*/", 0, start)
    first = source.rfind("/*@", 0, before) if before >= 0 else start
    return source[first:end]


def additional_clauses(name, program):
    """Clauses of the full verification minus those of the functional contract of the method under test."""
    full_sources = os.path.join(FULL_DIR, program.full_sources)
    sources = glob.glob(os.path.join(full_sources, "**", "*.java"), recursive=True)
    source = "\n".join(open(f, encoding="utf-8").read() for f in sources)
    if program.counted_methods:
        source = "\n".join(method_range(source, m) for m in program.counted_methods)
    total, scripts = count_clauses(source)
    contract, _ = count_clauses(re.search(r"/\*@.*?\*/", open(os.path.join(program.sources, program.impl),
                                                               encoding="utf-8").read(), re.S).group(0))
    additional = {kind: total[kind] - contract[kind] for kind in CLAUSE_KINDS}
    row = {"program": name}
    row.update({kind: n for kind, n in additional.items()})
    row["total"] = sum(additional.values())
    row["proof_scripts"] = scripts
    return row


# ---- summary ----

def summary_rows(rows, clauses):
    result = []
    for name in dict.fromkeys(r["program"] for r in rows):
        mine = [r for r in rows if r["program"] == name]
        per_trace = [r for r in mine if r["variant"] == "retracing"]
        multi = [r for r in mine if r["variant"] == "retracing-multi"]
        bounded = [r for r in mine if r["variant"] == "bounded"]
        full = [r for r in mine if r["variant"] == "full"]
        closed_bounded = [r for r in bounded if r["status"] == "closed"]
        closed_trace = [r for r in per_trace if r["status"] == "closed"]
        full_closed = bool(full) and all(r["status"] == "closed" for r in full)
        result.append({
            "program": name,
            "retracing_paths": len(per_trace),
            "retracing_closed": len(closed_trace),
            "retracing_automode_s": round(sum(r["automode_s"] or 0 for r in per_trace), 1),
            "retracing_closed_median_s": round(statistics.median(r["automode_s"] for r in closed_trace), 2)
            if closed_trace else None,
            "multi_trace_status": multi[0]["status"] if multi else None,
            "bounded_closed_sizes": " ".join(str(r["size"]) for r in closed_bounded),
            "bounded_open_sizes": " ".join(str(r["size"]) for r in bounded if r["status"] != "closed"),
            "bounded_closed_automode_s": round(sum(r["automode_s"] or 0 for r in closed_bounded), 1),
            "full_status": "closed" if full_closed else "open",
            "full_open_proofs": " ".join(r["proof"] for r in full if r["status"] != "closed"),
            "full_automode_s": round(sum(r["automode_s"] or 0 for r in full), 1) if full_closed else None,
            "full_clauses": clauses[name]["total"],
            "full_proof_scripts": clauses[name]["proof_scripts"],
        })
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("programs", nargs="*", default=list(PROGRAMS), help="default: " + " ".join(PROGRAMS))
    parser.add_argument("--duration", type=int, default=30, help="Fuzzing time in seconds (default: 30)")
    parser.add_argument("--seed", type=int, default=1, help="Jazzer's random seed (default: 1)")
    parser.add_argument("--jazzer-timeout", type=int, default=5, help="Seconds per input (default: 5)")
    parser.add_argument("--key-timeout", type=int, default=120, help="Seconds per proof (default: 120)")
    parser.add_argument("--key-memory", default="4g", help="Heap per KeY process (default: 4g)")
    parser.add_argument("--z3-timeout", type=int, default=15, help="Seconds of z3 per goal (default: 15)")
    parser.add_argument("--step-limit", type=int, default=100000,
                        help="Rule application limit per proof (default: 100000)")
    parser.add_argument("--int-rules", default=IGNORE_OVERFLOW,
                        help="Integer semantics of all proofs (default: %s)" % IGNORE_OVERFLOW)
    parser.add_argument("--clauses-only", action="store_true", help="Only count the clauses, no proofs")
    parser.add_argument("--resume", help="Continue this directory in mutation-out")
    args = parser.parse_args()
    unknown = [p for p in args.programs if p not in PROGRAMS]
    if unknown:
        sys.exit("Unknown programs: " + ", ".join(unknown))

    clauses = {name: additional_clauses(name, PROGRAMS[name]) for name in args.programs}
    if args.clauses_only:
        for row in clauses.values():
            print(row)
        return

    tracer_cli.check_installed()
    out_dir = os.path.join(MUTATION_OUT, args.resume or "spec_effort_" + datetime.now().strftime(TIMESTAMP_FORMAT))
    os.makedirs(out_dir, exist_ok=True)
    parameters = {key: value for key, value in vars(args).items() if key not in ("resume", "clauses_only")}
    tracer_cli.record_config(os.path.join(out_dir, "eval_config.json"), parameters, {})
    print("Writing to " + out_dir)

    rows = []

    def run(name):
        """One program after another (run_parallel with one job only for its handling of Ctrl+C)."""
        program = PROGRAMS[name]
        out = os.path.join(out_dir, name)
        try:
            print("%s: retracing" % name)
            retracing_rows, per_trace = retracing(name, program, out, args)
            print("%s: bounded and full verification" % name)
            files = bounded_and_full_files(name, program, out, per_trace[0], args)
            prove_all([f for _, _, _, f in files], args, args.key_timeout, os.path.join(out, "bounded-full.log"))
            rows.extend(retracing_rows)
            rows.extend(result_row(name, variant, size, proof, f) for variant, size, proof, f in files)
        except tracer_cli.CommandFailed as error:
            print("%s: %s" % (name, error))
        except tracer_cli.Interrupted:
            pass

    tracer_cli.run_parallel(run, args.programs, 1)
    if not rows:
        sys.exit("No proofs")
    rows.sort(key=lambda r: args.programs.index(r["program"]))

    write_csv(os.path.join(out_dir, "proofs.csv"), rows)
    write_csv(os.path.join(out_dir, "clauses.csv"), list(clauses.values()))
    summary = summary_rows(rows, clauses)
    write_csv(os.path.join(out_dir, "summary.csv"), summary)
    for row in summary:
        print(row)


if __name__ == "__main__":
    main()
