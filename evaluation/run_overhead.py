"""
Tracing overhead (RQ5): run time and trace length of the original programs in three variants,
  bare  not instrumented,
  noie  instrumented without implicit exceptions (--no-implicit-exceptions),
  full  instrumented with implicit exceptions,
each traced with the text and with the binary runtime into memory.

Every program runs a workload (overhead/workloads/<Program>Workload.java, random inputs with a fixed seed, the same
for all variants) in rounds. Every measurement is a fresh JVM (a fork): warm-up rounds, then measured rounds, of which
the median is taken; the result of a configuration is the median over its forks. The forks of all configurations are
run in a shuffled order, so that a slow phase of the machine does not hit one configuration only. The implementation
is instrumented without a start method (see srctracer.OverheadBenchmark); only the implementation is instrumented, the
workload is not.

Written to mutation-out/overhead_<timestamp>/:
  eval_config.json                 parameters and versions of the tools
  <Program>/<variant>/             instrumented source and classes; <Program>/static.json: inserted Trace calls
  counts.csv                       trace elements and sizes of one round per program and instrumented variant
  measurements.csv                 one line per fork (appended, so an interrupted run can be resumed)
  overhead.csv                     per program: times, factors, trace elements (see overhead_rows)
  overhead.png, overhead.pdf       see plots.py

Run it alone on the machine (no Jazzer or KeY jobs).

Usage:
  python run_overhead.py
  python run_overhead.py MBQuickSort --forks 2 --warmup 5 --rounds 5
  python run_overhead.py --resume overhead_2026-12-30_12.00.00
"""

import argparse
import json
import os
import random
import shutil
import statistics
import subprocess
import sys
from datetime import datetime

import plots
import tracer_cli
from common import MUTANTBENCH_DIR, MUTATION_OUT, PROJECT_ROOT, SCRIPT_DIR, TIMESTAMP_FORMAT, read_csv, write_csv

# workload size per program: calls per round, or the array length for BubbleSort, QuickSort and LastIndexOf;
# chosen so that a round of the uninstrumented program takes a few milliseconds
PROGRAMS = {
    "MBBubble": 200_000,
    "MBBubbleSort": 3_000,
    "MBDay": 500_000,
    "MBDefroster": 200_000,
    "MBInsert": 500_000,
    "MBLastIndexOf": 100_000,
    "MBMid": 1_000_000,
    "MBMin": 5_000_000,
    "MBQuickSort": 100_000,
    "MBSubarray": 200_000,
    "MBTriangle": 1_000_000,
}
CONFIGS = [("bare", None), ("noie", "text"), ("noie", "binary"), ("full", "text"), ("full", "binary")]
SEED = 1
JVM_OPTIONS = ["-Xms4g", "-Xmx4g"]

# as the CLI's start script: Windows finds C:\Windows\System32\java.exe before the PATH
JAVA = (os.path.join(os.environ["JAVA_HOME"], "bin", "java") if os.environ.get("JAVA_HOME")
        else shutil.which("java") or "java")
CLASSPATH = os.path.join(PROJECT_ROOT, "build", "install", "java-src-tracer", "lib", "*")
RUNTIME_JARS = {
    "text": os.path.join(PROJECT_ROOT, "runtime", "build", "libs", "runtime-0.1.0-SNAPSHOT.jar"),
    "binary": os.path.join(PROJECT_ROOT, "runtime-binary", "build", "libs", "runtime-binary-0.1.0-SNAPSHOT.jar"),
}
WORKLOADS_DIR = os.path.join(SCRIPT_DIR, "overhead", "workloads")

MEASUREMENT_FIELDS = ["program", "variant", "runtime", "fork", "size", "median_ms", "min_ms", "max_ms",
                      "trace_size", "checksum", "times_ns"]


def benchmark(arguments, log=None):
    """Runs srctracer.OverheadBenchmark and returns the JSON object of its last output line."""
    command = [JAVA] + JVM_OPTIONS + ["-cp", CLASSPATH, "srctracer.OverheadBenchmark"] + arguments
    result = subprocess.run(command, cwd=PROJECT_ROOT, capture_output=True, text=True)
    if log:
        with open(log, "a", encoding="utf-8") as f:
            f.write("> %s\n%s%s" % (" ".join(arguments), result.stdout, result.stderr))
    if result.returncode != 0:
        raise RuntimeError("%s failed:\n%s" % (" ".join(arguments[:2]), result.stderr[-2000:]))
    lines = result.stdout.strip().splitlines()
    return json.loads(lines[-1]) if lines and lines[-1].startswith("{") else None


