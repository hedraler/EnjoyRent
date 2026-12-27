"""Owner-only generation management. No public route can create, switch or delete a generation."""
import argparse
from psycopg import sql
from pg_migrate import Target, ENVIRONMENTS, from_args

MODEL = "text-embedding-v4"
TEMPLATE = "rent-v1"


def names(generation):
    if type(generation) is not int or not 0 < generation < 2**63:
        raise ValueError("Invalid generation")
    return tuple(sql.Identifier("semantic", f"{table}_g{generation}") for table in ("unit_state", "unit_vector"))


def prepare(target: Target, generation: int):
    state, vectors = names(generation)
    with target.connect() as db, db.transaction():
        if db.execute("""INSERT INTO semantic.generation(generation,environment,model,dimensions,template)
                VALUES(%s,%s,%s,1024,%s) ON CONFLICT(generation) DO NOTHING RETURNING generation""",
                      (generation, target.env, MODEL, TEMPLATE)).fetchone() is None:
            raise RuntimeError("Generation already exists. Resume it or choose another number.")
        for table, parent in [(state, "unit_state"), (vectors, "unit_vector")]:
            db.execute(sql.SQL("CREATE TABLE {} PARTITION OF {} FOR VALUES IN ({})")
                       .format(table, sql.Identifier("semantic", parent), sql.Literal(generation)))


def index_ready(db, generation, precision):
    """Return False only for an absent index. Refuse a broken or differently defined namesake."""
    names(generation)
    if precision == "exact":
        return True
    opclass = {"float32": "vector_cosine_ops", "half": "halfvec_cosine_ops"}[precision]
    name = f"semantic.semantic_{precision}_g{generation}"
    row = db.execute("""
        SELECT i.indisready AND i.indisvalid AND i.indislive AND i.indpred IS NULL
               AND i.indnatts=1 AND am.amname='hnsw' AND op.opcname=%s
               AND i.indrelid=to_regclass(%s) AND EXISTS (
                 SELECT 1 FROM pg_inherits p WHERE p.inhrelid=i.indrelid
                 AND p.inhparent='semantic.unit_vector'::regclass),
               a.attname,pg_get_expr(i.indexprs,i.indrelid,true)
        FROM pg_class c LEFT JOIN pg_index i ON i.indexrelid=c.oid
        LEFT JOIN pg_am am ON am.oid=c.relam
        LEFT JOIN pg_opclass op ON op.oid=i.indclass[0]
        LEFT JOIN pg_attribute a ON a.attrelid=i.indrelid AND a.attnum=i.indkey[0]
        WHERE c.oid=to_regclass(%s)
        """, (opclass, f"semantic.unit_vector_g{generation}", name)).fetchone()
    if row is None:
        return False
    valid, column, expression = row
    matches = (column == "embedding" and expression is None if precision == "float32" else
               column is None and expression in ("embedding::halfvec(1024)", "(embedding::halfvec(1024))"))
    if not valid or not matches:
        raise RuntimeError("Invalid or incompatible vector index: " + name)
    return True


def require_index(db, generation, precision):
    if not index_ready(db, generation, precision):
        raise RuntimeError(f"Missing {precision} HNSW index for generation {generation}")


def build_index(target, generation, precision):
    _, vectors = names(generation)
    expression = {"float32": "embedding vector_cosine_ops",
                  "half": "(embedding::halfvec(1024)) halfvec_cosine_ops"}[precision]
    name = f"semantic_{precision}_g{generation}"
    with target.connect() as db:
        if not db.execute("SELECT pg_try_advisory_lock(hashtextextended(%s,0))",
                          ("semantic.index:" + target.db,)).fetchone()[0]:
            raise RuntimeError("Another index build is running")
        if index_ready(db, generation, precision):
            return
        db.execute(sql.SQL("CREATE INDEX CONCURRENTLY {} ON {} USING hnsw ({}) WITH (m=16,ef_construction=128)")
                   .format(sql.Identifier(name), vectors, sql.SQL(expression)))
        require_index(db, generation, precision)
        db.execute(sql.SQL("ANALYZE {}").format(vectors))


def report(db, generation):
    row = db.execute("""
      SELECT g.phase,g.scanned,g.cursor_id,g.region_version,
        (SELECT count(*) FROM semantic.task WHERE generation=g.generation),
        (SELECT count(*) FROM semantic.refresh WHERE generation=g.generation),
        (SELECT count(*) FROM semantic.unit_state WHERE generation=g.generation AND tombstone),
        (SELECT count(*) FROM semantic.unit_vector WHERE generation=g.generation),
        (SELECT count(*) FROM semantic.unit_state s LEFT JOIN semantic.unit_vector v
             USING(generation,unit_id) WHERE s.generation=g.generation AND
             (s.tombstone AND v.unit_id IS NOT NULL OR NOT s.tombstone AND
             (s.doc_key IS NULL OR s.content_key IS DISTINCT FROM v.content_key))),
        (SELECT count(*) FROM index_work WHERE kind='units'),
        (SELECT count(*) FROM index_work WHERE kind='units' AND failures>=20),
        (SELECT count(*) FROM (
            SELECT city,district,bucket,units FROM semantic.region
              WHERE generation=g.generation AND units>0
          ) r FULL JOIN (
            SELECT city,district,(unit_id %% 32)::smallint AS bucket,count(*) AS units
            FROM semantic.unit_state WHERE generation=g.generation AND NOT tombstone AND doc_key IS NOT NULL
            GROUP BY city,district,(unit_id %% 32)::smallint
          ) s USING(city,district,bucket) WHERE r.units IS DISTINCT FROM s.units)
      FROM semantic.generation g WHERE generation=%s""", (generation,)).fetchone()
    if not row:
        raise RuntimeError("No such generation")
    return dict(zip(("phase", "scanned", "cursor", "region_version", "tasks", "refresh", "deleted",
                     "vectors", "inconsistent", "es_pending", "es_failed", "region_errors"), row, strict=True))


