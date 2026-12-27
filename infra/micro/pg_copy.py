"""Offline snapshot import and read-only verification for a single frozen service.

Always run against the current service database. Historical monolith snapshots aren't
inputs. The destination must be new. A repeat with the same snapshot ID only verifies.
"""
from __future__ import annotations

import argparse
import datetime as dt
import decimal
import hashlib
import json
import os
import re
import sqlite3
import tempfile
from contextlib import contextmanager
from pathlib import Path

import psycopg
import pymysql
from psycopg import sql
from psycopg.types.json import Jsonb

import pg_bucket
from pg_migrate import add_target, from_args, migrate, tables, verify

GENERATED = {"active_creator", "active_unit", "pending_user_id", "pending_applicant", "active_scope"}
CHUNK = 2048
HISTORY = "migration_history"
MANIFEST = """
CREATE TABLE pg_import_manifest (
    source_id text NOT NULL, relation_name text PRIMARY KEY, row_count bigint NOT NULL,
    key_digest char(64) NOT NULL, content_digest char(64) NOT NULL, next_id bigint,
    captured_at timestamptz NOT NULL DEFAULT clock_timestamp()
)"""


def mysql_identifier(value):
    if not re.fullmatch("[a-z][a-z0-9_]*", value):
        raise ValueError("Unexpected source identifier")
    return chr(96) + value + chr(96)


def source_connection(target):
    host = os.environ["MS_MYSQL_HOST"]
    tls = {}
    if target.env == "prod" or host != "127.0.0.1":
        tls = dict(ssl_ca=os.environ["MS_MYSQL_CA"], ssl_verify_cert=True, ssl_verify_identity=True)
    return pymysql.connect(host=host, port=int(os.environ["MS_MYSQL_PORT"]), database=target.db,
                           user=os.environ["MS_MYSQL_READER"], password=os.environ["MS_MYSQL_READER_PASSWORD"],
                           charset="utf8mb4", autocommit=True, connect_timeout=5, read_timeout=60, **tls)


@contextmanager
def frozen_source(source, target):
    with source.cursor() as c:
        c.execute("SELECT DATABASE(),@@log_bin,@@binlog_format,@@binlog_row_image,@@gtid_mode,@@binlog_expire_logs_seconds")
        db, log_bin, format_, image, gtid, retention = c.fetchone()
        if db != target.db:
            raise RuntimeError("Wrong MySQL source")
        print("MySQL preflight", db, dict(binlog=log_bin, format=format_, row_image=image,
                                         gtid=gtid, retention_seconds=retention))
        c.execute("SET SESSION time_zone='+00:00'")
        c.execute("SET SESSION information_schema_stats_expiry=0")
        c.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        c.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY")
    try:
        yield
    finally:
        source.rollback()


def canonical_json(value):
    # Avoid precision loss for numeric JSON amounts and treat 1, 1.0 and 1.00 alike.
    if isinstance(value, decimal.Decimal):
        if not value.is_finite():
            raise ValueError("Non-finite JSON value")
        if value.is_zero():
            return "0"
        raw = format(value, "f")
        return raw.rstrip("0").rstrip(".") if "." in raw else raw
    if isinstance(value, list):
        return "[" + ",".join(canonical_json(v) for v in value) + "]"
    if isinstance(value, dict):
        return "{" + ",".join(canonical_json(k) + ":" + canonical_json(value[k]) for k in sorted(value)) + "}"
    if isinstance(value, str) and "\x00" in value:
        raise ValueError("NUL cannot be represented in jsonb")
    return json.dumps(value, allow_nan=False, ensure_ascii=False, separators=(",", ":"))


def normalize(value, kind):
    if value is None:
        return None, None
    if kind == "jsonb":
        data = json.loads(value, parse_float=decimal.Decimal)
        text = canonical_json(data)
        return Jsonb(data, dumps=canonical_json), text
    if kind == "bool":
        if value not in (0, 1, False, True):
            raise ValueError("Unexpected boolean")
        return bool(value), bool(value)
    if isinstance(value, (bytes, memoryview, bytearray)):
        return bytes(value), bytes(value).hex()
    if isinstance(value, dt.datetime):
        utc = (value.replace(tzinfo=dt.timezone.utc) if value.tzinfo is None else value.astimezone(dt.timezone.utc))
        if utc.microsecond % 1000:
            raise ValueError("Unexpected submillisecond timestamp")
        return utc, utc.isoformat(timespec="milliseconds")
    if isinstance(value, dt.date):
        return value, value.isoformat()
    if isinstance(value, str) and "\x00" in value:
        raise ValueError("NUL cannot be represented in PostgreSQL text")
    return value, value


