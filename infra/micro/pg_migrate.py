"""PostgreSQL service databases. No reset, no automatic source switch, no MySQL DDL reuse.

Provision with a cluster administrator once. Run migrations over a dedicated owner
connection. Supply secrets through the process environment or an external secret store.
"""
from __future__ import annotations

import argparse
import hashlib
import os
import re
from dataclasses import dataclass
from pathlib import Path

import psycopg
from psycopg import sql

BACKEND = Path(__file__).resolve().parents[2] / "backend"
SERVICES = ("search", "message", "promotion", "user", "property", "wallet", "trade")
ENVIRONMENTS = ("dev", "test", "exercise", "bench", "prod")
IMMUTABLE = {"operation_event", "deposit_transaction", "deposit_entry", "rent_payment",
             "wallet_entry", "wallet_transaction"}
HISTORY = """
CREATE TABLE IF NOT EXISTS public.pg_migration_history (
    version text PRIMARY KEY, checksum char(64) NOT NULL, source_id text NOT NULL,
    installed_at timestamptz NOT NULL DEFAULT clock_timestamp(), installed_by name NOT NULL DEFAULT current_user
)"""
LOG = """
CREATE TABLE IF NOT EXISTS public.pg_migration_run (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    version text NOT NULL, checksum char(64) NOT NULL, source_id text NOT NULL,
    success boolean NOT NULL, error_code text, finished_at timestamptz NOT NULL DEFAULT clock_timestamp()
)"""
META = {"pg_migration_history", "pg_migration_run", "pg_import_manifest", "pg_mysql_history"}


@dataclass(frozen=True)
class Target:
    env: str
    service: str
    host: str = "127.0.0.1"
    port: int = 25432
    sslmode: str = "verify-full"

    def __post_init__(self):
        if self.env not in ENVIRONMENTS or self.service not in (*SERVICES, "agent"):
            raise ValueError("Unknown environment or service")
        if not 1 <= self.port <= 65535 or not self.host or "," in self.host:
            raise ValueError("A single direct PostgreSQL endpoint is required")
        if self.sslmode != "verify-full" and not (
                self.sslmode == "disable" and self.env != "prod" and self.host == "127.0.0.1"):
            raise ValueError("TLS certificate validation is mandatory for remote connections")

    @property
    def db(self):
        return f"ms_{self.env}_{self.service}"

    @property
    def scripts(self):
        return BACKEND / ("enjoy-" + self.service) / "src/main/resources/db/postgresql/migration"

    def connect(self, role="owner"):
        if role not in ("owner", "admin", "reader", "app"):
            raise ValueError("Invalid role")
        admin = role == "admin"
        name = os.environ.get("MS_PG_ADMIN", "postgres") if admin else self.db + (
            "" if role == "app" else "_" + role)
        key = "MS_PG_PASSWORD" if role == "app" else f"MS_PG_{role.upper()}_PASSWORD"
        return self._open("postgres" if admin else self.db, name, os.environ[key])

    def _open(self, db, user, password):
        conn = psycopg.connect(host=self.host, port=self.port, user=user, password=password,
                               dbname=db, sslmode=self.sslmode, connect_timeout=5, autocommit=True,
                               options="-c timezone=UTC -c lock_timeout=5000 -c search_path=public",
                               application_name="enjoy-ownership-migration")
        if conn.info.server_version < 180000 or conn.execute(
                "SELECT current_database(),current_user").fetchone() != (db, user):
            conn.close()
            raise RuntimeError("PostgreSQL version, database or role mismatch")
        return conn