def workload_class(program):
    return program + "Workload"


def prepare(program, out_dir):
    directory = os.path.join(out_dir, program)
    if not os.path.isfile(os.path.join(directory, "static.json")):
        benchmark(["prepare", os.path.join(MUTANTBENCH_DIR, program),
                   os.path.join(WORKLOADS_DIR, workload_class(program) + ".java"), directory],
                  log=os.path.join(out_dir, "prepare.log"))
    with open(os.path.join(directory, "static.json"), encoding="utf-8") as f:
        return json.load(f)


def count(program, variant, out_dir):
    result = benchmark(["count", os.path.join(out_dir, program, variant, "classes"), RUNTIME_JARS["text"],
                        RUNTIME_JARS["binary"], workload_class(program), str(SEED), str(PROGRAMS[program])])
    return {"program": program, "variant": variant, "elements": result["elements"],
            "text_bytes": result["text_bytes"], "binary_bytes": result["binary_bytes"],
            "kinds": " ".join("%s=%d" % kv for kv in sorted(result["kinds"].items()))}


def measure(program, variant, runtime, fork, out_dir, args):
    result = benchmark(["measure", os.path.join(out_dir, program, variant, "classes"),
                        RUNTIME_JARS[runtime] if runtime else "none", workload_class(program), str(SEED),
                        str(PROGRAMS[program]), str(args.warmup), str(args.rounds)])
    times = result["times_ns"]
    return {"program": program, "variant": variant, "runtime": runtime or "", "fork": fork,
            "size": PROGRAMS[program], "median_ms": statistics.median(times) / 1e6, "min_ms": min(times) / 1e6,
            "max_ms": max(times) / 1e6, "trace_size": result["trace_size"], "checksum": result["checksum"],
            "times_ns": " ".join(map(str, times))}


def append_csv(path, fields, row):
    new = not os.path.isfile(path)
    with open(path, "a", encoding="utf-8", newline="") as f:
        if new:
            f.write(",".join(fields) + "\n")
        f.write(",".join(str(row[k]) for k in fields) + "\n")


# ---- results ----

def overhead_rows(programs, measurements, counts, statics):
    """Per program: median time of each configuration (ms), the factors noie/bare, full/bare and full/noie per
    runtime, trace elements and sizes of both instrumented variants, inserted implicit-exception checks, and the time
    per trace element ((t - t_bare) / elements, ns)."""
    rows = []
    for program in programs:
        def time(variant, runtime):
            forks = [float(m["median_ms"]) for m in measurements
                     if m["program"] == program and m["variant"] == variant and m["runtime"] == (runtime or "")]
            return statistics.median(forks) if forks else None

        checksums = {m["checksum"] for m in measurements if m["program"] == program}
        if len(checksums) > 1:
            sys.exit("%s: the variants compute different results: %s" % (program, checksums))
        c = {r["variant"]: r for r in counts if r["program"] == program}
        static = statics[program]
        row = {"program": program, "size": PROGRAMS[program], "bare_ms": time("bare", None),
               "ie_checks": static["full"].get("_NO_IMPLICIT_EXCEPTION", 0),
               "trace_calls_noie": sum(static["noie"].values()), "trace_calls_full": sum(static["full"].values())}
        for variant in ("noie", "full"):
            row["elements_" + variant] = int(c[variant]["elements"])
            row["text_bytes_" + variant] = int(c[variant]["text_bytes"])
            row["binary_bytes_" + variant] = int(c[variant]["binary_bytes"])
        row["elements_factor"] = row["elements_full"] / row["elements_noie"]
        row["binary_bytes_factor"] = row["binary_bytes_full"] / row["binary_bytes_noie"]
        for runtime in ("text", "binary"):
            noie, full = time("noie", runtime), time("full", runtime)
            row["noie_%s_ms" % runtime] = noie
            row["full_%s_ms" % runtime] = full
            if None in (noie, full, row["bare_ms"]):
                continue
            row["noie_%s_vs_bare" % runtime] = noie / row["bare_ms"]
            row["full_%s_vs_bare" % runtime] = full / row["bare_ms"]
            row["full_vs_noie_%s" % runtime] = full / noie
            row["noie_%s_ns_per_element" % runtime] = (noie - row["bare_ms"]) * 1e6 / row["elements_noie"]
            row["full_%s_ns_per_element" % runtime] = (full - row["bare_ms"]) * 1e6 / row["elements_full"]
        rows.append(row)
    if rows:
        rows.append(geometric_mean_row(rows))
    return rows


