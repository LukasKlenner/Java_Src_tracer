"""Loads the files written by run_mutation_eval.py. The columns are described in CollectCommand.java and
ProveCommand.java."""

import os
from dataclasses import dataclass

from common import ORIGINAL, read_csv, version_dir

NO_RESULT = ("step_limit", "key_timeout", "key_error")  # proofs that are neither closed nor open
# paths whose run ends with a resource error (stack overflow, out of memory): prove does not retrace them, because KeY's
# model of Java has no such limits
NOT_RETRACED = "not_retraced"

# classes of a path by what flags it as faulty, in the order they are checked
CRASH = "crash"  # an input of the path crashes without asserts
ASSERT = "assert"  # an input of the path only fails with asserts
KEY_ONLY = "key_only"  # no input fails, but KeY's proof stays open
NO_FAULT = "no_fault"


@dataclass
class Input:
    name: str
    bytes_hex: str
    outcome: str  # ok, timeout or an exception class
    outcome_asserts: str
    path: str  # path id, or why the input has none
    found_s: float  # since the start of Jazzer; 0 for the start inputs


@dataclass
class Proof:
    status: str  # closed, open, one of NO_RESULT or NOT_RETRACED
    nodes: int | None
    wall_s: float
    automode_s: float | None  # includes z3_s
    z3_s: float
    z3_answer: str
    trace_length: int  # of all traces of the proof
    prefix_tree_nodes: int
    reused: bool = False  # per-trace result copied from another run (--reuse-proofs); its times are from there

    @property
    def strategy_s(self):
        """Auto-mode time without z3. None if the timeout stopped the proof."""
        return None if self.automode_s is None else self.automode_s - self.z3_s

    @property
    def has_result(self):
        return self.status not in NO_RESULT and self.status != NOT_RETRACED


@dataclass
class Path:
    id: str
    trace_length: int
    inputs: list[Input]
    proof: Proof | None  # the per-trace proof

    @property
    def retraced(self):
        """False if prove did not retrace the path (NOT_RETRACED) or has not run."""
        return self.proof is not None and self.proof.status != NOT_RETRACED

    @property
    def key_has_result(self):
        return self.proof is not None and self.proof.has_result

    @property
    def fault_class(self):
        if any(i.outcome != "ok" for i in self.inputs):
            return CRASH
        if any(i.outcome_asserts != "ok" for i in self.inputs):
            return ASSERT
        if self.proof is not None and self.proof.status == "open":
            return KEY_ONLY
        return NO_FAULT


@dataclass
class Version:
    """The original program or a mutant, after a complete evaluation."""
    program: str
    mutant: str
    equivalent: bool  # labelled equivalent; also true for the original
    operator: str
    line: str
    transformation: str
    jazzer_finding: str  # assert, an exception class, timeout, ... or ""
    jazzer_finding_s: float | None  # time of Jazzer's first finding
    inputs: list[Input]
    paths: list[Path]
    multi_proof: Proof | None

    @property
    def is_original(self):
        return self.mutant == ORIGINAL

    @property
    def found_by_crash(self):
        return any(i.outcome != "ok" for i in self.inputs)

    @property
    def found_by_asserts(self):
        return self.jazzer_finding != "" or any(i.outcome_asserts != "ok" for i in self.inputs)

    @property
    def found_by_key(self):
        """By a per-trace proof."""
        return any(p.proof is not None and p.proof.status == "open" for p in self.paths)

    def detection_s(self, oracle):
        """Time since the start of Jazzer when the oracle (crash, asserts or key) first finds a bug, None if never.
        For key, the time of the first input on a path with an open proof."""
        if oracle == "crash":
            times = [i.found_s for i in self.inputs if i.outcome != "ok"]
        elif oracle == "asserts":
            times = [i.found_s for i in self.inputs if i.outcome_asserts != "ok"]
            if self.jazzer_finding and self.jazzer_finding_s is not None:
                times.append(self.jazzer_finding_s)
        else:
            times = [i.found_s for p in self.paths if p.proof is not None and p.proof.status == "open"
                     for i in p.inputs]
        return min(times) if times else None

    def key_report_s(self):
        """Time since the start of Jazzer when the first open per-trace proof would finish if every path were proven as
        soon as its first input is found, one proof at a time in the order the paths are found (as PerTraceVerifier
        with one job). None if no proof is open or a proof before the first open one has no time."""
        busy_until = 0.0
        for path in sorted(self.paths, key=lambda p: min((i.found_s for i in p.inputs), default=0.0)):
            if not path.retraced:
                continue
            start = max(busy_until, min((i.found_s for i in path.inputs), default=0.0))
            busy_until = start + path.proof.wall_s
            if path.proof.status == "open":
                return busy_until
        return None


