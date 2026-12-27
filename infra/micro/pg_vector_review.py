"""Review a pg_vector_load JSON file offline. A synthetic SQL result alone never approves a rollout."""
import argparse
import json
import math
from pathlib import Path

CASES = ("broad", "city", "budget", "sparse")
TALLY = ("queries", "missed", "rejected", "timedOut")
TARGET = dict(rows=1_000_000, qps=100, p95ms=50, p99ms=100, recallAt80=0.95)


def check(condition, label):
    if not condition:
        raise ValueError("Inconsistent benchmark data: " + label)


def number(value):
    return type(value) in (float, int) and math.isfinite(value) and value >= 0


def review(data, run, precision):
    rows = data["dataset"]["rows"]
    params = data["parameters"]
    rounds = params["rounds"]
    check(rows == params["rows"] and rows > 0 and rounds > 0 and data["topK"] == 80
          and data["dimensions"] == 1024, "dataset")
    stats = run["load"][precision]
    cases = stats["cases"]
    check(set(cases) == set(CASES), "mixed query classes")
    check(stats["offered"] == params["qps"] * params["seconds"] > 0, "offered requests")
    for group in [stats, *cases.values()]:
        check(all(type(group[key]) is int and group[key] >= 0 for key in (*TALLY, "offered"))
              and group["offered"] == sum(group[key] for key in TALLY), "request accounting")
        if group["queries"]:
            check(all(number(group[key]) for key in ("p50ms", "p95ms", "p99ms"))
                  and group["p50ms"] <= group["p95ms"] <= group["p99ms"], "latency quantiles")
    for key in (*TALLY, "offered"):
        check(stats[key] == sum(item[key] for item in cases.values()), "totals by class")
    check(number(stats["achievedQps"]) and stats["elapsedSeconds"] >= params["seconds"] > 0
          and abs(stats["queries"] / stats["elapsedSeconds"] - stats["achievedQps"]) <= .04,
          "completed throughput")
    failures = []
    if rows < TARGET["rows"]:
        failures.append("scale")
    if stats["queries"] != stats["offered"]:
        failures.append("incomplete")
    if stats["achievedQps"] < TARGET["qps"]:
        failures.append("throughput")
    for tail in ("p95ms", "p99ms"):
        if not stats["queries"] or stats[tail] > TARGET[tail]:
            failures.append(tail)
    if data["hardFilterViolations"] != 0 or data["modelCalls"] != 0:
        failures.append("eligibilityOrCost")
    recall = {}
    for name in (*CASES, "empty"):
        sample = run["quality"][name][precision]
        check(sample["queries"] == rounds and sample["path"] in (precision, "exact"), "reference coverage")
        if name == "empty":
            check(sample["recallAt80"] is None and sample["empty"] == rounds, "empty reference")
            continue
        value = sample["recallAt80"]
        check(number(value) and value <= 1 and sample["empty"] == 0, "recall")
        recall[name] = value
        if value < TARGET["recallAt80"]:
            failures.append("recall." + name)
        if sample["path"] != "exact" and "semantic_" + precision + "_g1" not in sample["firstExplainIndexes"]:
            failures.append("missingIndex." + name)
        if not cases[name]["queries"]:
            failures.append("unserved." + name)
        else:
            mixed = cases[name]["recallAt80"]
            check(number(mixed) and mixed <= 1, "mixed recall")
            if mixed < TARGET["recallAt80"]:
                failures.append("loadRecall." + name)
    return dict(benchmarkTargetsMet=not failures, reasons=failures, rows=rows, recall=recall,
                offered=stats["offered"], completed=stats["queries"], qps=stats["achievedQps"],
                p95ms=stats["p95ms"], p99ms=stats["p99ms"])


def assess(data):
    runs = {"service": data}
    for name, run in data.get("experiments", {}).items():
        check(name != "service", "reserved policy name")
        runs[name] = run
    return {name: {precision: review(data, run, precision) for precision in ("float32", "half")}
            for name, run in runs.items()}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path)
    parser.add_argument("--require", choices=("float32", "half"), help="Fail if the service policy misses its target")
    args = parser.parse_args()
    try:
        results = assess(json.loads(args.file.read_text("utf-8-sig")))
    except (OSError, KeyError, TypeError, ValueError, ArithmeticError) as exc:
        parser.error("Invalid benchmark file (" + type(exc).__name__ + ")")
    print(json.dumps(dict(target=TARGET, policies=results), indent=2))
    if args.require and not results["service"][args.require]["benchmarkTargetsMet"]:
        raise SystemExit(1)
