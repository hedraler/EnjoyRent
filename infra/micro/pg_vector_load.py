"""Load test the search migrations with synthetic vectors in a disposable, memory-backed PG.
No user-supplied endpoint, database, model, cache or provider credential is accepted.
"""
from __future__ import annotations

import argparse
import math
import random
import socket
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack, contextmanager
from dataclasses import asdict, dataclass
from itertools import islice

import psutil
import psycopg

import lab
import pg_migrate
import pg_semantic
import runner
from pg_pilot import Pilot, require
from pg_vector_bench import DIM, FILTERS, K, SEED, eligible, indexes_used, literal, percentile, values

PORT = 25534
PLANS = ("float32", "half")
LOAD_CASES = ("broad", "city", "budget", "sparse")


@dataclass(frozen=True)
class Policy:
    scan: str = "strict_order"
    ef: int = 256
    exact_cap: int = 1024
    count_filtered: bool = False
    float_candidates: int = K
    half_candidates: int = 3 * K
    bounded_lookup: bool = False


# The baseline follows the service. Diagnostics always reuse the original graph and exact hit sets.
SERVICE = Policy("relaxed_order", 512, 6144, True, 100, 100, True)
COMPARISONS = {
    "strict256": Policy(),
    "relaxed256": Policy("relaxed_order", 256, 1024, False, 100, 100),
    "relaxed320": Policy("relaxed_order", 320, 1024, False, 100, 100),
    "filtered6144": Policy("relaxed_order", 320, 6144, True, 100, 100),
}


def memory_ready(host_free, docker_info):
    # Windows accounts for Docker Desktop's WSL cache as used RAM. Linux MemAvailable includes
    # never-allocated pages, so count only reclaimable cache in the VM and cap that credit.
    mib = 1024 ** 2
    stats = {line.split(":")[0]: int(line.split()[1]) * 1024 for line in docker_info.splitlines()
             if line.startswith(("MemFree:", "MemAvailable:", "Cached:", "Buffers:"))}
    available = stats["MemAvailable"]
    reclaimable = max(0, min(available - stats["MemFree"], stats["Cached"] + stats["Buffers"], 1280 * mib))
    return available >= 4096 * mib and host_free + reclaimable >= 4096 * mib


@contextmanager
def isolated(pilot):
    runner.check()
    docker = pilot.docker
    endpoint = docker("context", "inspect", "desktop-linux", "--format", "{{.Endpoints.docker.Host}}")
    require(endpoint == "npipe:////./pipe/dockerDesktopLinuxEngine", "Local Docker Desktop required")
    require(psutil.virtual_memory().available >= 2816 * 1024**2, "Insufficient free host memory for this load test")
    with socket.socket() as check:
        check.settimeout(.2)
        require(check.connect_ex(("127.0.0.1", PORT)) != 0, "Busy benchmark port")
    cmd = (*pilot.compose, "--profile", "vector-load")
    print("Isolated vector load", pilot.scope, flush=True)
    try:
        docker(*cmd, "up", "--pull", "never", "--no-deps", "--no-recreate", "--wait",
               "--wait-timeout", "90", "-d", "vector-load")
        pilot.check_ownership(complete=False)
        require(docker(*cmd, "ps", "--services", "--status", "running") == "vector-load",
                "Unexpected service in isolated benchmark")
        meminfo = docker(*cmd, "exec", "-T", "vector-load", "cat", "/proc/meminfo")
        require(memory_ready(psutil.virtual_memory().available, meminfo),
                "Need 4 GiB available to Docker and 4 GiB of host RAM including reclaimable VM cache")
        with pilot.target("search", vector_load=True) as target:
            pg_migrate.provision(target)
            pg_migrate.migrate(target)
            pg_migrate.verify(target)
            pg_semantic.prepare(target, 1)
            yield target
    finally:
        pilot.check_ownership(complete=False)
        docker(*cmd, "down", "--volumes", "--timeout", "12")
        pilot.http.close()


