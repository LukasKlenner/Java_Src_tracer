"""Plots of the evaluation, as static images for the thesis:
  path_classes.png  share of paths flagged as faulty by crashes, by asserts, only by KeY (analyze_mutation_eval.py)
  multi_trace.png   speedup of one proof over all traces against one proof per trace (analyze_mutation_eval.py)
  scaling.png       proof time over trace length (run_scaling.py)
"""

import matplotlib

matplotlib.use("Agg")

import matplotlib.pyplot as plt
from matplotlib.patches import Patch
from matplotlib.ticker import FuncFormatter, LogLocator, MaxNLocator, NullLocator, PercentFormatter

from results import ASSERT, CRASH, KEY_ONLY, NO_FAULT

# categorical colors in fixed order; the first three are distinguishable in every combination
BLUE, ORANGE, AQUA = "#257de0", "#f47230", "#00b894"
SERIES_MARKERS = ["o", "s", "D"]
SURFACE = "#ffffff"
TEXT = "#191919"
TEXT_SECONDARY = "#666666"
GRID = "#e4e4e4"
NEUTRAL = "#cfcfcf"

CLASS_STYLES = [  # in stacking order
    (CRASH, "Crash", BLUE),
    (ASSERT, "Additionally asserts", AQUA),
    (KEY_ONLY, "Only KeY", ORANGE),
    (NO_FAULT, "No fault found", NEUTRAL),
]


def style_axes(ax, grid_axis):
    for side in ("top", "right", "left"):
        ax.spines[side].set_visible(False)
    ax.spines["bottom"].set_color(NEUTRAL)
    ax.tick_params(colors=TEXT_SECONDARY, length=0)
    ax.grid(True, axis=grid_axis, color=GRID, linewidth=0.8)
    ax.set_axisbelow(True)


def use_log_axis(axis):
    axis.set_major_locator(LogLocator(subs=(1, 2, 5)))
    axis.set_major_formatter(FuncFormatter(lambda value, _: "%g" % value))
    axis.set_minor_locator(NullLocator())


def save(fig, path):
    fig.savefig(path, dpi=200, facecolor=SURFACE)
    plt.close(fig)
    print("Saved " + path)


# ---- path classes ----

def path_class_bars(benchmarks):
    """(label, paths) per bar: the original, the mutants and the mutants labelled equivalent of every program."""
    bars = []
    for benchmark in benchmarks:
        groups = [("original", benchmark.original), ("mutants", benchmark.faulty_mutants),
                  ("equivalent mutants", benchmark.equivalent_mutants)]
        for group, versions in groups:
            paths = [p for v in versions for p in v.paths]
            if paths:
                bars.append((benchmark.name, "%s (n = %d)" % (group, len(paths)), paths))
    return bars


def plot_path_classes(benchmarks, path):
    bars = path_class_bars(benchmarks)
    fig, ax = plt.subplots(figsize=(8, 1.4 + 0.34 * len(bars)), layout="constrained")
    y = 0
    positions, labels = [], []
    previous_program = None
    for program, group, paths in bars:
        if previous_program not in (None, program):
            y += 0.6  # gap between programs
        previous_program = program
        draw_class_bar(ax, y, paths)
        positions.append(y)
        labels.append("%s  %s" % (program, group))
        y += 1

    ax.set_yticks(positions, labels)
    ax.invert_yaxis()
    ax.set_xlim(0, 1)
    ax.xaxis.set_major_formatter(PercentFormatter(1))
    ax.set_xlabel("Share of the n distinct paths", color=TEXT_SECONDARY)
    style_axes(ax, "x")
    ax.tick_params(axis="y", colors=TEXT)

    handles = [Patch(facecolor=color, label=name) for _, name, color in CLASS_STYLES]
    handles.append(Patch(facecolor=SURFACE, edgecolor=TEXT_SECONDARY, hatch="////", label="No KeY result"))
    fig.legend(handles=handles, loc="outside upper left", ncols=5, frameon=False, fontsize=8, labelcolor=TEXT)
    save(fig, path)


def draw_class_bar(ax, y, paths):
    left = 0
    for fault_class, _, color in CLASS_STYLES:
        for has_result in (True, False):
            count = 0
            for p in paths:
                if p.fault_class == fault_class and p.key_has_result == has_result:
                    count += 1
            if count == 0:
                continue
            width = count / len(paths)
            ax.barh(y, width, left=left, height=0.72, color=color, edgecolor=SURFACE, linewidth=1.5,
                    hatch=None if has_result else "////")
            if width >= 0.05:
                ax.text(left + width / 2, y, str(count), ha="center", va="center", fontsize=8, color=TEXT,
                        bbox={"facecolor": SURFACE, "edgecolor": "none", "pad": 1.2, "alpha": 0.85})
            left += width


# ---- multi-trace ----