def provision(target: Target):
    """Provision a fresh database or verify existing ownership, without rotating credentials."""
    db = target.db
    roles = {db + "_owner": os.environ["MS_PG_OWNER_PASSWORD"], db: os.environ["MS_PG_PASSWORD"]}
    if target.service == "search":
        roles[db + "_reader"] = os.environ["MS_PG_READER_PASSWORD"]
    if len(set(roles.values())) != len(roles) or any(not password for password in roles.values()):
        raise ValueError("Distinct non-empty credentials required")
    with target.connect("admin") as admin:
        if not admin.execute("SELECT pg_try_advisory_lock(hashtextextended(%s,0))",
                             ("provision:" + db,)).fetchone()[0]:
            raise RuntimeError("Another provisioning task is active")
        owner = admin.execute("SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname=%s",
                              (db,)).fetchone()
        if owner and owner != (db + "_owner",):
            raise RuntimeError("Refusing to change an unrelated database")
        for role, password in roles.items():
            existing = admin.execute("""
                SELECT rolcanlogin AND NOT (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)
                    AND NOT EXISTS (SELECT 1 FROM pg_auth_members WHERE member=r.oid)
                FROM pg_roles r WHERE rolname=%s""", (role,)).fetchone()
            if existing and existing != (True,):
                raise RuntimeError("Unexpected privileges on service role")
            if not existing:
                admin.execute(sql.SQL("CREATE ROLE {} LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD {}")
                              .format(sql.Identifier(role), sql.Literal(password)))
        if not owner:
            admin.execute(sql.SQL("CREATE DATABASE {} WITH OWNER {} TEMPLATE template0 ENCODING 'UTF8'")
                          .format(sql.Identifier(db), sql.Identifier(db + "_owner")))
        admin.execute(sql.SQL("REVOKE ALL ON DATABASE {} FROM PUBLIC").format(sql.Identifier(db)))
        for role in roles:
            admin.execute(sql.SQL("GRANT CONNECT ON DATABASE {} TO {}")
                          .format(sql.Identifier(db), sql.Identifier(role)))
        if target.service == "search":
            with target._open(db, admin.info.user, os.environ["MS_PG_ADMIN_PASSWORD"]) as search:
                search.execute("CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public VERSION '1.0.0'")
                if search.execute("""SELECT extversion,nspname FROM pg_extension
                        JOIN pg_namespace ON extnamespace=pg_namespace.oid WHERE extname='vector'""").fetchone() != (
                            "1.0.0", "public"):
                    raise RuntimeError("Unexpected pgvector version or schema")


def tables(conn, schema="public"):
    return [row[0] for row in conn.execute("""
        SELECT tablename FROM pg_catalog.pg_tables WHERE schemaname=%s ORDER BY tablename
        """, (schema,)) if row[0] not in META]


def permissions(conn, target):
    app = sql.Identifier(target.db)
    reader = sql.Identifier(target.db + "_reader")
    for schema in ["public"] + (["semantic"] if target.service == "search" else []):
        namespace = sql.Identifier(schema)
        if not conn.execute("SELECT to_regnamespace(%s)", (schema,)).fetchone()[0]:
            continue
        conn.execute(sql.SQL("REVOKE CREATE ON SCHEMA {} FROM PUBLIC").format(namespace))
        conn.execute(sql.SQL("GRANT USAGE ON SCHEMA {} TO {}").format(namespace, app))
        if target.service == "search":
            conn.execute(sql.SQL("GRANT USAGE ON SCHEMA {} TO {}").format(namespace, reader))
        for table in tables(conn, schema):
            name = sql.Identifier(schema, table)
            rights = "SELECT, INSERT" if table in IMMUTABLE else "SELECT, INSERT, UPDATE, DELETE"
            if schema == "semantic" and table in {"generation", "active_generation", "region"}:
                rights = "SELECT"
            if schema == "semantic" and table.startswith(("unit_state_g", "unit_vector_g")):
                # Access partitions through the fixed, parameterized parent relations only.
                continue
            conn.execute(sql.SQL("REVOKE ALL ON TABLE {} FROM {}").format(name, app))
            conn.execute(sql.SQL("GRANT {} ON TABLE {} TO {}").format(sql.SQL(rights), name, app))
            if schema == "semantic" and table == "generation":
                conn.execute(sql.SQL("GRANT UPDATE(cursor_id,scanned) ON TABLE {} TO {}")
                             .format(name, app))
            if target.service == "search":
                conn.execute(sql.SQL("REVOKE ALL ON TABLE {} FROM {}").format(name, reader))
                if table in {"index_generation", "index_checkpoint", "unit_state", "unit_vector",
                             "generation", "active_generation", "region"}:
                    conn.execute(sql.SQL("GRANT SELECT ON TABLE {} TO {}").format(name, reader))
        # Only application identity sequences. Keep migration history and administration private.
        for table, seq in conn.execute("""
                SELECT t.relname,s.relname FROM pg_class s JOIN pg_namespace n ON s.relnamespace=n.oid
                JOIN pg_depend d ON d.objid=s.oid AND d.classid='pg_class'::regclass AND d.deptype IN ('a','i')
                JOIN pg_class t ON t.oid=d.refobjid WHERE n.nspname=%s AND s.relkind='S'""", (schema,)):
            if table not in META:
                conn.execute(sql.SQL("GRANT USAGE ON SEQUENCE {} TO {}").format(sql.Identifier(schema, seq), app))

    # Runtime checks can compare deployed migration hashes without receiving owner credentials.
    conn.execute("""CREATE OR REPLACE VIEW public.pg_release_history AS
                    SELECT version,checksum,source_id FROM public.pg_migration_history""")
    conn.execute(sql.SQL("GRANT SELECT ON public.pg_release_history TO {}").format(app))