def populate(target, size):
    # One withdrawn unit out of every thirteen, without an embedding or searchable keys.
    last = size + (size - 1) // 12
    rng = random.Random(SEED)
    with target.connect() as db:
        start = time.perf_counter()
        with db.transaction():
            db.execute("""
                INSERT INTO semantic.unit_state(generation,unit_id,property_id,revision,tombstone,source_digest,
                        doc_key,content_key,city,district,mode,rent_fen)
                SELECT 1,id,id,1,removed,k,CASE WHEN NOT removed THEN k END,CASE WHEN NOT removed THEN k END,
                    CASE WHEN NOT removed THEN (id %% 5)::text END,
                    CASE WHEN NOT removed THEN ((id/5) %% 64)::text END,
                    CASE WHEN NOT removed THEN 'WHOLE' END,
                    CASE WHEN NOT removed THEN 60000+(id*1777) %% 480000 END
                FROM (SELECT i id,i %% 13=0 removed,lpad(i::text,64,'0') k FROM generate_series(1,%s) i) u
            """, (last,))
            with db.cursor() as cursor, cursor.copy(
                    "COPY semantic.unit_vector(generation,unit_id,content_key,embedding) FROM STDIN") as data:
                for i in range(1, last + 1):
                    if i % 13:
                        data.write_row((1, i, str(i).zfill(64), literal(rng, i % 32)))
        loaded = time.perf_counter() - start
        result = pg_semantic.report(db, 1)
        require(result["vectors"] == size and result["deleted"] == last - size and
                not result["inconsistent"] and not result["region_errors"], "Invalid generated state")
        print("Loaded vectors", size, "tombstones", last - size, flush=True)
        db.execute("ANALYZE semantic.unit_state")
        build_seconds = {}
        for plan in PLANS:
            runner.check()
            start = time.perf_counter()
            pg_semantic.build_index(target, 1, plan)
            build_seconds[plan] = round(time.perf_counter() - start, 2)
            print("Built", plan, "HNSW", build_seconds[plan], "s", flush=True)
        db.execute("ANALYZE semantic.unit_vector")
        objects = {table: db.execute("SELECT pg_relation_size(%s::regclass)", ("semantic." + table,)).fetchone()[0]
                   for table in ("semantic_float32_g1", "semantic_half_g1")}
        for name in ("unit_state_g1", "unit_vector_g1"):
            objects[name] = db.execute("SELECT pg_table_size(%s::regclass)", ("semantic." + name,)).fetchone()[0]
        versions = db.execute("SELECT current_setting('server_version'),extversion FROM pg_extension "
                              "WHERE extname='vector'").fetchone()
    return dict(last=last, rows=size, tombstones=last-size, loadSeconds=round(loaded, 3),
                bytes=objects, buildSeconds=build_seconds, postgres=versions[0], pgvector=versions[1])


def query(plan, vector, filters, policy=SERVICE, *, reference_set=False):
    city, district, budget = filters
    half = plan == "half"
    distance = ("v.embedding::halfvec(1024) <=> %(q)s::halfvec(1024)" if half
                else "v.embedding <=> %(q)s::vector(1024)")
    if plan == "exact":
        distance = "(" + distance + ")+0"
    where = "NOT s.tombstone AND s.doc_key IS NOT NULL AND s.rent_fen<=%(budget)s"
    if city is not None:
        where += " AND s.city=%(city)s"
    if district is not None:
        where += " AND s.district=%(district)s"
    # Keep this shape in sync with SemanticController.query. The only inner limit is on a unique state key.
    if plan == "exact" and policy.bounded_lookup and not reference_set:
        lookup = f"""semantic.unit_state s CROSS JOIN LATERAL (
                     SELECT v.embedding FROM semantic.unit_vector v WHERE v.generation=s.generation
                     AND v.unit_id=s.unit_id AND v.content_key=s.content_key LIMIT 1) v
                     WHERE s.generation=1 AND {where}"""
    elif plan == "exact":
        lookup = f"""semantic.unit_vector v JOIN semantic.unit_state s USING(generation,unit_id,content_key)
                     WHERE v.generation=1 AND {where}"""
    else:
        lookup = f"""semantic.unit_vector v CROSS JOIN LATERAL (
                     SELECT s.unit_id,s.revision,s.doc_key FROM semantic.unit_state s
                     WHERE s.generation=v.generation AND s.unit_id=v.unit_id AND s.content_key=v.content_key
                     AND {where} LIMIT 1) s WHERE v.generation=1"""
    score = "embedding <=> %(q)s::vector(1024)" if half else "distance"
    # Do not let PostgreSQL satisfy the *final* sort with relaxed HNSW pathkeys.
    if policy.scan == "relaxed_order" and plan == "float32":
        score = "distance+0"
    limit = {"exact": K, "float32": policy.float_candidates, "half": policy.half_candidates}[plan]
    order = "distance,s.unit_id" if plan == "exact" else "distance"
    statement = f"""
        SELECT unit_id,revision,doc_key,{score} AS score FROM (
          SELECT s.unit_id,s.revision,s.doc_key,v.embedding,{distance} AS distance
          FROM {lookup} ORDER BY {order} LIMIT {limit}
        ) nearest ORDER BY score,unit_id LIMIT {K}
    """
    return statement, dict(q=vector, city=str(city), district=str(district), budget=budget)


