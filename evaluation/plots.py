"""Plots of the evaluation, as static images for the thesis:
  path_classes      share of paths flagged as faulty by crashes, by asserts, only by KeY (analyze_mutation_eval.py)
  detection_time    killed mutants over the time of the fuzzing campaign per oracle (analyze_mutation_eval.py)
  multi_trace       time of one proof per trace against one proof over all traces (analyze_mutation_eval.py)
  multi_trace_overlap  share of trace elements shared and of proof nodes saved per program (analyze_mutation_eval.py)
  path_classes_by_harness  path classes of the non-equivalent mutants, fuzzed with and without asserts
                    (compare_fuzz_harness.py)
  scaling           proof time over trace length (run_scaling.py)
  overhead          run time and trace length with implicit exceptions relative to without (run_overhead.py)
Each is saved as .png and .pdf.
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
    (ASSERT, "Runtime", AQUA),
    (KEY_ONLY, "Only KeY", ORANGE),
    (NO_FAULT, "No bug", NEUTRAL),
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
    """path without extension"""
    for extension in (".png", ".pdf"):
        fig.savefig(path + extension, dpi=200, facecolor=SURFACE)
    plt.close(fig)
    print("Saved %s.png/.pdf" % path)


# ---- path classes ----

def path_class_bars(benchmarks):
    """(label, paths) per bar: the non-equivalent mutants of every program that has any, then the original programs
    and the mutants labelled equivalent of all programs together."""
    bars = []
    for benchmark in benchmarks:
        paths = [p for v in benchmark.faulty_mutants for p in v.paths]
        if paths:
            bars.append(("%s mutants" % display_name(benchmark.name), paths))
    for label, group in (("Original programs", "original"), ("Equivalent mutants", "equivalent_mutants")):
        paths = [p for b in benchmarks for v in getattr(b, group) for p in v.paths]
        if paths:
            bars.append((label, paths))
    return bars


def display_name(name):
    return name[2:] if name.startswith("MB") else name


def plot_path_classes(benchmarks, path):
    bars = path_class_bars(benchmarks)
    faulty = sum(1 for b in benchmarks if b.faulty_mutants)
    fig, ax = plt.subplots(figsize=(7, 1.3 + 0.38 * len(bars)), layout="constrained")
    positions, labels = [], []
    for index, (label, paths) in enumerate(bars):
        y = index + (0.6 if index >= faulty else 0)  # gap before the correct versions
        draw_class_bar(ax, y, paths)
        positions.append(y)
        labels.append("%s (n = %d)" % (label, len(paths)))

    ax.set_yticks(positions, labels)
    ax.invert_yaxis()
    ax.set_xlim(0, 1)
    ax.xaxis.set_major_formatter(PercentFormatter(1))
    ax.set_xlabel("Share of the n paths", color=TEXT_SECONDARY)
    style_axes(ax, "x")
    ax.tick_params(axis="y", colors=TEXT)

    handles = [Patch(facecolor=color, label=name) for _, name, color in CLASS_STYLES]
    handles.append(Patch(facecolor=SURFACE, edgecolor=TEXT_SECONDARY, hatch="////", label="No KeY result or not retraced"))
    fig.legend(handles=handles, loc="outside upper left", ncols=3, frameon=False, fontsize=8, labelcolor=TEXT)
    save(fig, path)


def plot_path_classes_by_harness(assert_benchmarks, plain_benchmarks, path):
    """Path classes of the non-equivalent mutants per program, one bar for each harness Jazzer fuzzed."""
    plain = {b.name: b for b in plain_benchmarks}
    groups = []
    for benchmark in assert_benchmarks:
        if benchmark.faulty_mutants and benchmark.name in plain:
            groups.append((display_name(benchmark.name), benchmark.faulty_mutants, plain[benchmark.name].faulty_mutants))
    groups.append(("All", [v for _, a, _ in groups for v in a], [v for _, _, p in groups for v in p]))

    fig, ax = plt.subplots(figsize=(7, 1.3 + 0.75 * len(groups)), layout="constrained")
    positions, labels = [], []
    for index, (name, assert_versions, plain_versions) in enumerate(groups):
        y = index * 2.1 + (0.5 if name == "All" else 0)  # gap before the total
        for offset, setting, versions in ((0, "with asserts", assert_versions), (0.8, "without", plain_versions)):
            paths = [p for v in versions for p in v.paths]
            draw_class_bar(ax, y + offset, paths)
            positions.append(y + offset)
            labels.append("%s, %s (n = %d)" % (name, setting, len(paths)) if offset == 0
                          else "%s (n = %d)" % (setting, len(paths)))

    ax.set_yticks(positions, labels)
    ax.invert_yaxis()
    ax.set_xlim(0, 1)
    ax.xaxis.set_major_formatter(PercentFormatter(1))
    ax.set_xlabel("Share of the n paths of the non-equivalent mutants", color=TEXT_SECONDARY)
    style_axes(ax, "x")
    ax.tick_params(axis="y", colors=TEXT)

    handles = [Patch(facecolor=color, label=name) for _, name, color in CLASS_STYLES]
    handles.append(Patch(facecolor=SURFACE, edgecolor=TEXT_SECONDARY, hatch="////", label="No KeY result or not retraced"))
    fig.legend(handles=handles, loc="outside upper left", ncols=3, frameon=False, fontsize=8, labelcolor=TEXT)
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
            if width >= 0.03:
                ax.text(left + width / 2, y, str(count), ha="center", va="center", fontsize=8, color=TEXT,
                        bbox={"facecolor": SURFACE, "edgecolor": "none", "pad": 1.2, "alpha": 0.85})
            left += width


# ---- detection time ----

ORACLES = [("crash", "Crash", BLUE, "-"), ("asserts", "Runtime", AQUA, "-"),
           ("key", "KeY: path found", ORANGE, ":"), ("key_report", "KeY: proof finished", ORANGE, "--")]


def plot_detection_time(benchmarks, path, duration_s=30, start_s=0.1):
    """Cumulative number of non-equivalent mutants killed by each oracle since the start of the fuzzing campaign, on a
    logarithmic time axis. The start inputs, found at 0 s, are drawn at start_s. For KeY, once when the first input of a
    path with an open proof is found and once when that proof finishes (Version.key_report_s)."""
    mutants = [v for b in benchmarks for v in b.faulty_mutants]
    if not mutants:
        print("No detection-time plot: no non-equivalent mutant")
        return
    fig, ax = plt.subplots(figsize=(6.5, 3.2), layout="constrained")
    for oracle, name, color, style in ORACLES:
        times = sorted(t for t in (v.key_report_s() if oracle == "key_report" else v.detection_s(oracle)
                                   for v in mutants) if t is not None)
        xs, ys = [start_s], [0]
        for count, t in enumerate(times, start=1):
            xs.append(max(t, start_s))
            ys.append(count)
        end_s = max([duration_s] + [v.key_report_s() or 0 for v in mutants])
        xs.append(end_s)
        ys.append(len(times))
        ax.step(xs, ys, where="post", color=color, linestyle=style, linewidth=2, label="%s (%d)" % (name, len(times)))
    ax.axhline(len(mutants), color=TEXT_SECONDARY, linewidth=1, linestyle=":")
    end_s = max([duration_s] + [v.key_report_s() or 0 for v in mutants])
    ax.text(end_s, len(mutants), "all %d mutants" % len(mutants), ha="right", va="bottom", fontsize=8,
            color=TEXT_SECONDARY)
    ax.axvline(duration_s, color=TEXT_SECONDARY, linewidth=1, linestyle=":")
    ax.text(duration_s, 1, " end of the\n campaign", ha="left", va="bottom", fontsize=8, color=TEXT_SECONDARY)
    ax.set_xscale("log")
    ax.set_xlim(start_s, end_s * 1.2)
    ticks = [start_s] + [t for t in (0.5, 1, 2, 5, 10, 20, 50, 100, 200, 500, 1000) if t < end_s]
    ax.set_xticks(ticks, ["Start\ninputs"] + ["%g" % t for t in ticks[1:]])
    ax.xaxis.set_minor_locator(NullLocator())
    ax.set_ylim(0, len(mutants) + 2)
    ax.yaxis.set_major_locator(MaxNLocator(integer=True))
    ax.set_xlabel("Time since the start of the fuzzing campaign (s)", color=TEXT_SECONDARY)
    ax.set_ylabel("Killed mutants", color=TEXT_SECONDARY)
    style_axes(ax, "both")
    fig.legend(loc="outside upper left", ncols=4, frameon=False, fontsize=8, labelcolor=TEXT)
    save(fig, path)


# ---- multi-trace ----

def plot_multi_trace(rows, path):
    """For the versions whose proofs are all closed in both modes: total time of both modes split into the start-up
    of KeY, the proof search and z3 (left), and the time of every version over its number of paths (right)."""
    closed = [r for r in rows if r["per_trace_verdict"] == r["multi_trace_verdict"] == "closed"
              and r["per_trace_automode_s"] is not None and r["multi_trace_automode_s"] is not None]
    if not closed:
        print("No multi-trace plot: no version whose proofs are closed in both modes")
        return

    fig, (ax_total, ax_paths) = plt.subplots(1, 2, figsize=(9, 3.6), width_ratios=(1, 1.6), layout="constrained")
    parts = [("Start of KeY and loading", NEUTRAL, lambda r, m: r[m + "_wall_s"] - r[m + "_automode_s"]),
             ("Proof search", BLUE, lambda r, m: r[m + "_strategy_s"]),
             ("z3", AQUA, lambda r, m: r[m + "_automode_s"] - r[m + "_strategy_s"])]
    modes = [("per_trace", "One proof\nper path", ORANGE, "s"), ("multi_trace", "One proof\nfor all paths", BLUE, "o")]
    # times in minutes, unless the larger total is below three minutes (small runs)
    largest = max(sum(r[mode + "_wall_s"] for r in closed) for mode, *_ in modes)
    unit, scale = ("min", 60) if largest >= 180 else ("s", 1)
    for x, (mode, *_) in enumerate(modes):
        bottom = 0
        for name, color, part in parts:
            value = sum(part(r, mode) for r in closed) / scale
            if value < 0.01 * largest / scale:
                continue  # not visible (e.g. z3, which closed proofs hardly need)
            ax_total.bar(x, value, bottom=bottom, width=0.6, color=color, edgecolor=SURFACE, linewidth=1,
                         label=name if name not in ax_total.get_legend_handles_labels()[1] else None)
            # the time of every part, to compare the parts of both modes directly: inside the bar if it is high enough,
            # otherwise to its right
            if value >= 0.06 * largest / scale:
                ax_total.text(x, bottom + value / 2, "%.1f" % value, ha="center", va="center", fontsize=8,
                              color=TEXT if color == NEUTRAL else SURFACE)
            else:
                ax_total.text(x + 0.32, bottom + value / 2, "%.1f" % value, ha="left", va="center", fontsize=8,
                              color=TEXT)
            bottom += value
        ax_total.text(x, bottom, "%.1f %s" % (bottom, unit), ha="center", va="bottom", fontsize=9, color=TEXT)
    ax_total.set_ylim(top=largest / scale * 1.12)
    ax_total.set_xlim(-0.5, len(modes) - 0.2)
    ax_total.set_xticks(range(len(modes)), [label for _, label, *_ in modes])
    ax_total.set_ylabel("Total time of %d versions (%s)" % (len(closed), unit), color=TEXT_SECONDARY)
    ax_total.set_title("Total time", loc="left", fontsize=10, color=TEXT)
    style_axes(ax_total, "y")
    ax_total.tick_params(axis="x", colors=TEXT)

    for mode, label, color, marker in modes:
        ax_paths.scatter([r["paths"] for r in closed], [r[mode + "_wall_s"] / scale for r in closed], s=32, color=color,
                         marker=marker, edgecolor=SURFACE, linewidth=0.6, label=label.replace("\n", " "))
    ax_paths.set_xlabel("Number of paths (= traces) of the program version", color=TEXT_SECONDARY)
    ax_paths.set_ylabel("Time (%s)" % unit, color=TEXT_SECONDARY)
    ax_paths.set_ylim(bottom=0)
    ax_paths.xaxis.set_major_locator(MaxNLocator(integer=True))
    ax_paths.set_title("Time per program version", loc="left", fontsize=10, color=TEXT)
    style_axes(ax_paths, "both")

    handles, labels = ax_total.get_legend_handles_labels()
    more_handles, more_labels = ax_paths.get_legend_handles_labels()
    fig.legend(handles + more_handles, labels + more_labels, loc="outside upper left",
               ncols=5, frameon=False, fontsize=8, labelcolor=TEXT)
    save(fig, path)


def plot_multi_trace_overlap(rows, path):
    """Per program, for its versions whose proofs are all closed in both modes: share of the trace elements that the
    prefix tree of the multi-trace proofs saves, next to the share of the proof nodes and of the auto-mode time (without
    the start-up of KeY) they save compared to the per-trace proofs. All are summed over the versions; the first two
    bars would be equal if the proof nodes were proportional to the retraced trace elements."""
    closed = [r for r in rows if r["per_trace_verdict"] == r["multi_trace_verdict"] == "closed"
              and r["per_trace_nodes"] and r["multi_trace_nodes"] and r["trace_elements"]
              and r["per_trace_automode_s"] and r["multi_trace_automode_s"]]
    if not closed:
        print("No overlap plot: no version whose proofs are closed in both modes")
        return
    bars = []
    for program in sorted({r["program"] for r in closed}):
        mine = [r for r in closed if r["program"] == program]
        elements = sum(r["trace_elements"] for r in mine)
        shared = sum(r["trace_elements"] * r["shared_prefix"] for r in mine)
        per_trace, multi_trace = sum(r["per_trace_nodes"] for r in mine), sum(r["multi_trace_nodes"] for r in mine)
        per_trace_s = sum(r["per_trace_automode_s"] for r in mine)
        multi_trace_s = sum(r["multi_trace_automode_s"] for r in mine)
        bars.append(("%s (%d)" % (display_name(program), len(mine)), shared / elements, 1 - multi_trace / per_trace,
                     1 - multi_trace_s / per_trace_s))
    bars.sort(key=lambda bar: bar[1] - bar[2], reverse=True)

    fig, ax = plt.subplots(figsize=(6.5, 1.3 + 0.6 * len(bars)), layout="constrained")
    height = 0.27
    for index, (label, shared, saved, saved_time) in enumerate(bars):
        for offset, value, color, name in ((-height, shared, NEUTRAL, "Trace elements shared by the prefix tree"),
                                          (0, saved, BLUE, "Proof nodes saved by the multi-trace proof"),
                                          (height, saved_time, AQUA,
                                           "Proof search time saved by the multi-trace proof")):
            ax.barh(index + offset, value, height=height, color=color, label=name if index == 0 else None)
            ax.text(max(value, 0) + 0.01, index + offset, "%.0f %%" % (round(100 * value) + 0.0), va="center", fontsize=7,
                    color=TEXT_SECONDARY)
    ax.set_yticks(range(len(bars)), [bar[0] for bar in bars])
    ax.invert_yaxis()
    ax.axvline(0, color=TEXT_SECONDARY, linewidth=1)
    ax.xaxis.set_major_formatter(PercentFormatter(1))
    ax.set_xlim(min(0, min(min(bar[1:]) for bar in bars)) - 0.02, min(1, max(max(bar[1:]) for bar in bars) + 0.12))
    ax.set_xlabel("Share of all versions of the program (number of versions in parentheses)", color=TEXT_SECONDARY)
    style_axes(ax, "x")
    ax.tick_params(axis="y", colors=TEXT)
    fig.legend(loc="outside upper left", ncols=1, frameon=False, fontsize=8, labelcolor=TEXT)
    save(fig, path)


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


# ---- tracing overhead ----

def plot_overhead(rows, path):
    """rows: the programs of overhead.csv (without the mean)."""
    import numpy as np
    rows = sorted(rows, key=lambda r: r["elements_factor"])
    y = np.arange(len(rows))
    fig, (left, right) = plt.subplots(1, 2, figsize=(9, 0.32 * len(rows) + 1.4), sharey=True,
                                      layout="constrained")
    height = 0.38
    for offset, runtime, label, color in ((height / 2, "text", "Text runtime", BLUE),
                                          (-height / 2, "binary", "Binary runtime", ORANGE)):
        left.barh(y + offset, [r.get("full_vs_noie_" + runtime) or 0 for r in rows], height, color=color,
                  label=label)
    left.set_title("Run time", loc="left", fontsize=10, color=TEXT)
    right.barh(y, [r["elements_factor"] for r in rows], 2 * height, color=AQUA)
    right.set_title("Trace elements", loc="left", fontsize=10, color=TEXT)
    for ax in (left, right):
        ax.axvline(1, color=TEXT_SECONDARY, linewidth=0.8)
        ax.set_xlabel("With / without implicit exceptions", color=TEXT_SECONDARY)
        ax.set_xlim(left=0)
        style_axes(ax, "x")
    left.set_yticks(y, [display_name(r["program"]) for r in rows], color=TEXT)
    left.legend(loc="lower right", frameon=False, fontsize=8, labelcolor=TEXT)
    save(fig, path)
