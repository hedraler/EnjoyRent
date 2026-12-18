"""Small local data snapshots. Backup payloads contain no executable SQL or tokens."""
from __future__ import annotations

import base64
from collections import defaultdict
from datetime import date, datetime, timezone
import gzip
import hashlib
import json
from pathlib import Path
import re
import secrets

from common import admin, connect, DatabaseError, grant_name, LOCAL, ROOT, SQL
from protection import protect
from schema import source
from verification import check_foreign_keys, check_schema, LOCK, signatures, verify_data

FORMAT = "enjoy-rent-local-v1"
FILE_KEY = re.compile(r"(private|public)/[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}\.(jpg|png)")


def schema_digest(*, legacy=False):
    # Preserve the first shipped archive's digest, including its canonical LF whitespace.
    manifest = (LOCK.read_text(encoding="utf8") if legacy else
                json.dumps(signatures(), sort_keys=True, separators=(",", ":")))
    return hashlib.sha256(manifest.encode()).hexdigest()


def event_definitions(*, legacy=False):
    # The old view stays in migrate_phase4 for historical snapshots and mixed-version upgrades.
    ddl = source(legacy=legacy)
    triggers = re.findall(r"(?ms)^CREATE TRIGGER\b.*?;", ddl)
    views = re.findall(r"(?ms)^CREATE (?:OR REPLACE )?VIEW\b.*?;", ddl)
    if len(triggers) != (18 if legacy else 19) or len(views) != (1 if legacy else 2):
        raise DatabaseError("Review the trigger/view plan for this schema version.")
    return "\n".join([*triggers, views[-1]])


def layout(cur):
    columns, keys = defaultdict(list), defaultdict(list)
    cur.execute("""SELECT c.TABLE_NAME,c.COLUMN_NAME FROM information_schema.COLUMNS c
        JOIN information_schema.TABLES t USING(TABLE_SCHEMA,TABLE_NAME)
        WHERE c.TABLE_SCHEMA=DATABASE() AND t.TABLE_TYPE='BASE TABLE' AND c.GENERATION_EXPRESSION=''
        ORDER BY c.TABLE_NAME,c.ORDINAL_POSITION""")
    for table, column in cur.fetchall():
        columns[table].append(column)
    cur.execute("""SELECT TABLE_NAME,COLUMN_NAME FROM information_schema.KEY_COLUMN_USAGE
        WHERE TABLE_SCHEMA=DATABASE() AND CONSTRAINT_NAME='PRIMARY' ORDER BY TABLE_NAME,ORDINAL_POSITION""")
    for table, column in cur.fetchall():
        keys[table].append(column)
    if not columns or set(columns) != set(keys):
        raise DatabaseError("Every snapshot table requires a primary key.")
    return columns, keys


def quoted(names):
    return ",".join("`" + n + "`" for n in names)


def scalar(value):
    if isinstance(value, datetime):
        return value.isoformat(sep=" ")
    if isinstance(value, date):
        return value.isoformat()
    if value is None or isinstance(value, (str, int)):
        return value
    raise DatabaseError("Review snapshot format for the new SQL type.")


def read_tables(cur):
    columns, keys = layout(cur)
    result = {}
    for table, names in columns.items():
        cur.execute(f"SELECT {quoted(names)} FROM `{table}` ORDER BY {quoted(keys[table])}")
        result[table] = {"columns": names, "rows": [[scalar(v) for v in row] for row in cur.fetchall()]}
    return result


def file_hashes(tables):
    meta = tables["file_object"]
    for row in meta["rows"]:
        item = dict(zip(meta["columns"], row, strict=True))
        if item["status"] == "READY":
            key = item["storage_key"]
            if not FILE_KEY.fullmatch(key):
                raise DatabaseError("Unexpected file key. Refusing to read outside the local upload store.")
            yield key, item["sha256"]


def upload_store(cfg, test):
    storage = LOCAL / "test-uploads" if test else ROOT / cfg["FILE_STORAGE_ROOT"]
    if not storage.resolve().is_relative_to((ROOT / ".local").resolve()):
        raise DatabaseError("Backup includes only the project's local development upload store.")
    return storage.resolve()