def check(rows, last, filters):
    ids = {row[0] for row in rows}
    require(len(ids) == len(rows) and len(ids) <= K, "Duplicate or too many hits")
    ranking = [(r[3], r[0]) for r in rows]
    require(ranking == sorted(ranking), "Final results are not in stable distance order")
    for uid, revision, key, distance in rows:
        require(1 <= uid <= last and eligible(uid, *filters) and revision == 1 and
                key == str(uid).zfill(64) and math.isfinite(distance), "Invalid candidate")
    return ids


def session(db, policy=SERVICE):
    db.prepare_threshold = None
    db.execute("SET default_transaction_read_only=on")
    db.execute("SET statement_timeout='1600ms'")
    db.execute("SELECT set_config('hnsw.iterative_scan',%s,false),set_config('hnsw.ef_search',%s,false)",
               (policy.scan, str(policy.ef)))
    db.execute("SET hnsw.max_scan_tuples=12000")
    db.execute("SET hnsw.scan_mem_multiplier=1")


def select(db, plan, filters, policy=SERVICE):
    city, district, budget = filters
    if city is None:
        return plan
    sql = "SELECT coalesce(sum(units),0) FROM semantic.region WHERE generation=1 AND city=%s"
    args = [str(city)]
    if district is not None:
        sql += " AND district=%s"
        args.append(str(district))
    if db.execute(sql, args).fetchone()[0] <= policy.exact_cap:
        return "exact"
    if policy.count_filtered:
        # No count of an unbounded candidate set. Include the cost of this probe in the experiment.
        extra = " AND district=%s" if district is not None else ""
        count = db.execute(f"""SELECT count(*) FROM (SELECT 1 FROM semantic.unit_state
                  WHERE generation=1 AND city=%s {extra} AND NOT tombstone AND doc_key IS NOT NULL
                  AND rent_fen<=%s LIMIT %s) eligible""", [*args, budget, policy.exact_cap + 1]).fetchone()[0]
        if count <= policy.exact_cap:
            return "exact"
    return plan


def summarize(samples):
    if not samples:
        return {"queries": 0, "p50ms": None, "p95ms": None, "p99ms": None}
    return dict(queries=len(samples), p50ms=percentile(samples, .5), p95ms=percentile(samples, .95),
                p99ms=percentile(samples, .99))


