"""Compare local data and Redis probes before and after a complete project restart."""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import re
import secrets
from pathlib import Path
from dotenv import dotenv_values

from backup import read_tables, read_uploads, upload_store
from common import DatabaseError, ROOT, LOCAL, config, connect

# Reuse the small authenticated RESP client already checked for the Sentinel suite.
spec = importlib.util.spec_from_file_location("local_topology", Path(__file__).resolve().parents[1] / "Test-SentinelTopology.py")
topology = importlib.util.module_from_spec(spec)
spec.loader.exec_module(topology)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def database_fingerprint(cfg, test):
    with connect(cfg, test) as db, db.cursor() as cur:
        cur.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        cur.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY")
        try:
            tables = read_tables(cur)
            cur.execute("SELECT @@server_uuid")
            identity = cur.fetchone()[0]
        finally:
            db.rollback()
    files = read_uploads(tables, upload_store(cfg, test))
    result = {name: {"count": len(data["rows"]), "digest": digest(data)} for name, data in tables.items()}
    return {"server": digest(identity), "tables": result, "files": len(files), "uploads": digest(files)}


def compare(before, after):
    if before["server"] != after["server"]:
        raise DatabaseError("MySQL instance changed during restart")
    if before["uploads"] != after["uploads"] or before["files"] != after["files"]:
        raise DatabaseError("READY upload contents changed during restart")
    if set(before["tables"]) != set(after["tables"]):
        raise DatabaseError("Database table set changed during restart")
    changed = [name for name, value in before["tables"].items() if after["tables"][name] != value]
    if changed:
        raise DatabaseError("Inspect table changes before accepting restart: " + ", ".join(changed))


def probe(cfg, marker, create):
    key = "enjoy-rent:restart-check:" + marker
    password = cfg["REDIS_PASSWORD"]
    def auth(port, *requests):
        return topology.commands(port, *requests, password=password, timeout=10)[1:]
    master = auth(27379, ("SENTINEL", "get-master-addr-by-name", cfg["REDIS_SENTINEL_MASTER"]))[0]
    if master[0] != "127.0.0.1" or master[1] not in {"17379", "17380", "17381"}:
        raise DatabaseError("Unexpected Sentinel master")
    test_port = int(cfg["REDIS_TEST_PORT"])
    if test_port in (17379, 17380, 17381):
        raise DatabaseError("The test Redis must be separate from the group")
    if create:
        write = ("SET", key, marker, "NX", "EX", 3600)
        if auth(int(master[1]), write, ("WAITAOF", 1, 2, 7500)) != ["OK", ["1", "2"]]:
            raise DatabaseError("Redis primary and replica AOF acknowledgements not received")
        if topology.commands(test_port, write, ("WAITAOF", 1, 0, 7500), timeout=10) != ["OK", ["1", "0"]]:
            raise DatabaseError("Test Redis AOF acknowledgement not received")
    for node in (17379, 17380, 17381):
        if auth(node, ("GET", key)) != [marker]:
            raise DatabaseError("Redis AOF sample was not present on every data node")
    if topology.commands(test_port, ("GET", key)) != [marker]:
        raise DatabaseError("Test Redis AOF sample was not present")
    print("Verified short-lived AOF sample on all 3 group nodes and on the separate test instance.")


def main():
    args = argparse.ArgumentParser()
    args.add_argument("mode", choices=["before", "after", "application"])
    args.add_argument("run", type=str)
    opts = args.parse_args()
    if not re.fullmatch(r"restart-[0-9]{8}-[0-9]{6}-[0-9]{3}", opts.run):
        raise DatabaseError("Invalid restart run name")
    folder = LOCAL / opts.run
    if folder.resolve() != folder or not folder.is_dir():
        raise DatabaseError("Unexpected restart result directory")
    cfg = config()
    values = dotenv_values(ROOT / ".env", encoding="utf-8-sig", interpolate=False)
    before_file = folder / "before.json"
    previous = None if opts.mode == "before" else json.loads(before_file.read_text(encoding="utf8"))
    marker = previous["marker"] if previous else secrets.token_hex(16)
    probe(values, marker, previous is None)
    result = {"marker": marker}
    for test, label in ((False, "dev"), (True, "browser")):
        result[label] = data = database_fingerprint(cfg, test)
        rows = sum(t["count"] for t in data["tables"].values())
        print(f"{opts.mode} {label}: {len(data['tables'])} tables, {rows} rows, {data['files']} files")
    with (folder / (opts.mode + ".json")).open("x", encoding="utf8") as f:
        json.dump(result, f, indent=2)
    if previous:
        for label in ("dev", "browser"):
            compare(previous[label], result[label])
        print("Both database fingerprints and all READY files match.")


if __name__ == "__main__":
    try:
        main()
    except DatabaseError as exc:
        raise SystemExit(str(exc)) from None
    except Exception as exc:
        raise SystemExit("Restart comparison failed (" + type(exc).__name__ + "). Check local services.") from None
