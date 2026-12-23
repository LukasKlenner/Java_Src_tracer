"""
Import mutants from MutantBench (https://github.com/MutantBench/MutantBench) instead of generating them with Major.

A MutantBench benchmark (evaluation/benchmarks/mutantBench/MB<Program>/) has the same three files as any other
benchmark (see generate_mutants.py), but <Name>Impl.java holds the code of MutantBench's programs/<Program>.java
verbatim, plus the JML contract (and possibly a changed class declaration or header). MutantBench stores each mutant as
a diff against programs/<Program>.java in mutantbench/dataset.ttl, with a label whether it is equivalent. The importer
applies each diff to the MutantBench program and carries the changed lines over to <Name>Impl.java by matching its
lines with the program's lines; the lines a mutant changes must therefore be unchanged in <Name>Impl.java.
A benchmark that covers a single method of a large program is listed in METHODS; only the mutants of that method are
imported.

Some diffs of MutantBench are off by a line or two (e.g. part of Triangle.java); those are applied where the removed
lines occur closest to the given position (at most --max-shift lines away).

Writes the same layout as generate_mutants.py (new evaluation/mutation-out/mutation_<timestamp>/<Name>/, or --run):
  original/      unmutated benchmark
  mutants/<id>/  mutated <Name>Impl.java next to copies of both harnesses (status valid)
  invalid/<id>/  mutants that do not compile, with javac.log
  mutants.csv    id,operator,method,line,offset,transformation,status,duplicate_of,equivalent,mb_id,citation,mb_shift
                 status: valid | duplicate | label_conflict | not_applicable | invalid
                 equivalent: MutantBench's label (true | false | conflict)
Duplicates are mutants with the same mutated source; if their labels disagree, all of them get label_conflict. So does
a mutant that MutantBench itself labels both equivalent and not (equivalent column: conflict).

Usage:
  python import_mutantbench.py MBTriangle MBQuickSort
"""

import argparse
import csv
import difflib
import os
import re
import sys
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor

from common import (MUTANTBENCH_DIR, MUTATION_OUT, PROJECT_ROOT, assert_harness_file, benchmark_files, harness_file,
                    impl_file, new_run_dir, read_text, write_text)
from generate_mutants import check_harnesses_compile, default_javac, javac_errors

DEFAULT_MUTANTBENCH = os.path.normpath(os.path.join(PROJECT_ROOT, "..", "..", "MutantBench"))
BENCHMARK_PREFIX = "MB"

# benchmarks of a single method: MutantBench program and the line that starts the method
METHODS = {
    "MBLastIndexOf": ("ArrayUtils.java",
                      "public static int lastIndexOf(int[] array, int valueToFind, int startIndex) {"),
    "MBSubarray": ("ArrayUtils.java",
                   "public static int[] subarray(int[] array, int startIndexInclusive, int endIndexExclusive) {"),
    "MBGcd": ("MathUtils.java", "public static int gcd(int u, int v) {"),
}

MUTANTS_CSV_FIELDS = ["id", "operator", "method", "line", "offset", "transformation", "status", "duplicate_of",
                      "equivalent", "mb_id", "citation", "mb_shift"]

METHOD_DECL = re.compile(r"^\s*(?:(?:public|private|protected|static|final|synchronized)\s+)*"
                         r"[\w<>\[\], .]+\s+(\w+)\s*\([^;]*$")


# ---- dataset.ttl ----

TURTLE_ESCAPES = {"t": "\t", "b": "\b", "n": "\n", "r": "\r", "f": "\f", '"': '"', "'": "'", "\\": "\\"}


def turtle_unescape(text):
    return re.sub(r"\\(u[0-9A-Fa-f]{4}|U[0-9A-Fa-f]{8}|.)",
                  lambda m: chr(int(m.group(1)[1:], 16)) if m.group(1)[0] in "uU" and len(m.group(1)) > 1
                  else TURTLE_ESCAPES.get(m.group(1), m.group(0)), text)