def reference(target, last, rounds, policy=SERVICE, previous=None):
    rng = random.Random(SEED + 1)
    metrics, queries = {}, {} if previous is None else previous
    labels = ("exact", *PLANS) if previous is None else PLANS
    with target.connect("reader") as db:
        session(db, policy)
        # Establish complete reference sets even when an exhaustive scan exceeds the online timeout.
        db.execute("SET statement_timeout='30s'")
        for case in FILTERS:
            runner.check()
            queries.setdefault(case, [])
            metrics[case] = {}
            samples = {plan: [] for plan in labels}
            decisions = {plan: [] for plan in labels}
            shortfalls = {plan: 0 for plan in PLANS}
            recalls = {plan: [] for plan in PLANS}
            for number in range(rounds):
                if number % 25 == 0:
                    runner.check()
                if previous is None:
                    filters = values(case, number)
                    vector = literal(rng, rng.randrange(32))
                else:
                    filters, vector, baseline = queries[case][number]
                for label in labels:
                    begin = time.perf_counter_ns()
                    plan = select(db, label, filters, policy) if label != "exact" else label
                    decisions[label].append((time.perf_counter_ns() - begin) / 1e6)
                    sql, params = query(plan, vector, filters, policy, reference_set=label == "exact")
                    if not number:
                        explain = db.execute("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON, TIMING OFF) " + sql, params)
                        root = explain.fetchone()[0][0]["Plan"]
                        indexes = sorted(set(indexes_used(root)))
                        if plan == "exact":
                            require(not any(i.startswith("semantic_float32_") or i.startswith("semantic_half_")
                                            for i in indexes), "Exact reference used HNSW")
                            if label != "exact" and policy.bounded_lookup and case != "empty" and last >= 100000:
                                require("unit_vector_g1_pkey" in indexes, "Expected bounded primary-key probe")
                        elif last >= 100000 and case in ("broad", "city", "budget"):
                            require(f"semantic_{plan}_g1" in indexes, f"{case}/{plan} did not use its HNSW index")
                        metrics[case][label] = dict(path=plan, firstExplainIndexes=indexes,
                                                    firstSharedHitBlocks=root.get("Shared Hit Blocks", 0),
                                                    firstSharedReadBlocks=root.get("Shared Read Blocks", 0))
                    start = time.perf_counter_ns()
                    rows = db.execute(sql, params).fetchall()
                    samples[label].append((time.perf_counter_ns() - start) / 1e6)
                    ids = check(rows, last, filters)
                    if label == "exact":
                        required = sum(1 for _ in islice((i for i in range(1, last + 1)
                                                          if eligible(i, *filters)), K))
                        require(len(ids) == required, "Incomplete reference set")
                        baseline = ids
                        queries[case].append((filters, vector, baseline))
                    elif baseline:
                        shortfalls[label] += int(len(ids) < len(baseline))
                        recalls[label].append(len(ids & baseline) / len(baseline))
                    else:
                        require(not ids, "Hits for empty reference")
            for label, times in samples.items():
                metrics[case][label].update(summarize(times))
                if label != "exact":
                    hits = recalls[label]
                    metrics[case][label].update(recallAt80=round(sum(hits)/len(hits), 6) if hits else None,
                                                empty=rounds - len(hits), shortfall=shortfalls[label],
                                                routingP95ms=percentile(decisions[label], .95))
            print("Checked recall", case, {p: metrics[case][p]["recallAt80"] for p in PLANS}, flush=True)
    return metrics, queries