def _validated_live(db, generation, environment):
    # One coherent reference snapshot. Neither scan holds locks that block normal DML.
    db.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
    summary = report(db, generation)
    if not summary["scanned"] or any(summary[k] for k in
            ("tasks", "refresh", "inconsistent", "es_pending", "region_errors")):
        raise RuntimeError("Projection incomplete or region counts differ")
    if not db.execute("""SELECT 1 FROM semantic.generation WHERE generation=%s
            AND environment=%s AND phase IN ('FILLING','READY') AND model=%s AND template=%s
            AND dimensions=1024""", (generation, environment, MODEL, TEMPLATE)).fetchone():
        raise RuntimeError("Generation does not belong to this deployment")
    live = db.execute("SELECT generation FROM index_generation WHERE kind='units' AND phase='LIVE'").fetchall()
    # ES may display a rented unit. Semantic retrieval must never expose a unit hidden in ES.
    if len(live) != 1 or db.execute("""
        SELECT EXISTS (
            SELECT 1 FROM (SELECT unit_id,revision,tombstone FROM semantic.unit_state WHERE generation=%s) s
            FULL JOIN (SELECT object_id,version,visible FROM index_checkpoint WHERE generation=%s) e
              ON s.unit_id=e.object_id
            WHERE s.revision IS DISTINCT FROM e.version OR (NOT e.visible AND NOT s.tombstone))
        """, (generation, live[0][0])).fetchone()[0]:
        raise RuntimeError("ES and semantic revision or visibility sets differ")
    return live[0][0]


def select_slot(target, generation, slot, expected, *, plan):
    """Validate without blocking writers, then compare and swap in a short separate transaction."""
    names(generation)
    if slot not in ("active", "shadow") or type(expected) is not int or expected < 0:
        raise ValueError("Invalid slot or expected generation")
    with target.connect() as db:
        with db.transaction():
            live = _validated_live(db, generation, target.env)
        with db.transaction():
            db.execute("SELECT pg_advisory_xact_lock(hashtextextended('semantic.activation',0))")
            current = db.execute("SELECT generation FROM semantic.active_generation WHERE slot=%s FOR UPDATE",
                                 (slot,)).fetchone()
            if (current[0] if current else 0) != expected:
                raise RuntimeError("Active generation changed")
            require_index(db, generation, plan)
            # New work, refresh completion and vector commits all mutate one of these queues in
            # the same transaction. Fail fast on in-flight work. Never hold these locks for a scan.
            db.execute("""LOCK TABLE index_generation,index_work,semantic.task,semantic.refresh
                          IN SHARE MODE NOWAIT""")
            if db.execute("""SELECT generation FROM index_generation
                    WHERE kind='units' AND phase='LIVE'""").fetchall() != [(live,)] or db.execute("""
                    SELECT EXISTS(SELECT 1 FROM index_work WHERE kind='units')
                    OR EXISTS(SELECT 1 FROM semantic.refresh WHERE generation=%s)
                    OR EXISTS(SELECT 1 FROM semantic.task WHERE generation=%s)
                    """, (generation, generation)).fetchone()[0]:
                raise RuntimeError("Projection changed during validation. Retry after catch-up.")
            if db.execute("""UPDATE semantic.generation SET phase='READY'
                    WHERE generation=%s AND environment=%s AND scanned AND phase IN ('FILLING','READY')
                      AND model=%s AND template=%s AND dimensions=1024""",
                          (generation, target.env, MODEL, TEMPLATE)).rowcount != 1:
                raise RuntimeError("Unusable generation")
            db.execute("""INSERT INTO semantic.active_generation(slot,generation) VALUES(%s,%s)
                         ON CONFLICT(slot) DO UPDATE SET generation=EXCLUDED.generation,changed_at=clock_timestamp()""",
                       (slot, generation))
            return {"slot": slot, "before": expected, "after": generation}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env", choices=ENVIRONMENTS, required=True)
    parser.add_argument("action", choices=["prepare","status","float32","half","shadow","active"])
    parser.add_argument("generation", type=int)
    parser.add_argument("--expected", type=int, help="Previous generation, zero iff the slot is new")
    parser.add_argument("--plan", choices=["exact", "float32", "half"], help="Query plan for the new slot")
    args = parser.parse_args()
    args.service = "search"
    target = from_args(args)
    if args.action == "prepare":
        prepare(target,args.generation)
    elif args.action in ("float32","half"):
        build_index(target,args.generation,args.action)
    elif args.action in ("shadow","active"):
        if args.expected is None or args.plan is None:
            parser.error("Pointer changes require --expected and --plan")
        print(select_slot(target, args.generation, args.action, args.expected, plan=args.plan))
    with target.connect() as db:
        print(report(db,args.generation))


if __name__ == "__main__":
    main()