def load_dataset(mutantbench_dir):
    """Mutants of dataset.ttl as dicts: mb_id, program, diff, equivalent, operator, citations."""
    path = os.path.join(mutantbench_dir, "mutantbench", "dataset.ttl")
    if not os.path.isfile(path):
        sys.exit("MutantBench dataset not found: " + path)
    mutants = []
    for block in re.split(r"\n(?=<mb:mutant#)", read_text(path).replace("\r\n", "\n")):
        head = re.match(r"<mb:mutant#(\w+)> a mb:Mutant", block)
        if not head:
            continue
        # a mutant's statement ends with " ." at the end of a line; the last one in the file is followed by the
        # dataset's metadata (operators, papers, programs), which must not be read as part of it
        end = re.search(r" \.\n", block)
        block = block[:end.end()] if end else block
        program = re.search(r"mb:program <mb:program#([^>]+)>", block)
        diff = re.search(r'mb:difference """(.*?)"""', block, re.S)
        labels = re.search(r'mb:equivalence ((?:"\w+"\^\^schema:boolean\s*,?\s*)+);', block)
        operator = re.search(r"mb:operator <mb:operator#(\w+)>", block)
        if not (program and diff and labels):
            continue
        # a few mutants carry both labels ("false", "true"); they count as label conflicts
        values = set(re.findall(r'"(\w+)"', labels.group(1)))
        mutants.append({
            "mb_id": head.group(1),
            "program": program.group(1),
            "diff": turtle_unescape(diff.group(1)),
            "equivalent": values.pop() if len(values) == 1 else "conflict",
            "operator": operator.group(1) if operator else "",
            "citations": re.findall(r"<mb:paper#(\w+)>", block),
        })
    return mutants


# ---- applying a diff ----

class NotApplicable(Exception):
    pass


def parse_hunks(diff):
    """Hunks of a unified diff as (start, removed lines, added lines); start is the 0-based index of the first removed
    line, or the index the added lines are inserted at."""
    hunks = []
    for m in re.finditer(r"^@@ -(\d+)(?:,(\d+))? \+\d+(?:,\d+)? @@[^\n]*\n((?:[-+ \\][^\n]*(?:\n|$))*)", diff, re.M):
        start, count = int(m.group(1)), 1 if m.group(2) is None else int(m.group(2))
        body = [l for l in m.group(3).split("\n") if l and not l.startswith("\\")]
        old = [l[1:] for l in body if l[0] in "- "]
        new = [l[1:] for l in body if l[0] in "+ "]
        hunks.append((start if count == 0 else start - 1, old, new))
    return hunks


def locate(lines, start, old, max_shift):
    """Index where `old` occurs in `lines` closest to `start` (at most max_shift away), as (index, shift), or None."""
    for shift in sorted(range(-max_shift, max_shift + 1), key=abs):
        i = start + shift
        if 0 <= i and i + len(old) <= len(lines) and [l.rstrip() for l in lines[i:i + len(old)]] == \
                [l.rstrip() for l in old]:
            return i, shift
    return None


class LineMap:
    """Maps line indexes of the MutantBench program to the equal lines of <Name>Impl.java."""

    def __init__(self, program_lines, impl_lines, begin, end):
        """Only the program lines begin..end-1 are mapped."""
        matcher = difflib.SequenceMatcher(None, [l.strip() for l in program_lines[begin:end]],
                                          [l.strip() for l in impl_lines], autojunk=False)
        self.map = {}
        for a, b, size in matcher.get_matching_blocks():
            for k in range(size):
                self.map[begin + a + k] = b + k

    def region(self, start, length):
        """Impl index range for the program lines start..start+length-1, if all are mapped and contiguous."""
        if length == 0:  # insertion: after the line before start
            return (self.map[start - 1] + 1, 0) if start == 0 or start - 1 in self.map else None
        targets = [self.map.get(i) for i in range(start, start + length)]
        if None in targets or targets != list(range(targets[0], targets[0] + length)):
            return None
        return targets[0], length


def apply_mutant(diff, program_lines, impl_lines, line_map, max_shift):
    """The mutated impl lines, the first changed impl line (1-based), the largest line shift and a description.
    Raises NotApplicable."""
    edits = []  # (first impl line, number of replaced lines, new lines, old lines)
    largest_shift = 0
    for start, old, new in parse_hunks(diff):
        found = locate(program_lines, start, old, max_shift) if old else (start, 0)
        if found is None:
            raise NotApplicable("removed lines not found in the MutantBench program")
        index, shift = found
        largest_shift = max(largest_shift, abs(shift))
        region = line_map.region(index, len(old))
        if region is None:
            raise NotApplicable("changed lines differ in the impl file")
        edits.append((region[0], region[1], new, old))
    if not edits:
        raise NotApplicable("empty diff")

    edits.sort()
    mutated = list(impl_lines)
    for begin, length, new, _ in reversed(edits):  # from the end, so the earlier positions stay valid
        mutated[begin:begin + length] = new
    description = " / ".join(describe(old, new) for _, _, new, old in edits)
    return mutated, edits[0][0] + 1, largest_shift, description