def versioned_scripts(target):
    if target.service == "agent":
        raise ValueError("Use rent-agent backend.pg_storage for the independent agent schema")
    scripts = {}
    for path in sorted(target.scripts.glob("V*.sql")):
        if not re.fullmatch(r"V\d{3}__[a-z0-9_]+", path.stem):
            raise ValueError(f"Invalid migration filename: {path.name}")
        version = path.stem.split("__")[0]
        if version in scripts:
            raise ValueError("Duplicate migration number: " + version)
        body = path.read_text(encoding="utf-8")
        scripts[version] = path.stem, hashlib.sha256(body.encode()).hexdigest(), body
    if not scripts or "V001" not in scripts:
        raise RuntimeError("No PostgreSQL migrations found")
    return list(scripts.values())


def migrate(target: Target, source_id="empty", populate=None):
    """An optional frozen data loader runs with the first table DDL, before FKs and triggers."""
    if not re.fullmatch(r"[a-zA-Z0-9_./:-]{1,128}", source_id):
        raise ValueError("Invalid source identifier")
    scripts = versioned_scripts(target)
    applied = []
    with target.connect() as conn:
        if not conn.execute("SELECT pg_try_advisory_lock(hashtextextended(%s,0))",
                            ("migration:" + target.db,)).fetchone()[0]:
            raise RuntimeError("Migration already in progress")
        if not conn.execute("SELECT to_regclass('public.pg_migration_history')").fetchone()[0] and tables(conn):
            raise RuntimeError("An unversioned destination is not empty")
        conn.execute(HISTORY)
        conn.execute(LOG)
        history = conn.execute("SELECT version,checksum,source_id FROM pg_migration_history ORDER BY version").fetchall()
        if [(v, h) for v, h, _ in history] != [(v, h) for v, h, _ in scripts[:len(history)]]:
            raise RuntimeError("Migration version or checksum mismatch")
        if populate and history and (history[0][2] != source_id or source_id == "empty"):
            raise RuntimeError("Cannot import over an initialized database")
        for name, digest, statement in scripts[len(history):]:
            try:
                with conn.transaction():
                    conn.execute(statement, prepare=False)
                    if name.startswith("V001__") and populate:
                        populate(conn)
                    conn.execute("INSERT INTO pg_migration_history(version,checksum,source_id) VALUES(%s,%s,%s)",
                                 (name, digest, source_id))
                    conn.execute("INSERT INTO pg_migration_run(version,checksum,source_id,success) VALUES(%s,%s,%s,true)",
                                 (name, digest, source_id))
                applied.append(name)
            except Exception as exc:
                conn.execute("""INSERT INTO pg_migration_run(version,checksum,source_id,success,error_code)
                                VALUES(%s,%s,%s,false,%s)""",
                             (name, digest, source_id, getattr(exc, "sqlstate", None) or type(exc).__name__))
                raise
        with conn.transaction():
            permissions(conn, target)
    return applied


