#!/usr/bin/env python3
"""
Turns the benchmark output into the article's tables and figures.

Reads   results/<mode>_e<N>/<config>/run<r>.csv   (+ gc_run<r>.log next to it)
Writes  results/analysis/
          runs.csv                 one row per run (all metrics, GC pause stats)
          summary.csv              one row per (experiment, config): mean and 95% CI over runs
          table_<exp>.tex          rows for the frame-time table in the article
          table_gc_<exp>.tex       rows for a GC-pause table
          timeline_<exp>.pdf       frame time over one run per config, GC pauses marked
          tail_<exp>.pdf           share of frames slower than x (log-log): the tail that players feel
          warmup_<exp>.pdf         first 30 s (JIT warm-up), median over runs
          pooling_e<N>.pdf         naive vs pooled, when both were run
          scaling_<mode>.pdf       p99 vs number of entities, when several counts were run

Usage:  python analyze.py [--results results] [--warmup 10] [--png]
Needs:  pandas, matplotlib, numpy
"""
import argparse
import math
import re
from pathlib import Path

import matplotlib
import matplotlib.ticker

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

BUDGET_MS = 1000 / 60
INTERVAL_TOLERANCE_MS = 1.0  # same as FrameRecorder.INTERVAL_TOLERANCE_MS

# Fixed colour + line style per configuration: the colour follows the GC, never its rank.
CONFIGS = {
    #  key              label (RO)          colour     line style
    "parallel":       ("Parallel",        "#257de0", "-"),
    "g1":             ("G1",              "#f47230", "--"),
    "g1-tuned":       ("G1 ajustat",      "#00b894", "-."),
    "zgc":            ("ZGC",             "#f2a600", ":"),
    "shenandoah":     ("Shenandoah",      "#ee7fac", (0, (5, 1))),
    "shenandoah-gen": ("Shenandoah gen.", "#008a17", (0, (3, 1, 1, 1, 1, 1))),
    "g1-c1":          ("G1, doar C1",     "#6a4ce2", (0, (1, 2))),
    "g1-aot":         ("G1 + cache AOT",  "#ec4647", (0, (6, 2, 2, 2))),
}
MODE_LABEL = {"naive": "alocare naivă", "pooled": "object pooling"}

INK, INK2, GRID, AXIS = "#191919", "#666666", "#e7e7e7", "#c2c2c2"
plt.rcParams.update({
    "font.size": 9, "axes.edgecolor": AXIS, "axes.labelcolor": INK2, "xtick.color": INK2,
    "ytick.color": INK2, "axes.grid": True, "grid.color": GRID, "grid.linewidth": 0.6,
    "axes.spines.top": False, "axes.spines.right": False, "legend.frameon": False,
    "figure.dpi": 150, "savefig.bbox": "tight", "pdf.fonttype": 42,
})

# Two-sided 95% Student t values for 1..30 degrees of freedom.
T95 = [12.706, 4.303, 3.182, 2.776, 2.571, 2.447, 2.365, 2.306, 2.262, 2.228, 2.201, 2.179, 2.160, 2.145,
       2.131, 2.120, 2.110, 2.101, 2.093, 2.086, 2.080, 2.074, 2.069, 2.064, 2.060, 2.056, 2.052, 2.048,
       2.045, 2.042]

# Lines like "[12.345s][info][gc] GC(3) Pause Young (Normal) (G1 Evacuation Pause) 100M->20M(2048M) 5.123ms"
# or "[3.2s][info][gc,phases] GC(0) Y: Pause Mark Start 0.010ms" (ZGC) / "... Pause Init Mark 0.1ms" (Shenandoah).
PAUSE_RE = re.compile(r"^\[(\d+\.\d+)s\]\[info\]\[(gc|gc,phases)\s*\].*\bPause\b.*?(\d+(?:\.\d+)?)ms\s*$")


SAVE_PNG = False


def save(fig, path: Path):
    fig.savefig(path)
    if SAVE_PNG:
        fig.savefig(path.with_suffix(".png"), dpi=150)
    plt.close(fig)


def metrics(ms: np.ndarray, budget: float) -> dict:
    """Metric definitions from the article (Section 'Metrici'); identical to FrameRecorder.Stats."""
    desc = np.sort(ms)[::-1]
    n = len(desc)
    k = max(1, math.ceil(0.01 * n))

    def pct(q):
        return desc[max(1, math.ceil((1 - q) * n)) - 1]

    return {"mean": desc.mean(), "p50": pct(0.50), "p99": pct(0.99), "p999": pct(0.999), "max": desc[0],
            "fps_avg": 1000 * n / desc.sum(), "low1_fps": 1000 * k / desc[:k].sum(),
            "over_budget": int((desc > budget).sum()), "frames": n}


