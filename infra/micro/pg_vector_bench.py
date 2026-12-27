"""Local pgvector smoke benchmark. Uses only synthetic data in transaction-scoped TEMP tables."""
from __future__ import annotations

import argparse
import json
import math
import random
import time
from collections import Counter

import psycopg

from pg_migrate import from_args

DIM = 1024
K = 80
SEED = 200612
PLANS = ("exact", "float32", "half")
FILTERS = ("broad", "city", "budget", "sparse", "empty")


def literal(rng, topic):
    # Shared signal across 32 adjacent dimensions, independent noise everywhere else.
    # No external model or embedding cache participates in this test.
    noise = list(rng.randbytes(DIM))
    for i in range(topic * 32, topic * 32 + 32):
        noise[i] += 128
    return "[" + ",".join(str(x - 128) for x in noise) + "]"


def fields(i):
    return (i % 5, (i // 5) % 64, 60000 + (i * 1777) % 480000, i % 13 != 0)


def eligible(i, city, district, budget):
    c, d, price, live = fields(i)
    return live and (city is None or city == c) and (district is None or district == d) and price <= budget


def values(case, iteration):
    city = None if case == "broad" else (99 if case == "empty" else iteration % 5)
    district = iteration % 64 if case == "sparse" else None
    return city, district, 180000 if case == "budget" else 600000


def prepare(db, size, ef_search):
    db.execute("SET LOCAL statement_timeout='180s'")
    db.execute("SET LOCAL max_parallel_maintenance_workers=0")
    db.execute("SET LOCAL maintenance_work_mem='48MB'")
    db.execute("SET LOCAL jit=off")
    db.execute("CREATE TEMP TABLE bench_state(unit_id bigint PRIMARY KEY, city int, district int, rent int, live boolean) ON COMMIT DROP")
    db.execute("CREATE TEMP TABLE bench_vectors(unit_id bigint PRIMARY KEY, embedding vector(1024) NOT NULL) ON COMMIT DROP")
    rng = random.Random(SEED)
    with db.cursor() as cur:
        with cur.copy("COPY pg_temp.bench_state FROM STDIN") as data:
            for i in range(1, size + 1):
                data.write_row((i, *fields(i)))
        with cur.copy("COPY pg_temp.bench_vectors FROM STDIN") as data:
            for i in range(1, size + 1):
                data.write_row((i, literal(rng, i % 32)))
    db.execute("CREATE INDEX filter_bench ON pg_temp.bench_state(city,district,rent) WHERE live")
    indexes = {}
    for plan, expression in [("float32", "embedding vector_cosine_ops"),
                             ("half", "(embedding::halfvec(1024)) halfvec_cosine_ops")]:
        start = time.perf_counter()
        db.execute(f"CREATE INDEX hnsw_{plan} ON pg_temp.bench_vectors USING hnsw ({expression}) "
                   "WITH (m=16,ef_construction=128)")
        indexes[plan] = {"buildSeconds": round(time.perf_counter() - start, 3),
                         "bytes": db.execute("SELECT pg_relation_size(%s::regclass)",
                                             ("pg_temp.hnsw_" + plan,)).fetchone()[0]}
    for table in ("bench_state", "bench_vectors"):
        db.execute("ANALYZE pg_temp." + table)
    db.execute("SET LOCAL hnsw.iterative_scan='strict_order'")
    db.execute("SET LOCAL hnsw.max_scan_tuples=12000")
    db.execute("SET LOCAL hnsw.scan_mem_multiplier=1")
    db.execute("SELECT set_config('hnsw.ef_search',%s,true)", (str(ef_search),))
    db.execute("SET LOCAL statement_timeout='1600ms'")
    return indexes


def statement(plan, vector, filters):
    city, district, budget = filters
    args = {"query": vector, "city": city, "district": district, "budget": budget}
    distance = "v.embedding <=> %(query)s::vector(1024)"
    if plan == "half":
        distance = "v.embedding::halfvec(1024) <=> %(query)s::halfvec(1024)"
    order = "(" + distance + ")+0,s.unit_id" if plan == "exact" else "distance"
    where = "s.live AND s.rent <= %(budget)s"
    if city is not None:
        where += " AND s.city=%(city)s"
    if district is not None:
        where += " AND s.district=%(district)s"
    limit = 3 * K if plan == "half" else K
    score = "embedding <=> %(query)s::vector(1024)" if plan == "half" else "distance"
    return f"""SELECT unit_id,{score} AS score FROM (
        SELECT s.unit_id,v.embedding,{distance} AS distance
        FROM pg_temp.bench_vectors v JOIN pg_temp.bench_state s USING(unit_id)
        WHERE {where} ORDER BY {order} LIMIT {limit}
        ) AS candidates ORDER BY score,unit_id LIMIT {K}""", args


def indexes_used(node):
    if node.get("Actual Loops", 0) > 0 and "Index Name" in node:
        yield node["Index Name"]
    for child in node.get("Plans", []):
        yield from indexes_used(child)


def percentile(times, q):
    return round(sorted(times)[max(0, math.ceil(len(times) * q) - 1)], 3)


def run(target, size, iterations, ann_diagnostic=False, ef_search=120, sweep=False):
    if target.host != "127.0.0.1" or target.env not in ("bench", "exercise") or target.service != "search":
        raise ValueError("Local isolated search database required")
    if not 1024 <= size <= 10000 or not 5 <= iterations <= 200:
        raise ValueError("Smoke test limits: 1024..10000 rows, 5..200 rounds")
    if not 80 <= ef_search <= 1000:
        raise ValueError("ef_search must be in 80..1000")
    output = dict(rows=size, dimensions=DIM, seed=SEED, concurrency=1, modelCalls=0, topK=K,
                  efSearch=ef_search, scanLimit=12000, rounds=iterations, discourageAnnSort=ann_diagnostic, cases={})
    with target.connect() as db, db.transaction():
        db.prepare_threshold = None
        output["postgres"], output["pgvector"] = db.execute(
            "SELECT current_setting('server_version'),extversion FROM pg_extension WHERE extname='vector'").fetchone()
        output["indexes"] = prepare(db, size, ef_search)
        if sweep:
            output["diagnostics"] = {}
            for ef in (96, 120, 128, 256):
                output["diagnostics"][str(ef)] = measure(db, size, iterations, True, ef)
        output["cases"] = measure(db, size, iterations, ann_diagnostic, ef_search)
    return output


def measure(db, size, iterations, ann_diagnostic, ef_search):
    db.execute("SELECT set_config('hnsw.ef_search',%s,true)", (str(ef_search),))
    db.execute("SET LOCAL enable_sort=on")
    cases = {}
    rng = random.Random(SEED + 1)
    for case in FILTERS:
        times = {p: [] for p in PLANS}
        recalls = {p: [] for p in PLANS}
        empty = Counter()
        actual_plans = {}
        for iteration in range(-1, iterations):
            filters = values(case, max(0, iteration))
            vector = literal(rng, rng.randrange(32))
            targets = {}
            # Rotate order to avoid consistently giving one plan a warmer cache.
            start = iteration % len(PLANS)
            for plan in PLANS[start:] + PLANS[:start]:
                # Diagnostic only. Query planner defaults stay intact on the normal path.
                if ann_diagnostic:
                    db.execute("SET LOCAL enable_sort=" + ("on" if plan == "exact" else "off"))
                query, args = statement(plan, vector, filters)
                if iteration == -1:
                    explained = db.execute("EXPLAIN (ANALYZE,FORMAT JSON,TIMING OFF) " + query, args).fetchone()
                    used = set(indexes_used(explained[0][0]["Plan"]))
                    actual_plans[plan] = sorted(used)
                    if plan == "exact" and any(i.startswith("hnsw_") for i in used):
                        raise RuntimeError("Exact baseline used HNSW")
                    continue
                begin = time.perf_counter_ns()
                rows = db.execute(query, args).fetchall()
                times[plan].append((time.perf_counter_ns() - begin) / 1000000)
                ids = {row[0] for row in rows}
                if len(ids) != len(rows) or any(not eligible(i, *filters) or not 1 <= i <= size for i in ids):
                    raise RuntimeError("Duplicate or ineligible candidate")
                if any(not math.isfinite(score) for _, score in rows):
                    raise RuntimeError("Invalid score")
                targets[plan] = ids
            if iteration == -1:
                continue
            baseline = targets["exact"]
            count = sum(eligible(i, *filters) for i in range(1, size + 1))
            if len(baseline) != min(count, K):
                raise RuntimeError("Incomplete exact baseline")
            for plan, hits in targets.items():
                if not baseline:
                    if hits:
                        raise RuntimeError("Nonempty results for empty baseline")
                    empty[plan] += 1
                else:
                    recalls[plan].append(len(hits & baseline) / len(baseline))
        cases[case] = {
            p: dict(p50ms=percentile(times[p], .5), p95ms=percentile(times[p], .95),
                    p99ms=percentile(times[p], .99), empty=empty[p], violations=0,
                    recallAt80=round(sum(recalls[p]) / len(recalls[p]), 5) if recalls[p] else None,
                    firstExplainIndexes=actual_plans[p]) for p in PLANS
        }
    return cases


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env", choices=["exercise", "bench"], required=True)
    parser.add_argument("--rows", type=int, default=4096)
    parser.add_argument("--rounds", type=int, default=30)
    parser.add_argument("--ef-search", type=int, default=120)
    parser.add_argument("--ann-diagnostic", action="store_true",
                        help="Discourage explicit sort on ANN plans to exercise the HNSW graph separately")
    parser.add_argument("--sweep", action="store_true",
                        help="Run four HNSW diagnostics against the same indexes and query vectors")
    args = parser.parse_args()
    args.service = "search"
    try:
        print(json.dumps(run(from_args(args), args.rows, args.rounds, args.ann_diagnostic, args.ef_search, args.sweep), indent=2))
    except (KeyError, psycopg.Error, ValueError) as error:
        raise SystemExit("Benchmark stopped: " + type(error).__name__) from None