@dataclass
class Benchmark:
    name: str
    versions: list[Version]  # the evaluated ones, the original first
    mutants_not_run: int
    failed: list[str]  # mutants whose evaluation failed

    @property
    def original(self):
        return [v for v in self.versions if v.is_original]

    @property
    def faulty_mutants(self):
        """Mutants not labelled equivalent."""
        return [v for v in self.versions if not v.equivalent]

    @property
    def equivalent_mutants(self):
        return [v for v in self.versions if v.equivalent and not v.is_original]


# ---- loading ----

def seconds(milliseconds):
    return int(milliseconds) / 1000 if milliseconds else None


def load_proofs(directory):
    """(per-trace proofs by path, multi-trace proof or None)"""
    per_trace = {}
    multi_trace = None
    reused = {row["path"] for row in read_csv(os.path.join(directory, "reused_proofs.csv"))}
    for row in read_csv(os.path.join(directory, "proofs.csv")):  # a repeated proof replaces the earlier one
        proof = Proof(status=row["status"], nodes=int(row["nodes"]) if row["nodes"] else None,
                      wall_s=seconds(row["wall_ms"]), automode_s=seconds(row["automode_ms"]),
                      z3_s=seconds(row["z3_ms"]), z3_answer=row["z3_answer"],
                      trace_length=int(row["trace_length"]), prefix_tree_nodes=int(row["prefix_tree_nodes"]),
                      reused=row["mode"] == "per_trace" and row["path"] in reused)
        if row["mode"] == "multi_trace":
            multi_trace = proof
        else:
            per_trace[row["path"]] = proof
    return per_trace, multi_trace


def load_inputs(directory):
    inputs = []
    for row in read_csv(os.path.join(directory, "inputs.csv")):
        inputs.append(Input(row["input"], row["bytes_hex"], row["outcome"], row["outcome_asserts"], row["path"],
                            seconds(row["found_ms"]) or 0.0))
    return inputs


def load_paths(directory, inputs, proofs):
    paths = []
    for row in read_csv(os.path.join(directory, "paths.csv")):
        path_inputs = [i for i in inputs if i.path == row["path"]]
        paths.append(Path(row["path"], int(row["trace_length"]), path_inputs, proofs.get(row["path"])))
    return paths


def load_version(program, directory, mutant, mutant_row):
    """mutant_row: line of mutants.csv, None for the original."""
    inputs = load_inputs(directory)
    per_trace, multi_trace = load_proofs(directory)
    jazzer = read_csv(os.path.join(directory, "jazzer.csv"))
    row = mutant_row or {"equivalent": "true", "operator": "", "line": "", "transformation": ""}
    return Version(program=program, mutant=mutant, equivalent=row["equivalent"] == "true", operator=row["operator"],
                   line=row["line"], transformation=row["transformation"],
                   jazzer_finding=jazzer[0]["finding"] if jazzer else "",
                   jazzer_finding_s=seconds(jazzer[0]["finding_ms"]) if jazzer else None, inputs=inputs,
                   paths=load_paths(directory, inputs, per_trace), multi_proof=multi_trace)


def load_benchmark(run_dir, name):
    bench_dir = os.path.join(run_dir, name)
    status = {}
    for row in read_csv(os.path.join(bench_dir, "runs.csv")):  # a repeated evaluation replaces the earlier one
        status[row["mutant"]] = row["status"]

    mutant_rows = {ORIGINAL: None}
    for row in read_csv(os.path.join(bench_dir, "mutants.csv")):
        if row["status"] == "valid":
            mutant_rows[row["id"]] = row

    versions = []
    for mutant, row in mutant_rows.items():
        if status.get(mutant) == "ok":
            versions.append(load_version(name, version_dir(bench_dir, mutant), mutant, row))
    failed = [mutant for mutant in status if status[mutant] == "failed"]
    return Benchmark(name, versions, mutants_not_run=len(mutant_rows) - len(status), failed=failed)


# ---- traces ----

def shared_prefix(proof):
    """Share of the trace elements that a multi-trace proof saves by sharing the common beginnings."""
    return 1 - proof.prefix_tree_nodes / proof.trace_length