class Digests:
    """Disk-bound key ordering is identical across collations. No source row is written to disk."""
    def __init__(self, path):
        self.db = sqlite3.connect(path)
        self.db.execute("CREATE TABLE records (pk BLOB PRIMARY KEY, h BLOB NOT NULL) WITHOUT ROWID")

    def add(self, values, primary):
        key = hashlib.sha256(canonical_json([values[i] for i in primary]).encode()).digest()
        row = hashlib.sha256(canonical_json(values).encode()).digest()
        self.db.execute("INSERT INTO records VALUES(?,?)", (key, row))

    def finish(self):
        keys, data = hashlib.sha256(), hashlib.sha256()
        count = 0
        rows = self.db.execute("SELECT pk,h FROM records ORDER BY pk")
        while batch := rows.fetchmany(CHUNK):
            count += len(batch)
            k, h = hashlib.sha256(), hashlib.sha256()
            for key, digest in batch:
                k.update(len(key).to_bytes(4, "big") + key)
                h.update(digest)
            keys.update(k.digest())
            data.update(h.digest())
        self.db.execute("DELETE FROM records")
        self.db.commit()
        return count, keys.hexdigest(), data.hexdigest()

    def close(self):
        self.db.close()


def source_layout(source):
    with source.cursor() as cursor:
        cursor.execute("""
            SELECT TABLE_NAME,AUTO_INCREMENT,ENGINE FROM information_schema.tables
            WHERE table_schema=database() AND table_type='BASE TABLE' ORDER BY TABLE_NAME""")
        source_tables = {}
        for name, counter, engine in cursor:
            if engine != "InnoDB":
                raise RuntimeError("Non-transactional source: " + name)
            source_tables[name] = counter
        # MySQL 8.4 can report NULL for an uninitialized empty auto-increment table.
        # Check the actual table option before treating such a sequence as starting at 1.
        cursor.execute("""SELECT DISTINCT TABLE_NAME FROM information_schema.columns
            WHERE table_schema=database() AND extra LIKE '%auto_increment%'""")
        for (name,) in cursor.fetchall():
            if source_tables[name] is not None:
                continue
            cursor.execute("SHOW CREATE TABLE " + mysql_identifier(name))
            ddl = cursor.fetchone()[1]
            option = re.search(r"\bAUTO_INCREMENT=(\d+)\b", ddl)
            if option:
                source_tables[name] = int(option[1])
            elif "AUTO_INCREMENT" in ddl:
                cursor.execute("SELECT 1 FROM " + mysql_identifier(name) + " LIMIT 1")
                if cursor.fetchone() is None:
                    source_tables[name] = 1
        return source_tables