def verify(target: Target):
    with target.connect() as conn:
        rows = conn.execute("SELECT version,checksum FROM pg_migration_history ORDER BY version").fetchall()
        if [(v, h) for v, h, _ in versioned_scripts(target)] != rows:
            raise RuntimeError("PostgreSQL migration history inconsistent")
        if conn.execute("""SELECT count(*) FROM pg_index i JOIN pg_class c ON i.indrelid=c.oid
                JOIN pg_namespace n ON c.relnamespace=n.oid
                WHERE n.nspname IN ('public','semantic') AND NOT i.indisvalid""").fetchone()[0]:
            raise RuntimeError("Invalid index")
        names = tables(conn)
        if conn.execute("""SELECT count(*) FROM pg_constraint WHERE connamespace IN
                           ('public'::regnamespace,to_regnamespace('semantic'))
                           AND (NOT convalidated OR NOT conenforced)""").fetchone()[0]:
            raise RuntimeError("Disabled or unvalidated constraint")
        if conn.execute("""SELECT EXISTS(SELECT 1 FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
                        WHERE c.relnamespace IN ('public'::regnamespace,to_regnamespace('semantic'))
                        AND t.tgenabled NOT IN ('O','A'))""").fetchone()[0]:
            raise RuntimeError("Disabled trigger")
        triggers = conn.execute("""SELECT count(*) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
                WHERE NOT t.tgisinternal AND c.relnamespace='public'::regnamespace AND t.tgenabled!='D'""").fetchone()[0]
    with target.connect("app") as app:
        if app.execute("""SELECT has_schema_privilege('public','CREATE')
                          OR has_table_privilege('pg_migration_history','UPDATE,INSERT,DELETE,TRUNCATE')
                          OR has_table_privilege('operation_event','UPDATE,DELETE,TRUNCATE')
                          OR NOT has_table_privilege('operation_event','INSERT')""").fetchone()[0]:
            raise RuntimeError("Unexpected application role privileges")
        if any(app.execute("SELECT has_table_privilege(%s,'UPDATE,DELETE,TRUNCATE')", (name,)).fetchone()[0]
               for name in set(names) & IMMUTABLE):
            raise RuntimeError("Immutable history must be append-only")
    if target.service == "search":
        with target.connect("reader") as reader:
            if reader.execute("""SELECT EXISTS (
                    SELECT FROM pg_class WHERE relkind IN ('r','p') AND relnamespace IN (
                        SELECT oid FROM pg_namespace WHERE nspname IN ('public','semantic'))
                    AND (has_table_privilege(oid,'INSERT,UPDATE,DELETE,TRUNCATE') OR
                         has_any_column_privilege(oid,'INSERT,UPDATE')))
                    OR has_schema_privilege('public','CREATE')
                    OR has_schema_privilege('semantic','CREATE')
                    OR NOT has_table_privilege('index_generation','SELECT')""").fetchone()[0]:
                raise RuntimeError("Invalid search reader privileges")
    return {"database": target.db, "tables": len(names), "triggers": triggers, "migrations": len(rows)}


def add_target(parser):
    parser.add_argument("--env", required=True, choices=ENVIRONMENTS)
    parser.add_argument("--service", required=True, choices=SERVICES)


def from_args(args):
    return Target(args.env, args.service, os.getenv("MS_PG_HOST", "127.0.0.1"),
                  int(os.getenv("MS_PG_PORT", "25432")), os.getenv("MS_PG_SSLMODE", "verify-full"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env", required=True, choices=ENVIRONMENTS)
    parser.add_argument("--service", required=True, choices=(*SERVICES, "agent"))
    parser.add_argument("action", choices=["provision", "install", "verify"])
    args = parser.parse_args()
    target = from_args(args)
    if args.action == "provision":
        provision(target)
    elif target.service == "agent":
        parser.error("Use rent-agent backend.pg_storage to install or verify the agent schema")
    elif args.action == "install":
        print(target.db, migrate(target))
    else:
        print(verify(target))


if __name__ == "__main__":
    try:
        main()
    except (KeyError, OSError, ValueError, RuntimeError, psycopg.Error) as exc:
        # A server error can contain the CREATE ROLE statement or source row values.
        reason = str(exc) if type(exc) is RuntimeError else type(exc).__name__
        raise SystemExit("PostgreSQL migration stopped: " + reason) from None