def plot_multi_trace(rows, path):
    """Per version with the same verdict (closed or open) in both modes; above 1, the multi-trace proof is faster."""
    comparable = []
    for r in rows:
        if r["per_trace_verdict"] == r["multi_trace_verdict"] != "no_result":
            comparable.append(r)
    if not comparable:
        print("No multi-trace plot: no version with the same verdict in both modes")
        return

    quantities = [("wall_s", "Total time"), ("automode_s", "Without start-up of KeY"),
                  ("strategy_s", "Without start-up of KeY and z3")]
    fig, axes = plt.subplots(len(quantities), 2, figsize=(8, 8.5), sharey=True, sharex="col", layout="constrained")
    for (quantity, title), (ax_paths, ax_prefix) in zip(quantities, axes):
        draw_speedups(ax_paths, comparable, "paths", quantity)
        draw_speedups(ax_prefix, comparable, "shared_prefix", quantity)
        ax_paths.set_title(title, loc="left", fontsize=10, color=TEXT)
        ax_paths.set_ylabel("Per-trace / multi-trace time", color=TEXT_SECONDARY)
    axes[0][0].set_yscale("log")
    use_log_axis(axes[0][0].yaxis)
    axes[-1][0].set_xlabel("Number of paths", color=TEXT_SECONDARY)
    axes[-1][0].xaxis.set_major_locator(MaxNLocator(integer=True))
    axes[-1][1].set_xlabel("Trace elements shared as common prefixes", color=TEXT_SECONDARY)
    axes[-1][1].xaxis.set_major_formatter(PercentFormatter(1))
    handles, labels = axes[0][0].get_legend_handles_labels()
    fig.legend(handles, labels, loc="outside upper left", ncols=2, frameon=False, fontsize=8, labelcolor=TEXT)
    save(fig, path)


def draw_speedups(ax, rows, x, quantity):
    for result, name, color, marker in (("closed", "No bug: all proofs", BLUE, "o"),
                                        ("open", "Bug: until the first open proof", ORANGE, "s")):
        positions, ratios = [], []
        for r in rows:
            per_trace, multi_trace = r["per_trace_" + quantity], r["multi_trace_" + quantity]
            # the auto-mode time is unknown if a proof before the first open one timed out
            if r["multi_trace_verdict"] == result and per_trace is not None and multi_trace:
                positions.append(r[x])
                ratios.append(per_trace / multi_trace)
        ax.scatter(positions, ratios, s=36, color=color, marker=marker, edgecolor=SURFACE,
                   linewidth=0.8, label=name)
    ax.axhline(1, color=TEXT_SECONDARY, linewidth=1)
    style_axes(ax, "both")


# ---- scaling ----

def plot_scaling(rows, path):
    """rows: the proofs of scaling.csv."""
    programs = sorted({r["program"] for r in rows})
    panels = [("strategy_s", "Auto mode without z3 (s)"), ("z3_s", "z3 (s)"), ("nodes", "Proof nodes")]
    fig, axes = plt.subplots(1, len(panels), figsize=(11, 4), sharex=True, layout="constrained")
    for ax, (quantity, title) in zip(axes, panels):
        for program, color, marker in zip(programs, (BLUE, ORANGE, AQUA), SERIES_MARKERS):
            finished = [r for r in rows if r["program"] == program and r["strategy_s"] is not None]
            ax.scatter([r["trace_length"] for r in finished], [r[quantity] for r in finished], s=28, color=color,
                       marker=marker, edgecolor=SURFACE, linewidth=0.6, label=program, clip_on=False)
        ax.set_title(title, loc="left", fontsize=10, color=TEXT)
        ax.set_xlabel("Trace length (elements)", color=TEXT_SECONDARY)
        ax.set_xscale("log")
        use_log_axis(ax.xaxis)
        if quantity == "z3_s":
            ax.set_ylim(bottom=0)  # linear, because many proofs do not need z3
        else:
            ax.set_yscale("log")
            use_log_axis(ax.yaxis)
        style_axes(ax, "both")
    draw_timeouts(axes[0], rows, programs)
    handles, labels = axes[0].get_legend_handles_labels()
    fig.legend(handles, labels, loc="outside upper left", ncols=5, frameon=False, fontsize=8, labelcolor=TEXT)
    save(fig, path)


def draw_timeouts(ax, rows, programs):
    """Proofs stopped by the timeout, as hollow triangles at their total time (their auto-mode time is unknown)."""
    for program, color in zip(programs, (BLUE, ORANGE, AQUA)):
        timeouts = [r for r in rows if r["program"] == program and r["status"] == "key_timeout"]
        if timeouts:
            ax.scatter([r["trace_length"] for r in timeouts], [r["wall_s"] for r in timeouts], s=40, marker="^",
                       facecolor="none", edgecolor=color, linewidth=1.4, label=program + ": timeout (total time)")