def gc_pauses(log: Path) -> pd.DataFrame:
    rows = []
    if log.exists():
        for line in log.read_text(errors="replace").splitlines():
            m = PAUSE_RE.match(line)
            if m:
                rows.append((float(m.group(1)) * 1000, float(m.group(3))))
    return pd.DataFrame(rows, columns=["uptime_ms", "pause_ms"])


def load(results: Path, warmup: float):
    runs, frames = [], {}
    for csv in sorted(results.glob("*_e*/*/run*.csv")):
        exp, cfg = csv.parent.parent.name, csv.parent.name
        m = re.fullmatch(r"(naive|pooled)_e(\d+)", exp)
        if not m or cfg not in CONFIGS:
            continue
        run = int(re.search(r"run(\d+)", csv.stem).group(1))
        df = pd.read_csv(csv)
        df["t"] = (df.uptime_ms - df.uptime_ms.iloc[0]) / 1000
        frames[(exp, cfg, run)] = df
        steady = df[df.t >= warmup]
        pauses = gc_pauses(csv.parent / f"gc_run{run}.log")
        pauses_steady = pauses[pauses.uptime_ms >= df.uptime_ms.iloc[0] + warmup * 1000]
        row = {"experiment": exp, "mode": m.group(1), "entities": int(m.group(2)), "config": cfg, "run": run}
        row.update({f"work_{k}": v for k, v in metrics(steady.work_ms.to_numpy(), BUDGET_MS).items()})
        iv = steady.interval_ms.dropna().to_numpy()
        row.update({f"interval_{k}": v for k, v in metrics(iv, BUDGET_MS + INTERVAL_TOLERANCE_MS).items()})
        row.update({"gc_pauses": len(pauses_steady), "gc_pause_total_ms": pauses_steady.pause_ms.sum(),
                    "gc_pause_max_ms": pauses_steady.pause_ms.max() if len(pauses_steady) else 0.0})
        runs.append(row)
    return pd.DataFrame(runs), frames


def summarise(runs: pd.DataFrame) -> pd.DataFrame:
    metric_cols = [c for c in runs.columns if c.startswith(("work_", "interval_", "gc_"))]
    out = []
    for (exp, cfg), g in runs.groupby(["experiment", "config"], sort=False):
        row = {"experiment": exp, "mode": g["mode"].iloc[0], "entities": g.entities.iloc[0], "config": cfg, "runs": len(g)}
        for c in metric_cols:
            vals = g[c].to_numpy(dtype=float)
            row[c] = vals.mean()
            row[c + "_ci95"] = (T95[min(len(vals) - 1, 30) - 1] * vals.std(ddof=1) / math.sqrt(len(vals))
                                if len(vals) > 1 else float("nan"))
        out.append(row)
    return pd.DataFrame(out)


def ordered(cfgs):
    return [c for c in CONFIGS if c in set(cfgs)]


def ro(v, digits=2):
    """Romanian decimal comma for LaTeX tables."""
    return f"{v:.{digits}f}".replace(".", "{,}")


def write_tables(summary: pd.DataFrame, out: Path):
    for exp, g in summary.groupby("experiment"):
        g = g.set_index("config")
        lines, gc_lines = [], []
        for cfg in ordered(g.index):
            r = g.loc[cfg]
            lines.append(f"{CONFIGS[cfg][0]} & {ro(r.work_mean)} & {ro(r.work_p99)} & {ro(r.work_p999)} & "
                         f"{ro(r.work_max)} & {ro(r.work_low1_fps, 1)} & {ro(r.work_over_budget, 1)} \\\\")
            gc_lines.append(f"{CONFIGS[cfg][0]} & {ro(r.gc_pauses, 1)} & {ro(r.gc_pause_total_ms)} & "
                            f"{ro(r.gc_pause_max_ms)} \\\\")
        header = f"% {exp}: mean over {int(g.runs.max())} runs, frames after warm-up; generated by analyze.py\n"
        (out / f"table_{exp}.tex").write_text(
            header + "% GC & Medie & p99 & p99,9 & Max & 1% low FPS & Cadre >16,67 ms\n" + "\n".join(lines) + "\n",
            encoding="utf-8")
        (out / f"table_gc_{exp}.tex").write_text(
            header + "% GC & Nr. pauze & Total pauze (ms) & Pauza maximă (ms)\n" + "\n".join(gc_lines) + "\n",
            encoding="utf-8")