def geometric_mean_row(rows):
    row = {"program": "geometric mean"}
    for key in rows[0]:
        if key.endswith(("_factor", "_vs_bare")) or key.startswith("full_vs_noie"):
            values = [r[key] for r in rows if r.get(key)]
            if values:
                row[key] = statistics.geometric_mean(values)
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("programs", nargs="*", default=list(PROGRAMS), help="default: all")
    parser.add_argument("--forks", type=int, default=10, help="JVMs per configuration (default: 10)")
    parser.add_argument("--warmup", type=int, default=50, help="Warm-up rounds per JVM (default: 50)")
    parser.add_argument("--rounds", type=int, default=50, help="Measured rounds per JVM (default: 50)")
    parser.add_argument("--resume", help="Continue this directory in mutation-out")
    args = parser.parse_args()
    unknown = [p for p in args.programs if p not in PROGRAMS]
    if unknown:
        sys.exit("No workload for: " + ", ".join(unknown))

    tracer_cli.check_installed()
    missing = [jar for jar in RUNTIME_JARS.values() if not os.path.isfile(jar)]
    if missing:
        sys.exit("Runtime JAR not found: %s\nRun: gradlew installDist :runtime:jar :runtime-binary:jar" % missing)
    out_dir = os.path.join(MUTATION_OUT, args.resume or "overhead_" + datetime.now().strftime(TIMESTAMP_FORMAT))
    os.makedirs(out_dir, exist_ok=True)
    parameters = {"programs": args.programs, "sizes": {p: PROGRAMS[p] for p in args.programs}, "forks": args.forks,
                  "warmup": args.warmup, "rounds": args.rounds, "seed": SEED, "jvm_options": JVM_OPTIONS}
    tracer_cli.record_config(os.path.join(out_dir, "eval_config.json"), parameters, {})
    print("Writing to " + out_dir)

    statics = {}
    for program in args.programs:
        statics[program] = prepare(program, out_dir)
    print("Instrumented %d programs" % len(args.programs))

    counts_path = os.path.join(out_dir, "counts.csv")
    if not os.path.isfile(counts_path):
        write_csv(counts_path, [count(p, v, out_dir) for p in args.programs for v in ("noie", "full")])
    counts = read_csv(counts_path)
    print("Counted trace elements")

    measurements_path = os.path.join(out_dir, "measurements.csv")
    done = {(m["program"], m["variant"], m["runtime"], int(m["fork"]))
            for m in (read_csv(measurements_path) if os.path.isfile(measurements_path) else [])}
    tasks = []
    for fork in range(args.forks):
        forks = [(fork, p, v, r) for p in args.programs for v, r in CONFIGS]
        random.Random(fork).shuffle(forks)
        tasks += [t for t in forks if (t[1], t[2], t[3] or "", t[0]) not in done]
    for number, (fork, program, variant, runtime) in enumerate(tasks, 1):
        row = measure(program, variant, runtime, fork, out_dir, args)
        append_csv(measurements_path, MEASUREMENT_FIELDS, row)
        print("  [%d/%d] fork %d %s %s %s: %.2f ms" % (number, len(tasks), fork, program, variant, runtime or "",
                                                      row["median_ms"]))

    rows = overhead_rows(args.programs, read_csv(measurements_path), counts, statics)
    write_csv(os.path.join(out_dir, "overhead.csv"), rows)
    plots.plot_overhead(rows[:-1], os.path.join(out_dir, "overhead"))


if __name__ == "__main__":
    main()