def load(target, last, queries, label, concurrency, qps, seconds, policy=SERVICE):
    # Fixed arrival schedule. Count requests that have no slot immediately, without an unbounded backlog.
    results, pending = [], {}
    counts = {c: dict(offered=0, rejected=0, missed=0, timedOut=0) for c in LOAD_CASES}
    with ExitStack() as stack:
        available = []
        for _ in range(concurrency):
            db = stack.enter_context(target.connect("reader"))
            session(db, policy)
            available.append(db)
        pool = stack.enter_context(ThreadPoolExecutor(max_workers=concurrency))

        def request(connection, case, index, scheduled):
            filters, vector, baseline = queries[case][index]
            try:
                with connection.transaction():
                    connection.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
                    plan = select(connection, label, filters, policy)
                    rows = connection.execute(*query(plan, vector, filters, policy)).fetchall()
            except psycopg.errors.QueryCanceled:
                return case, None, None
            elapsed = (time.perf_counter() - scheduled) * 1000
            ids = check(rows, last, filters)
            return case, elapsed, len(ids & baseline) / len(baseline)

        def collect(drain=False):
            for task in list(pending):
                if drain or task.done():
                    case, ms, recall = task.result()
                    if ms is None:
                        counts[case]["timedOut"] += 1
                    else:
                        results.append((case, ms, recall))
                    available.append(pending.pop(task))

        start = time.perf_counter()
        for i in range(seconds * qps):
            case = LOAD_CASES[i % len(LOAD_CASES)]
            counts[case]["offered"] += 1
            scheduled = start + i / qps
            delay = scheduled - time.perf_counter()
            if delay > 0:
                time.sleep(delay)
            collect()
            if time.perf_counter() - scheduled >= 1 / qps:
                counts[case]["missed"] += 1
                continue
            if not available:
                counts[case]["rejected"] += 1
                continue
            db = available.pop()
            index = (i // len(LOAD_CASES)) % len(queries[case])
            pending[pool.submit(request, db, case, index, scheduled)] = db
        collect(True)
        elapsed = max(seconds, time.perf_counter() - start)
    for case in LOAD_CASES:
        times = [ms for c, ms, _ in results if c == case]
        recalls = [r for c, _, r in results if c == case]
        counts[case].update(summarize(times), recallAt80=round(sum(recalls)/len(recalls), 6) if recalls else None)
        require(sum(counts[case][k] for k in ("rejected", "missed", "timedOut", "queries")) ==
                counts[case]["offered"], "Missing load samples")
    return dict(**summarize([ms for _, ms, _ in results]), cases=counts, elapsedSeconds=round(elapsed, 3),
                achievedQps=round(len(results)/elapsed, 2), offered=seconds*qps,
                rejected=sum(x["rejected"] for x in counts.values()),
                missed=sum(x["missed"] for x in counts.values()), timedOut=sum(x["timedOut"] for x in counts.values()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rows", type=int, default=100000)
    parser.add_argument("--rounds", type=int, default=100)
    parser.add_argument("--seconds", type=int, default=20)
    parser.add_argument("--qps", type=int, default=100)
    parser.add_argument("--concurrency", type=int, default=4)
    parser.add_argument("--compare", action="store_true", help="Reuse the same graph to test filtered search policies")
    args = parser.parse_args()
    require(4096 <= args.rows <= 100000 and 5 <= args.rounds <= 200 and
            5 <= args.seconds <= 120 and 1 <= args.qps <= 250 and 1 <= args.concurrency <= 12,
            "Invalid local benchmark parameters")
    runner.check()
    pilot = Pilot()
    started = time.monotonic()
    output = dict(parameters=vars(args), queryShape="lateral-state", modelCalls=0, topK=K, dimensions=DIM, seed=SEED,
                  policy=asdict(SERVICE), efSearch=SERVICE.ef, scanLimit=12000,
                  exactFilterCap=SERVICE.exact_cap, hardFilterViolations=0)
    with isolated(pilot) as target:
        output["dataset"] = populate(target, args.rows)
        last = output["dataset"]["last"]
        queries = None
        for name, policy in {"service": SERVICE, **(COMPARISONS if args.compare else {})}.items():
            result = output if name == "service" else output.setdefault("experiments", {}).setdefault(
                name, {"policy": asdict(policy)})
            print("Policy", name, flush=True)
            result["quality"], queries = reference(target, last, args.rounds, policy, queries)
            result["load"] = {}
            for label in PLANS:
                runner.check()
                stats = load(target, last, queries, label, args.concurrency, args.qps, args.seconds, policy)
                result["load"][label] = stats
                print(name, label, "completed", stats["queries"], "QPS", stats["achievedQps"], flush=True)
    runner.check()
    output["elapsedSeconds"] = round(time.monotonic() - started, 2)
    lab.write_json(pilot.root / "load.json", output)
    print("Isolated load completed", pilot.scope, flush=True)


if __name__ == "__main__":
    try:
        main()
    except psycopg.Error as exc:
        raise SystemExit("Vector load stopped: " + type(exc).__name__ + " " + str(exc.sqlstate)) from None