def plot_timeline(exp, frames, results: Path, out: Path):
    cfgs = ordered({c for (e, c, _) in frames if e == exp})
    if not cfgs:
        return
    fig, axes = plt.subplots(len(cfgs), 1, figsize=(7, 1.25 * len(cfgs) + 0.6), sharex=True, sharey=True)
    axes = np.atleast_1d(axes)
    def typical_run(cfg):
        # The run whose p99 is the median over all runs: representative, not the luckiest or unluckiest.
        runs = sorted(r for (e, c, r) in frames if e == exp and c == cfg)
        p99 = {r: frames[(exp, cfg, r)].work_ms.quantile(0.99) for r in runs}
        return sorted(runs, key=p99.get)[(len(runs) - 1) // 2]

    top = 0
    for cfg in cfgs:
        run = typical_run(cfg)
        top = max(top, frames[(exp, cfg, run)].work_ms.quantile(0.9995))
    top = max(top * 1.15, BUDGET_MS * 1.6)
    for ax, cfg in zip(axes, cfgs):
        run = typical_run(cfg)
        df = frames[(exp, cfg, run)]
        ax.plot(df.t, df.work_ms, color=CONFIGS[cfg][1], linewidth=0.7)
        ax.axhline(BUDGET_MS, color=INK2, linewidth=0.8, linestyle="--")
        pauses = gc_pauses(results / exp / cfg / f"gc_run{run}.log")
        big = pauses[pauses.pause_ms >= 1.0]
        if len(big):
            ax.scatter((big.uptime_ms - df.uptime_ms.iloc[0]) / 1000, np.full(len(big), top * 0.93),
                       marker="v", s=14, color=INK, linewidths=0, zorder=3)
        ax.set_ylim(0, top)
        ax.set_title(f"{CONFIGS[cfg][0]}  (rularea {run})", loc="left", color=INK, fontsize=9, weight="bold", pad=3)
    axes[0].set_title("▼ = pauză GC ≥ 1 ms    – – = buget 16,67 ms", loc="right", color=INK2, fontsize=8, pad=3)
    axes[-1].set_xlabel("timp de la pornire (s)")
    fig.supylabel("timp de cadru (ms)", color=INK2, fontsize=9)
    fig.tight_layout(h_pad=0.6)
    save(fig, out / f"timeline_{exp}.pdf")


def plot_tail(exp, frames, warmup, out: Path):
    cfgs = ordered({c for (e, c, _) in frames if e == exp})
    if not cfgs:
        return
    fig, ax = plt.subplots(figsize=(6, 3.6))
    for cfg in cfgs:
        ms = np.concatenate([df[df.t >= warmup].work_ms.to_numpy()
                             for (e, c, _), df in frames.items() if e == exp and c == cfg])
        ms = np.sort(ms)
        share = 1 - np.arange(1, len(ms) + 1) / len(ms)
        keep = share > 0
        ax.plot(ms[keep], share[keep], color=CONFIGS[cfg][1], linestyle=CONFIGS[cfg][2], linewidth=2,
                label=CONFIGS[cfg][0])
    ax.axvline(BUDGET_MS, color=INK2, linewidth=0.8, linestyle="--")
    ax.text(BUDGET_MS * 1.03, 0.97, "16,67 ms", color=INK2, fontsize=8, transform=ax.get_xaxis_transform())
    ax.set_xscale("log")
    ax.set_yscale("log")
    ticks = [t for t in (1, 2, 3, 5, 10, 20, 30, 50, 100, 200) if ax.get_xlim()[0] <= t <= ax.get_xlim()[1]]
    ax.set_xticks(ticks, [str(t) for t in ticks])
    ax.xaxis.set_minor_formatter(matplotlib.ticker.NullFormatter())
    ax.set_xlabel("timp de cadru (ms)")
    ax.set_ylabel("fracția cadrelor mai lente")
    ax.legend(loc="lower left", fontsize=8)
    save(fig, out / f"tail_{exp}.pdf")


def plot_warmup(exp, frames, out: Path, seconds=30):
    cfgs = ordered({c for (e, c, _) in frames if e == exp})
    if not cfgs:
        return
    fig, ax = plt.subplots(figsize=(6, 3.4))
    for cfg in cfgs:
        series = [df[df.t < seconds].set_index("frame").work_ms for (e, c, _), df in frames.items()
                  if e == exp and c == cfg]
        median = pd.concat(series, axis=1).median(axis=1).rolling(30, min_periods=1).mean()
        ax.plot(median.index / 60, median.values, color=CONFIGS[cfg][1], linestyle=CONFIGS[cfg][2],
                linewidth=2, label=CONFIGS[cfg][0])
    ax.axhline(BUDGET_MS, color=INK2, linewidth=0.8, linestyle="--")
    ax.set_xlabel("timp de la pornire (s)")
    ax.set_ylabel("timp de cadru (ms), medie mobilă 0,5 s")
    ax.set_ylim(bottom=0)
    ax.legend(fontsize=8, ncols=2)
    save(fig, out / f"warmup_{exp}.pdf")


def plot_pooling(summary: pd.DataFrame, out: Path):
    for n, g in summary.groupby("entities"):
        if set(g["mode"]) != {"naive", "pooled"}:
            continue
        cfgs = ordered(set(g[g["mode"] == "naive"].config) & set(g[g["mode"] == "pooled"].config))
        x = np.arange(len(cfgs))
        fig, axes = plt.subplots(1, 2, figsize=(7.2, 3.2))
        for ax, metric, title in ((axes[0], "work_mean", "medie"), (axes[1], "work_p99", "p99")):
            for i, (mode, colour) in enumerate((("naive", "#257de0"), ("pooled", "#f47230"))):
                gm = g[g["mode"] == mode].set_index("config").loc[cfgs]
                ax.bar(x + (i - 0.5) * 0.38, gm[metric], width=0.36, color=colour, label=MODE_LABEL[mode],
                       yerr=gm[metric + "_ci95"].fillna(0), error_kw={"elinewidth": 0.8, "ecolor": INK2})
            ax.axhline(BUDGET_MS, color=INK2, linewidth=0.8, linestyle="--")
            ax.set_xticks(x, [CONFIGS[c][0] for c in cfgs], rotation=35, ha="right")
            ax.set_title(f"timp de cadru, {title} (ms)", color=INK, fontsize=9)
            ax.set_ylim(bottom=0)
            ax.grid(axis="x", visible=False)
        handles, labels = axes[0].get_legend_handles_labels()
        fig.legend(handles, labels, loc="upper center", ncols=2, fontsize=8, bbox_to_anchor=(0.5, 1.06))
        save(fig, out / f"pooling_e{n}.pdf")


def plot_scaling(summary: pd.DataFrame, out: Path):
    for mode, g in summary.groupby("mode"):
        if g.entities.nunique() < 2:
            continue
        fig, ax = plt.subplots(figsize=(6, 3.4))
        for cfg in ordered(g.config):
            gc = g[g.config == cfg].sort_values("entities")
            ax.errorbar(gc.entities, gc.work_p99, yerr=gc.work_p99_ci95.fillna(0), color=CONFIGS[cfg][1],
                        linestyle=CONFIGS[cfg][2], linewidth=2, marker="o", markersize=5, capsize=2,
                        label=CONFIGS[cfg][0])
        ax.axhline(BUDGET_MS, color=INK2, linewidth=0.8, linestyle="--")
        ax.set_xlabel("număr de inamici")
        ax.set_ylabel("p99 timp de cadru (ms)")
        ax.legend(fontsize=8)
        save(fig, out / f"scaling_{mode}.pdf")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--results", default="results")
    ap.add_argument("--warmup", type=float, default=10, help="seconds excluded from steady-state metrics")
    ap.add_argument("--png", action="store_true", help="also write PNG copies of the figures")
    args = ap.parse_args()
    global SAVE_PNG
    SAVE_PNG = args.png

    results = Path(args.results)
    out = results / "analysis"
    out.mkdir(parents=True, exist_ok=True)

    runs, frames = load(results, args.warmup)
    if runs.empty:
        raise SystemExit(f"No runs found under {results}/<mode>_e<N>/<config>/run*.csv")
    summary = summarise(runs)
    runs.to_csv(out / "runs.csv", index=False)
    summary.to_csv(out / "summary.csv", index=False)
    write_tables(summary, out)
    for exp in summary.experiment.unique():
        plot_timeline(exp, frames, results, out)
        plot_tail(exp, frames, args.warmup, out)
        plot_warmup(exp, frames, out)
    plot_pooling(summary, out)
    plot_scaling(summary, out)

    cols = ["experiment", "config", "runs", "work_mean", "work_p99", "work_p999", "work_max", "work_low1_fps",
            "work_over_budget", "gc_pauses", "gc_pause_max_ms"]
    with pd.option_context("display.width", 200, "display.float_format", "{:.2f}".format):
        print(summary[cols].to_string(index=False))
    print(f"\nWritten to {out}/")


if __name__ == "__main__":
    main()