def shape(pg, source, name, *, loading=False):
    cols = pg.execute("""SELECT column_name,udt_name,is_identity FROM information_schema.columns
                       WHERE table_schema='public' AND table_name=%s ORDER BY ordinal_position""", (name,)).fetchall()
    names = [row[0] for row in cols]
    with source.cursor() as c:
        c.execute("SELECT column_name, extra FROM information_schema.columns WHERE table_schema=database() AND table_name=%s",
                  (name,))
        source_names = {col for col, extra in c if not (col in GENERATED and "GENERATED" in extra)}
        if name == "promotion_touch":
            # The bulk copy runs immediately after V001, before V005 creates the unique index.
            if loading and "click_id" in source_names and "click_id" not in names:
                pg.execute("ALTER TABLE promotion_touch ADD COLUMN click_id varchar(36)")
                cols.append(("click_id", "varchar", "NO"))
                names.append("click_id")
            elif "click_id" in names and "click_id" not in source_names:
                if pg.execute("SELECT EXISTS(SELECT FROM promotion_touch WHERE click_id IS NOT NULL)").fetchone()[0]:
                    raise RuntimeError("Unexpected click IDs in a legacy snapshot")
                cols = [row for row in cols if row[0] != "click_id"]
                names.remove("click_id")
        if set(names) != source_names:
            raise RuntimeError("Unmapped columns in " + name + ": " + str(set(names) ^ source_names))
        c.execute("""SELECT column_name FROM information_schema.key_column_usage
            WHERE table_schema=database() AND table_name=%s AND constraint_name='PRIMARY' ORDER BY ordinal_position""",
                  (name,))
        pk = [r[0] for r in c]
    pg_key = [row[0] for row in pg.execute("""
        SELECT a.attname FROM pg_index i CROSS JOIN LATERAL unnest(i.indkey) WITH ORDINALITY k(n,pos)
        JOIN pg_attribute a ON a.attnum=k.n AND a.attrelid=i.indrelid
        WHERE i.indrelid=to_regclass(%s) AND i.indisprimary ORDER BY k.pos""", ("public." + name,))]
    if not pk or pg_key != pk:
        raise RuntimeError("Primary key mismatch in " + name)
    return cols, [names.index(col) for col in pk]


def source_rows(source, cols, name, primary, digests, writer):
    columns = ",".join(mysql_identifier(k) for k, _, _ in cols)
    with source.cursor(pymysql.cursors.SSCursor) as cursor:
        cursor.execute("SELECT " + columns + " FROM " + mysql_identifier(name))
        for index, row in enumerate(cursor):
            try:
                pairs = [normalize(v, c[1]) for v, c in zip(row, cols, strict=True)]
                digests.add([p[1] for p in pairs], primary)
                if writer:
                    writer.write_row([p[0] for p in pairs])
            except (ValueError, TypeError, UnicodeError) as exc:
                raise RuntimeError(f"Unrepresentable row in {name} at position {index}") from exc
    return digests.finish()


def pg_rows(pg, cols, name, primary, digests, placement=None):
    if placement:
        key, routes, part = placement
        index = [col for col, _, _ in cols].index(key)
    fields = [sql.Identifier(k) + sql.SQL("::text" if kind == "jsonb" else "") for k, kind, _ in cols]
    with pg.cursor(name="verify_rows") as cursor:
        cursor.execute(sql.SQL("SELECT {} FROM {}").format(sql.SQL(",").join(fields), sql.Identifier(name)))
        while rows := cursor.fetchmany(CHUNK):
            for row in rows:
                if placement and routes[pg_bucket.bucket(row[index])] != part:
                    raise RuntimeError("Row is outside its mapped partition: " + name)
                digests.add([normalize(v, c[1])[1] for v, c in zip(row, cols, strict=True)], primary)
    return digests.finish()


def sequence(pg, table, cols, source_next, loading):
    ids = [c[0] for c in cols if c[2] == "YES"]
    if not ids:
        if source_next is not None:
            raise RuntimeError("Missing IDENTITY in " + table)
        return None
    if len(ids) != 1 or source_next is None:
        raise RuntimeError("Missing source high-water mark: " + table)
    field = ids[0]
    max_id = pg.execute(sql.SQL("SELECT coalesce(max({}),0) FROM {}")
                        .format(sql.Identifier(field), sql.Identifier(table))).fetchone()[0]
    next_id = max(int(source_next), max_id + 1)
    if not 0 < next_id < 2 ** 63:
        raise RuntimeError("Unsupported IDENTITY range: " + table)
    seq = pg.execute("SELECT pg_get_serial_sequence(%s,%s)", ("public." + table, field)).fetchone()[0]
    if loading:
        pg.execute("SELECT setval(%s::regclass,%s,false)", (seq, next_id))
    current, called = pg.execute(sql.SQL("SELECT last_value,is_called FROM {}")
                                .format(sql.Identifier(*seq.split(".")))).fetchone()
    if current + int(called) != next_id:
        raise RuntimeError("IDENTITY position differs: " + table)
    return next_id


