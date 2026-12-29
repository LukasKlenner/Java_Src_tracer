"""Runs commands of the Java tool (collect, prove), several at a time if wanted, and stops them on Ctrl+C."""

import hashlib
import json
import os
import signal
import subprocess
import sys
import threading
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from datetime import datetime

from common import PROJECT_ROOT

CLI = os.path.join(PROJECT_ROOT, "build", "install", "java-src-tracer", "bin",
                   "java-src-tracer.bat" if os.name == "nt" else "java-src-tracer")

_running = set()  # processes of commands that have not ended
_lock = threading.Lock()
_stopping = threading.Event()


class CommandFailed(Exception):
    pass


class Interrupted(Exception):
    """The command was stopped by Ctrl+C."""


# ---- commands ----

def collect(sources, output, start_inputs, duration, jazzer_timeout, max_len, seed, fuzz_harness="assert"):
    """Fuzzes the program (fuzz_harness: assert or plain) and writes jazzer.csv, inputs.csv, paths.csv and traces/ to
    `output`."""
    run_command(output, ["collect", sources, "-o", output, "--corpus", start_inputs, "--duration", str(duration),
                         "--jazzer-timeout", str(jazzer_timeout), "--max-len", str(max_len), "--seed", str(seed),
                         "--fuzz-harness", fuzz_harness])


def prove(sources, output, key_timeout, key_memory, proof_mode=None):
    """Verifies the paths in `output` (written by collect) that have no result yet; writes proofs.csv."""
    arguments = ["prove", sources, "-o", output, "--key-timeout", str(key_timeout), "--key-memory", key_memory]
    if proof_mode:
        arguments += ["--proof-mode", proof_mode]
    run_command(output, arguments)


def run_command(output, arguments):
    """Appends the command's output to tool.log in `output`. The commands limit their own run time."""
    os.makedirs(output, exist_ok=True)
    log_path = os.path.join(output, "tool.log")
    with open(log_path, "a", encoding="utf-8") as log:
        log.write("> %s\n" % " ".join(arguments))
        log.flush()
        process = start_process([CLI] + arguments, log)
        process.wait()
        with _lock:
            _running.discard(process)
    if _stopping.is_set():
        raise Interrupted()
    if process.returncode != 0:
        raise CommandFailed("%s failed (exit code %d), see %s" % (arguments[0], process.returncode, log_path))


def start_process(command, log):
    # its own process group, so Ctrl+C only reaches this script, which then stops the command (stop_all)
    if os.name == "nt":
        group = {"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP}
    else:
        group = {"start_new_session": True}
    with _lock:
        if _stopping.is_set():
            raise Interrupted()
        process = subprocess.Popen(command, cwd=PROJECT_ROOT, stdout=log, stderr=subprocess.STDOUT, **group)
        _running.add(process)
    return process


def stop_all():
    """Kills the running commands and the processes they started (Jazzer, KeY, z3)."""
    with _lock:
        _stopping.set()
        processes = list(_running)
    for process in processes:
        if os.name == "nt":
            subprocess.run(["taskkill", "/T", "/F", "/PID", str(process.pid)], capture_output=True)
        else:
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass


def run_parallel(function, items, jobs):
    """Calls function(item) for every item on `jobs` threads. On Ctrl+C, stops the running commands and exits."""
    pool = ThreadPoolExecutor(max_workers=jobs)
    pending = {pool.submit(function, item) for item in items}
    try:
        while pending:
            # with a timeout, because Windows only handles Ctrl+C between two waits
            finished, pending = wait(pending, timeout=1, return_when=FIRST_COMPLETED)
            for future in finished:
                future.result()  # raises unexpected errors
    except BaseException as error:
        pool.shutdown(wait=False, cancel_futures=True)
        stop_all()
        pool.shutdown(wait=True)
        if isinstance(error, KeyboardInterrupt):
            sys.exit("Interrupted. Run the same command again to continue.")
        raise
    pool.shutdown()


# ---- configuration ----

def check_installed():
    sys.stdout.reconfigure(line_buffering=True)  # progress shows up in a log file at once
    if not os.path.isfile(CLI):
        sys.exit("CLI not found: %s\nRun: gradlew installDist :runtime:jar" % CLI)


def output_of(command):
    try:
        result = subprocess.run(command, cwd=PROJECT_ROOT, capture_output=True, text=True)
    except OSError:
        return "not found"
    return (result.stdout + result.stderr).strip()


def file_hashes(directory):
    """Name and hash of the files in tools/<directory>, which are not under version control."""
    path = os.path.join(PROJECT_ROOT, "tools", directory)
    hashes = {}
    for name in sorted(os.listdir(path)):
        file = os.path.join(path, name)
        if os.path.isfile(file):
            with open(file, "rb") as f:
                hashes[name] = hashlib.sha256(f.read()).hexdigest()[:16]
    return hashes


def versions():
    java_home = os.environ.get("JAVA_HOME")  # preferred by the CLI's start script
    java = os.path.join(java_home, "bin", "java") if java_home else "java"
    return {
        "git_commit": output_of(["git", "rev-parse", "HEAD"]),
        "git_uncommitted_changes": output_of(["git", "status", "--porcelain"]) != "",
        "java": output_of([java, "-version"]).split("\n")[0],
        "z3": output_of(["z3", "--version"]),
        "key": file_hashes("key"),
        "jazzer": file_hashes("jazzer"),
    }


def record_config(path, parameters, session, defaults=None):
    """Writes the parameters and versions to the JSON file and appends the session. If the file exists, the
    parameters must be the same as before, because the results are continued. `defaults`: values of parameters that
    were added later, for files written before."""
    config = {"parameters": parameters, "sessions": []}
    if os.path.isfile(path):
        with open(path, encoding="utf-8") as f:
            config = json.load(f)
        config["parameters"] = {**(defaults or {}), **config["parameters"]}
        if config["parameters"] != parameters:
            sys.exit("%s was started with other parameters:\n  before: %s\n  now:    %s" % (
                path, config["parameters"], parameters))
    config["sessions"].append({"started": datetime.now().isoformat(timespec="seconds"), **session,
                               "versions": versions()})
    with open(path, "w", encoding="utf-8") as f:
        json.dump(config, f, indent=2)