def read_uploads(tables, store):
    files = {}
    for key, digest in file_hashes(tables):
        path = store / key
        if path.resolve() != path or not path.is_file():
            raise DatabaseError("Missing or linked READY upload. Keep the old files and inspect the store.")
        content = path.read_bytes()
        if hashlib.sha256(content).hexdigest() != digest:
            raise DatabaseError("A READY upload failed its SHA-256 check.")
        files[key] = base64.b64encode(content).decode("ascii")
    return files


def summary(payload):
    rows = sum(len(t["rows"]) for t in payload["tables"].values())
    return f"{len(payload['tables'])} tables, {rows} rows, {len(payload['uploads'])} verified files"


def backup(cfg, test):
    database = cfg["MYSQL_TEST_DATABASE" if test else "MYSQL_DATABASE"]
    # Pre-upgrade snapshots must preserve the release already in the volume.
    legacy = check_schema(database, allow_legacy=True)
    with connect(cfg, test) as db, db.cursor() as cur:
        cur.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        cur.execute("SET SESSION information_schema_stats_expiry=0")
        cur.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY")
        try:
            tables = read_tables(cur)
            cur.execute("""SELECT TABLE_NAME,AUTO_INCREMENT FROM information_schema.TABLES
                WHERE TABLE_SCHEMA=DATABASE() AND TABLE_TYPE='BASE TABLE' AND AUTO_INCREMENT IS NOT NULL""")
            counters = dict(cur.fetchall())
        finally:
            db.rollback()
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
    payload = {"format": FORMAT, "database": database, "created": stamp, "schema": schema_digest(legacy=legacy),
               "tables": tables, "next": counters, "uploads": read_uploads(tables, upload_store(cfg, test))}
    encoded = gzip.compress(json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode(), mtime=0)
    encrypted = protect(encoded)
    folder = LOCAL / "backups"
    folder.mkdir(parents=True, exist_ok=True)
    file = folder / f"{database}-{stamp}.json.gz.dpapi"
    with file.open("xb") as stream:
        stream.write(encrypted)
    if protect(file.read_bytes(), decrypt=True) != encoded:
        raise DatabaseError("Backup read-back verification failed.")
    print(f"Snapshot verified: {summary(payload)}")
    print(file)


def restore_files(payload, name):
    expected = dict(file_hashes(payload["tables"]))
    if set(expected) != set(payload["uploads"]):
        raise DatabaseError("Backup file manifest does not match file_object.")
    store = LOCAL / "restores" / name / "uploads"
    store.mkdir(parents=True, exist_ok=False)
    for key, digest in expected.items():
        content = base64.b64decode(payload["uploads"][key], validate=True)
        if hashlib.sha256(content).hexdigest() != digest:
            raise DatabaseError("Backup file integrity failure.")
        path = store / key
        path.parent.mkdir(exist_ok=True)
        with path.open("xb") as stream:
            stream.write(content)
    if read_uploads(payload["tables"], store) != payload["uploads"]:
        raise DatabaseError("Restored file read-back verification failed.")
    return store


def restore_rows(db, payload):
    tables = payload["tables"]
    with db.cursor() as cur:
        columns, _ = layout(cur)
        if set(columns) != set(tables):
            raise DatabaseError("Backup table set differs from the local release.")
        # No SQL from the backup. The trusted DDL and target metadata supply all identifiers.
        cur.execute("SET SESSION foreign_key_checks=0")
        try:
            db.begin()
            for name, names in columns.items():
                if names != tables[name]["columns"]:
                    raise DatabaseError("Backup column set mismatch in " + name)
                if tables[name]["rows"]:
                    values = ",".join(["%s"] * len(names))
                    cur.executemany(f"INSERT INTO `{name}` ({quoted(names)}) VALUES ({values})",
                                    tables[name]["rows"])
            cur.execute("SET SESSION foreign_key_checks=1")
            check_foreign_keys(cur)
            if read_tables(cur) != tables:
                raise DatabaseError("Restored primary-key-ordered rows differ from the backup.")
            db.commit()
        finally:
            db.rollback()
            cur.execute("SET SESSION foreign_key_checks=1")