def describe(old, new):
    old_text = " ".join(l.strip() for l in old)
    new_text = " ".join(l.strip() for l in new)
    if not new:
        return "delete: " + old_text
    if not old:
        return "insert: " + new_text
    return "%s |==> %s" % (old_text, new_text)


def method_range(program_lines, declaration):
    """Line range (begin, end) of the method starting with the line `declaration`."""
    begins = [i for i, l in enumerate(program_lines) if l.strip() == declaration]
    if len(begins) != 1:
        sys.exit("%d methods start with: %s" % (len(begins), declaration))
    begin = begins[0]
    line = program_lines[begin]
    closing = line[:len(line) - len(line.lstrip())] + "}"
    return begin, next(i for i in range(begin, len(program_lines)) if program_lines[i].rstrip() == closing) + 1


def enclosing_method(lines, index):
    for i in range(min(index, len(lines) - 1), -1, -1):
        m = METHOD_DECL.match(lines[i])
        if m and m.group(1) not in ("if", "for", "while", "switch", "catch", "return", "new"):
            return m.group(1)
    return ""


# ---- main ----

def program_of(name, override):
    if override:
        return override
    if name in METHODS:
        return METHODS[name][0]
    if not name.startswith(BENCHMARK_PREFIX):
        sys.exit("%s: name a MutantBench benchmark %s<Program> or pass --program" % (name, BENCHMARK_PREFIX))
    return name[len(BENCHMARK_PREFIX):] + ".java"


def load_program(name, program, mutantbench_dir):
    """Lines of the MutantBench program and the line range (begin, end) the benchmark covers."""
    path = os.path.join(mutantbench_dir, "programs", program)
    if not os.path.isfile(path):
        sys.exit("MutantBench program not found: " + path)
    lines = read_text(path).replace("\r\n", "\n").split("\n")
    if name in METHODS:
        begin, end = method_range(lines, METHODS[name][1])
        return lines, begin, end
    return lines, 0, len(lines)


def changes_range(entry, begin, end):
    return any(begin <= start < end for start, _, _ in parse_hunks(entry["diff"]))


def create_mutants(entries, program_lines, impl_text, line_map, max_shift):
    """One dict per entry of the dataset with the columns of mutants.csv and, if the diff could be applied, the mutated
    source as "text". The status is only set for mutants that are not applicable."""
    newline = "\r\n" if "\r\n" in impl_text else "\n"
    impl_lines = impl_text.replace("\r\n", "\n").split("\n")
    mutants = []
    for number, entry in enumerate(entries, 1):
        mutant = dict.fromkeys(MUTANTS_CSV_FIELDS, "")
        mutant.update(id=str(number), operator=entry["operator"], equivalent=entry["equivalent"],
                      mb_id=entry["mb_id"], citation=" ".join(entry["citations"]))
        mutants.append(mutant)
        try:
            mutated, line, shift, description = apply_mutant(entry["diff"], program_lines, impl_lines, line_map,
                                                             max_shift)
        except NotApplicable as error:
            mutant["status"] = "not_applicable"
            mutant["transformation"] = "%s: %s" % (error, entry["diff"].strip().replace("\n", " \\n "))
            continue
        mutant.update(line=str(line), mb_shift=str(shift), transformation=description,
                      method=enclosing_method(mutated, line - 1))
        text = newline.join(mutated)
        if text == impl_text:
            mutant["status"] = "not_applicable"
            mutant["transformation"] = "no change: " + description
        else:
            mutant["text"] = text
    return mutants


def mark_duplicates(mutants):
    """Sets the status of mutants with the same source. Returns the remaining ones, which still have no status."""
    by_text = defaultdict(list)
    for mutant in mutants:
        if "text" in mutant:
            by_text[mutant["text"]].append(mutant)

    remaining = []
    for group in by_text.values():
        labels = {m["equivalent"] for m in group}
        if len(labels) > 1 or "conflict" in labels:
            for mutant in group:
                mutant["status"] = "label_conflict"
            continue
        remaining.append(group[0])
        for mutant in group[1:]:
            mutant["status"] = "duplicate"
            mutant["duplicate_of"] = group[0]["id"]
    return remaining


def write_mutant(name, mutant, errors, sources, out_dir):
    """Writes the mutant to mutants/ or, if javac reported errors, to invalid/, and sets its status."""
    mutant["status"] = "invalid" if errors else "valid"
    directory = os.path.join(out_dir, "invalid" if errors else "mutants", mutant["id"])
    os.makedirs(directory)
    write_text(os.path.join(directory, impl_file(name)), mutant["text"])
    if errors:
        write_text(os.path.join(directory, "javac.log"), errors)
        return
    # unchanged harnesses next to the mutant, so every mutant directory is self-contained
    for harness in (harness_file(name), assert_harness_file(name)):
        write_text(os.path.join(directory, harness), sources[harness])


