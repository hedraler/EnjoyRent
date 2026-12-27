"""PostgreSQL logical restore checks for a quiescent database. Never prints row values."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import time
from pathlib import Path

# pg_dump can emit a single array cast which PostgreSQL reparses as per-element
# casts. Normalize only literal enum lists, preserving their values, order and types.
_VARCHAR = r"'[A-Za-z0-9_-]+'::character varying"
_ARRAY_CAST = re.compile(r"\(ARRAY\[(" + _VARCHAR + r"(?:, " + _VARCHAR + r")*)\]\)::text\[\]")


def _definition(value):
    def expanded(match):
        return "ARRAY[" + ", ".join("(" + item + ")::text" for item in match[1].split(", ")) + "]"
    # PostgreSQL reparses the first BETWEEN in this exact promotion check into
    # two flat AND terms. Keep every identifier, comparison and bound significant.
    arrival = "(arrival_fen >= 0) AND (arrival_fen <= 100000000)"
    deal = "(deal_fen >= 0) AND (deal_fen <= 100000000)"
    if value == f"CHECK ((({arrival}) AND ({deal})))":
        return f"CHECK (({arrival} AND ({deal})))"
    return _ARRAY_CAST.sub(expanded, value)


def _digest(rows):
    digest = hashlib.sha256()
    count = 0
    for row in rows:
        data = json.dumps(row, ensure_ascii=False, separators=(",", ":")).encode()
        digest.update(len(data).to_bytes(8, "big") + data)
        count += 1
    return {"rows": count, "sha256": digest.hexdigest()}


def fingerprint(db):
    """No value or key is persisted, including Agent messages, personal data and vectors."""
    from psycopg import sql
    result = {"tables": {}, "sequences": {}, "objects": {}}
    with db.transaction():
        db.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
        db.execute("SET LOCAL TIME ZONE 'UTC'")
        db.execute("SET LOCAL search_path=public")
        tables = db.execute("""
            SELECT n.nspname,c.relname,ARRAY(
                SELECT a.attname::text FROM pg_constraint k
                CROSS JOIN LATERAL unnest(k.conkey) WITH ORDINALITY AS x(num,pos)
                JOIN pg_attribute a ON a.attrelid=c.oid AND a.attnum=x.num
                WHERE k.conrelid=c.oid AND k.contype='p' ORDER BY x.pos)
            FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname IN ('public','semantic') AND c.relkind IN ('r','p') AND NOT c.relispartition
            ORDER BY 1,2""").fetchall()
        if not tables:
            raise RuntimeError("Empty database is not a migration snapshot")
        for namespace, name, key in tables:
            table = sql.Identifier(namespace, name)
            order = (sql.SQL(",").join(sql.Identifier("t", col) for col in key)
                     if key else sql.SQL('to_jsonb(t)::text COLLATE "C"'))
            statement = sql.SQL("SELECT to_jsonb(t)::text FROM {} AS t ORDER BY {}").format(table, order)
            with db.cursor(name="manifest_rows") as cursor:
                cursor.itersize = 256
                cursor.execute(statement)
                result["tables"][namespace + "." + name] = _digest(cursor)
        for namespace, name in db.execute("""SELECT schemaname,sequencename FROM pg_sequences
                WHERE schemaname IN ('public','semantic') ORDER BY 1,2"""):
            values = db.execute(sql.SQL("SELECT last_value,is_called FROM {}")
                                .format(sql.Identifier(namespace, name))).fetchone()
            result["sequences"][namespace + "." + name] = list(values)
        catalogs = {
            "database": """SELECT pg_get_userbyid(d.datdba), d.datcollate, d.datctype,
                       pg_get_userbyid(p.grantee), p.privilege_type, p.is_grantable
                       FROM pg_database d CROSS JOIN LATERAL aclexplode(COALESCE(d.datacl,acldefault('d',d.datdba))) p
                       WHERE d.datname=current_database() ORDER BY 4,5,6""",
            "schema_acl": """SELECT n.nspname, pg_get_userbyid(n.nspowner), pg_get_userbyid(p.grantee),
                       p.privilege_type, p.is_grantable FROM pg_namespace n
                       CROSS JOIN LATERAL aclexplode(COALESCE(n.nspacl,acldefault('n',n.nspowner))) p
                       WHERE n.nspname IN ('public','semantic') ORDER BY 1,3,4,5""",
            "sequences": """SELECT schemaname,sequencename,data_type::text,start_value,min_value,
                       max_value,increment_by,cycle,cache_size FROM pg_sequences
                       WHERE schemaname IN ('public','semantic') ORDER BY 1,2""",
            "columns": """SELECT table_schema,table_name,ordinal_position,column_name,udt_name,
                       character_maximum_length,is_nullable,column_default,is_identity,identity_generation,
                       generation_expression FROM information_schema.columns
                       WHERE table_schema IN ('public','semantic') ORDER BY 1,2,3""",
            "relations": """SELECT n.nspname,c.relname,c.relkind,pg_get_userbyid(c.relowner),
                       pg_get_expr(c.relpartbound,c.oid) FROM pg_class c
                       JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname IN ('public','semantic')
                       AND c.relkind IN ('r','v','p','S') ORDER BY 1,2""",
            "constraints": """SELECT conrelid::regclass::text,conname,convalidated,pg_get_constraintdef(oid)
                       FROM pg_constraint WHERE connamespace IN ('public'::regnamespace,
                       to_regnamespace('semantic')) ORDER BY 1,2""",
            "triggers": """SELECT t.tgrelid::regclass::text,t.tgname,t.tgenabled,pg_get_triggerdef(t.oid)
                       FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
                       WHERE NOT t.tgisinternal AND c.relnamespace IN ('public'::regnamespace,
                       to_regnamespace('semantic')) ORDER BY 1,2""",
            "indexes": """SELECT indexrelid::regclass::text,indisvalid,indisready,pg_get_indexdef(indexrelid)
                       FROM pg_index i JOIN pg_class c ON c.oid=i.indrelid
                       WHERE c.relnamespace IN ('public'::regnamespace,to_regnamespace('semantic'))
                       ORDER BY 1""",
            "privileges": """SELECT table_schema,table_name,column_name,grantee,privilege_type,is_grantable
                       FROM information_schema.column_privileges
                       WHERE table_schema IN ('public','semantic') ORDER BY 1,2,3,4,5,6""",
            "grants": """SELECT c.oid::regclass::text, pg_get_userbyid(p.grantee), p.privilege_type, p.is_grantable
                       FROM pg_class c CROSS JOIN LATERAL aclexplode(c.relacl) p
                       WHERE c.relnamespace IN ('public'::regnamespace,to_regnamespace('semantic'))
                       ORDER BY 1,2,3,4""",
            "extensions": "SELECT extname,extversion FROM pg_extension ORDER BY extname",
            "functions": """SELECT p.oid::regprocedure::text,pg_get_userbyid(p.proowner),pg_get_functiondef(p.oid)
                       FROM pg_proc p WHERE p.prokind='f' AND p.prorettype='trigger'::regtype
                       AND p.pronamespace IN ('public'::regnamespace,to_regnamespace('semantic')) ORDER BY 1""",
        }
        for name, query in catalogs.items():
            rows = db.execute(query)
            if name in ("constraints", "indexes"):
                rows = ((*row[:-1], _definition(row[-1])) for row in rows)
            result["objects"][name] = _digest(rows)
    return result


def compare(expected, actual):
    if expected.keys() != actual.keys():
        raise RuntimeError("Snapshot sections differ")
    for group in actual:
        if expected[group] == actual[group]:
            continue
        mismatch = sorted(k for k in expected[group].keys() | actual[group].keys()
                          if expected[group].get(k) != actual[group].get(k))
        raise RuntimeError("Restore differences in " + group + ": " + ", ".join(mismatch[:5]))
    return {"relations": len(actual["tables"]), "rows": sum(v["rows"] for v in actual["tables"].values()),
            "sequences": len(actual["sequences"]), "catalogChecks": len(actual["objects"]), "differences": 0}


def rehearsal(pilot):
    """Only use the verified pilot container after its Java processes have stopped."""
    from psycopg import sql
    from pg_migrate import SERVICES
    pilot.check_ownership(complete=True)
    results = {}
    services = (*SERVICES, "agent") if "agent" in pilot.report else SERVICES
    for service in services:
        started = time.monotonic()
        with pilot.target(service) as target, target.connect() as source, target.connect("admin") as admin:
            before = fingerprint(source)
            destination = target.db + "_restored"
            identifier = sql.Identifier(destination)
            owner = target.db + "_owner"
            admin.execute(sql.SQL("CREATE DATABASE {} OWNER {} TEMPLATE template0 ENCODING 'UTF8'")
                          .format(identifier, sql.Identifier(owner)))
            admin.execute(sql.SQL("REVOKE ALL ON DATABASE {} FROM PUBLIC").format(identifier))
            # Database-level CONNECT is provisioned separately from pg_dump's object grants.
            roles = [owner, target.db]
            if service == "search":
                roles.append(target.db + "_reader")
            for role in roles:
                admin.execute(sql.SQL("GRANT CONNECT ON DATABASE {} TO {}")
                              .format(identifier, sql.Identifier(role)))
            archive = "/tmp/" + target.db + ".dump"
            command = (*pilot.compose, "exec", "-T", "postgres")
            pilot.docker(*command, "pg_dump", "-U", "postgres", "-Fc", "-d", target.db, "-f", archive)
            restore = time.monotonic()
            pilot.docker(*command, "pg_restore", "-U", "postgres", "--exit-on-error", "--single-transaction",
                         "-d", destination, archive)
            duration = time.monotonic() - restore
            with target._open(destination, owner, os.environ["MS_PG_OWNER_PASSWORD"]) as restored:
                result = compare(before, fingerprint(restored))
            # Catch accidental source writes between snapshot and dump.
            compare(before, fingerprint(source))
            results[service] = dict(result, restoreSeconds=round(duration,3),
                                    elapsedSeconds=round(time.monotonic()-started,3))
            print("Restore verified", service, flush=True)
    return results


def main():
    from pg_migrate import ENVIRONMENTS, SERVICES, from_args
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["capture", "verify"])
    parser.add_argument("--env", required=True, choices=ENVIRONMENTS)
    parser.add_argument("--service", required=True, choices=(*SERVICES, "agent"))
    parser.add_argument("--file", type=Path, required=True)
    args = parser.parse_args()
    target = from_args(args)
    with target.connect() as db:
        state = fingerprint(db)
    if args.action == "capture":
        with args.file.open("x", encoding="utf8") as file:
            json.dump({"database": target.db, "snapshot": state}, file, sort_keys=True, indent=2)
    else:
        expected = json.loads(args.file.read_text("utf8"))
        if expected["database"] != target.db:
            raise RuntimeError("Wrong source environment or service")
        print(json.dumps(compare(expected["snapshot"], state)))


if __name__ == "__main__":
    import psycopg
    try:
        main()
    except (KeyError, OSError, psycopg.Error, ValueError) as exc:
        raise SystemExit("Snapshot stopped: " + type(exc).__name__) from None