def target_schema(counters, *, legacy=False):
    # Apply the next ID in CREATE itself. ALTER TABLE ... AUTO_INCREMENT causes MySQL
    # to reserialize some CHECK string literals as _ascii, changing their definitions.
    ddl = (SQL / "enjoy_rent_tables_only.sql").read_text(encoding="utf-8-sig")
    assigned = set()

    def sequence(match):
        table = match.group(1)
        if table not in counters:
            return match.group()
        position = counters[table]
        if (type(position) is not int or not 1 <= position <= 2**63 - 1
                or "AUTO_INCREMENT" not in match.group()):
            raise DatabaseError("Invalid AUTO_INCREMENT position.")
        assigned.add(table)
        return match.group() + f" AUTO_INCREMENT={position}"

    ddl = re.sub(r"(?ms)^CREATE TABLE IF NOT EXISTS `?(\w+)`? \(.*?^\) ENGINE=InnoDB", sequence, ddl)
    if assigned != set(counters):
        raise DatabaseError("Unknown table in AUTO_INCREMENT metadata.")
    if not legacy:
        ddl += "\nALTER TABLE notification ADD INDEX idx_case_recipient(user_id,subject_type,subject_id);"
    return "SET NAMES utf8mb4; SET SESSION innodb_ft_enable_stopword=OFF;\n" + ddl


def restore(cfg, filename):
    file = Path(filename)
    if not file.name.endswith(".json.gz.dpapi") or not file.is_file():
        raise DatabaseError("Supply a .json.gz.dpapi archive from Backup-Database.ps1.")
    payload = json.loads(gzip.decompress(protect(file.read_bytes(), decrypt=True)))
    legacy = payload.get("schema") == schema_digest(legacy=True)
    if payload.get("format") != FORMAT or (not legacy and payload.get("schema") != schema_digest()):
        raise DatabaseError("Snapshot requires a different schema release. No changes made.")

    # There is deliberately no target parameter. Every invocation gets a new database and storage root.
    suffix = secrets.token_hex(8)
    name = "enjoy_rent_restore_" + suffix
    user = "er_restore_" + suffix
    secret = secrets.token_hex(24)
    ddl = target_schema(payload["next"], legacy=legacy)
    admin(f"CREATE DATABASE `{name}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;")
    print("Isolated restore database:", name)
    admin(ddl, name)
    # Load through a short-lived DML-only identity, never root or the development login.
    admin(f"CREATE USER '{user}'@'%' IDENTIFIED BY '{secret}';")
    try:
        admin(f"GRANT SELECT,INSERT,UPDATE ON `{grant_name(name)}`.* TO '{user}'@'%';")
        loader = dict(cfg, MYSQL_DATABASE=name, MYSQL_USER=user, MYSQL_PASSWORD=secret)
        with connect(loader) as db:
            restore_rows(db, payload)
            # Trigger bodies in this release are single statements. Install after the load so that
            # booking timestamps, notification projections and audit records are not replayed.
            admin(event_definitions(legacy=legacy), name)
            check_schema(name, legacy=legacy)
            verify_data(db, legacy=legacy)
            with db.cursor() as cur:
                if read_tables(cur) != payload["tables"]:
                    raise DatabaseError("Persisted rows differ after structure restoration.")
                cur.execute("SET SESSION information_schema_stats_expiry=0")
                cur.execute("""SELECT TABLE_NAME, AUTO_INCREMENT FROM information_schema.TABLES
                    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_TYPE='BASE TABLE' AND AUTO_INCREMENT IS NOT NULL""")
                if dict(cur.fetchall()) != payload["next"]:
                    raise DatabaseError("AUTO_INCREMENT values differ after restoration.")
            store = restore_files(payload, name)
    finally:
        # Created above with CREATE USER (no IF NOT EXISTS). No pre-existing login can be affected.
        admin(f"DROP USER '{user}'@'%';")
    print("Restored uploads:", store)
    print(f"Restore verified: {summary(payload)}. Development and test databases unchanged.")