def reconcile(pg, source, snapshot, loading=False):
    src = source_layout(source)
    dst = set(tables(pg))
    if HISTORY in src:
        src.pop(HISTORY)
        with source.cursor() as c:
            c.execute("SELECT version,checksum FROM migration_history ORDER BY version")
            history = list(c.fetchall())
        if loading:
            pg.execute("CREATE TABLE pg_mysql_history(version text PRIMARY KEY,checksum text NOT NULL)")
            with pg.cursor() as cur:
                cur.executemany("INSERT INTO pg_mysql_history VALUES(%s,%s)", history)
        if sorted(pg.execute("SELECT version,checksum FROM pg_mysql_history").fetchall()) != sorted(history):
            raise RuntimeError("Source migration history mismatch")
    # The initial release may predate the new async ES queue. No source events are synthesized.
    if "index_work" in dst and "index_generation" in src and "index_work" not in src:
        if pg.execute("SELECT EXISTS(SELECT FROM index_work)").fetchone()[0]:
            raise RuntimeError("Unexpected pending asynchronous work")
        dst.remove("index_work")
    if set(src) != dst:
        raise RuntimeError("Unexpected table set: " + str(set(src) ^ dst))
    shards = pg_bucket.placements(source, src)
    if loading:
        pg.execute(MANIFEST)
    result = {}
    with tempfile.TemporaryDirectory(prefix="enjoy-digest-") as temp:
        digests = Digests(Path(temp) / "ordered.db")
        try:
            for name, high_water in src.items():
                cols, pk = shape(pg, source, name, loading=loading)
                if loading:
                    fields = sql.SQL(",").join(sql.Identifier(c[0]) for c in cols)
                    statement = sql.SQL("COPY {} ({}) FROM STDIN").format(sql.Identifier(name), fields)
                    with pg.cursor() as c, c.copy(statement) as writer:
                        expected = source_rows(source, cols, name, pk, digests, writer)
                else:
                    expected = source_rows(source, cols, name, pk, digests, None)
                actual = pg_rows(pg, cols, name, pk, digests, shards.get(name))
                if actual != expected:
                    raise RuntimeError("Count, key set or content mismatch: " + name)
                next_id = sequence(pg, name, cols, high_water, loading)
                if loading:
                    pg.execute("""INSERT INTO pg_import_manifest
                          (source_id,relation_name,row_count,key_digest,content_digest,next_id)
                          VALUES (%s,%s,%s,%s,%s,%s)""", (snapshot, name, *actual, next_id))
                recorded = pg.execute("""SELECT row_count,key_digest,content_digest,next_id FROM pg_import_manifest
                            WHERE source_id=%s AND relation_name=%s""", (snapshot, name)).fetchone()
                if recorded != (*actual, next_id):
                    raise RuntimeError("Snapshot manifest differs: " + name)
                result[name] = actual[0]
        finally:
            digests.close()
    return result


def transfer(target, source, snapshot, *, load=False):
    if not re.fullmatch(r"[A-Za-z0-9_.-]{1,100}", snapshot) or snapshot == "empty":
        raise ValueError("Use an explicit frozen source identifier")
    with frozen_source(source, target):
        if load:
            migrate(target, snapshot, lambda pg: reconcile(pg, source, snapshot, True))
        with target.connect() as pg, pg.transaction():
            pg.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
            counts = reconcile(pg, source, snapshot)
        verify(target)
        return counts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    add_target(parser)
    parser.add_argument("action", choices=["load", "verify"])
    parser.add_argument("--snapshot", required=True)
    parser.add_argument("--frozen", action="store_true", help="All producers and consumers have been drained")
    args = parser.parse_args()
    if args.action == "load" and not args.frozen:
        parser.error("An offline import requires a frozen source")
    target = from_args(args)
    with source_connection(target) as source:
        counts = transfer(target, source, args.snapshot, load=args.action == "load")
        print(json.dumps({"db": target.db, "source": args.snapshot, "verified": counts}, sort_keys=True))


if __name__ == "__main__":
    try:
        main()
    except (KeyError, OSError, TypeError, ValueError, RuntimeError, sqlite3.Error,
            pymysql.MySQLError, psycopg.Error) as exc:
        # Driver exceptions can include row contents or connection credentials.
        message = str(exc) if type(exc) is RuntimeError else type(exc).__name__
        raise SystemExit("Frozen transfer stopped: " + message) from None