def import_benchmark(name, program, dataset, run_dir, args):
    sources = {}
    for file_name in benchmark_files(name):
        sources[file_name] = read_text(os.path.join(MUTANTBENCH_DIR, name, file_name))
    check_harnesses_compile(name, sources, args.javac)
    impl_text = sources[impl_file(name)]

    program_lines, begin, end = load_program(name, program, args.mutantbench)
    line_map = LineMap(program_lines, impl_text.replace("\r\n", "\n").split("\n"), begin, end)
    entries = [e for e in dataset if e["program"] == program]
    if name in METHODS:
        entries = [e for e in entries if changes_range(e, begin, end)]
    if not entries:
        sys.exit("No mutants of %s in MutantBench" % program)

    out_dir = os.path.join(run_dir, name)
    if os.path.exists(out_dir):
        sys.exit("Output directory already exists: " + out_dir)
    os.makedirs(os.path.join(out_dir, "original"))
    for file_name, text in sources.items():
        write_text(os.path.join(out_dir, "original", file_name), text)

    mutants = create_mutants(entries, program_lines, impl_text, line_map, args.max_shift)
    candidates = mark_duplicates(mutants)

    def compile_errors(mutant):
        return javac_errors(args.javac, {impl_file(name): mutant["text"]})

    print("%s: compiling %d mutant(s) of %s ..." % (name, len(candidates), program))
    with ThreadPoolExecutor(max_workers=args.jobs) as pool:
        all_errors = list(pool.map(compile_errors, candidates))
    for mutant, errors in zip(candidates, all_errors):
        write_mutant(name, mutant, errors, sources, out_dir)

    with open(os.path.join(out_dir, "mutants.csv"), "w", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=MUTANTS_CSV_FIELDS, extrasaction="ignore")
        writer.writeheader()
        writer.writerows(mutants)
    print_counts(name, mutants, out_dir)


def print_counts(name, mutants, out_dir):
    counts = Counter(m["status"] for m in mutants)
    print("%s: %d MutantBench mutants -> %s" % (
        name, len(mutants), ", ".join("%s: %d" % item for item in sorted(counts.items()))))
    equivalent = 0
    shifted = 0
    for mutant in mutants:
        if mutant["status"] == "valid":
            equivalent += mutant["equivalent"] == "true"
            shifted += mutant["mb_shift"] != "0"
    print("  valid: %d labelled equivalent, %d not; %d applied with a shifted line number" % (
        equivalent, counts["valid"] - equivalent, shifted))
    print("  Output in " + out_dir)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("benchmarks", nargs="+", help="Benchmark names (subdirectories of evaluation/benchmarks/mutantBench)")
    parser.add_argument("--mutantbench", default=DEFAULT_MUTANTBENCH,
                        help="MutantBench checkout (default: %s)" % DEFAULT_MUTANTBENCH)
    parser.add_argument("--program", help="MutantBench program file (default: the benchmark name without '%s', "
                                          "plus .java); only with a single benchmark" % BENCHMARK_PREFIX)
    parser.add_argument("--run", help="Existing directory in mutation-out to add the benchmarks to (default: new)")
    parser.add_argument("--max-shift", type=int, default=3,
                        help="Largest line offset at which a diff's removed lines are searched (default: 3)")
    parser.add_argument("--javac", default=default_javac(),
                        help="javac executable for the compile checks (default: $JAVA_HOME/bin/javac or javac)")
    parser.add_argument("--jobs", type=int, default=4, help="Parallel javac processes (default: 4)")
    args = parser.parse_args()

    if args.program and len(args.benchmarks) > 1:
        sys.exit("--program needs a single benchmark")
    for name in args.benchmarks:
        for f in benchmark_files(name):
            if not os.path.isfile(os.path.join(MUTANTBENCH_DIR, name, f)):
                sys.exit("Missing benchmark file: " + os.path.join(MUTANTBENCH_DIR, name, f))

    dataset = load_dataset(args.mutantbench)
    if args.run:
        run_dir = args.run if os.path.isdir(args.run) else os.path.join(MUTATION_OUT, args.run)
        if not os.path.isdir(run_dir):
            sys.exit("Run directory not found: " + args.run)
    else:
        run_dir = new_run_dir()
    print("Writing mutants to " + run_dir)
    for name in args.benchmarks:
        import_benchmark(name, program_of(name, args.program), dataset, run_dir, args)


if __name__ == "__main__":
    main()
