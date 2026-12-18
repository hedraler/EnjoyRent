"""Local database access. Administrative credentials stay inside the Compose service."""
from __future__ import annotations

from functools import lru_cache
from pathlib import Path
import re
import subprocess
import pymysql

ROOT = Path(__file__).resolve().parents[3]
SQL = ROOT / "infra" / "sql"
LOCAL = ROOT / ".local" / "windows-dev"


class DatabaseError(RuntimeError):
    """An error whose message is safe for the console."""


def config() -> dict[str, str]:
    values = {}
    allowed = {"MYSQL_DATABASE", "MYSQL_USER", "MYSQL_PASSWORD", "MYSQL_PORT", "MYSQL_TEST_DATABASE",
               "MYSQL_TEST_USER", "MYSQL_TEST_PASSWORD", "DEMO_PASSWORD", "FILE_STORAGE_ROOT",
               "OWNER_IDENTITY_KEY_FILE"}
    for line in (ROOT / ".env").read_text(encoding="utf-8-sig").splitlines():
        key, sep, value = line.strip().partition("=")
        key, value = key.strip(), value.strip()
        if sep and key in allowed:
            if key in values:
                raise DatabaseError("Duplicate local setting: " + key)
            if len(value) >= 2 and value[0] in "'\"" and value[0] == value[-1]:
                value = value[1:-1]
            values[key] = value
    if not 0 < int(values.get("MYSQL_PORT", "13306")) < 65536:
        raise DatabaseError("Invalid MYSQL_PORT.")
    for key in ("MYSQL_USER", "MYSQL_TEST_USER", "MYSQL_DATABASE", "MYSQL_TEST_DATABASE"):
        if not re.fullmatch(r"[a-z][a-z0-9_]{1,31}", values.get(key, "")):
            raise DatabaseError("Invalid local identifier: " + key)
    for key in ("USER", "DATABASE"):
        dev, test = values["MYSQL_" + key], values["MYSQL_TEST_" + key]
        if dev == test or dev in {"root", "mysql", "sys", "information_schema", "performance_schema"}:
            raise DatabaseError("Development and test names must be distinct non-system names.")
        if not test.startswith("enjoy_rent_test") or dev.startswith("enjoy_rent_wallet_test_"):
            raise DatabaseError("Reserved database/test account prefix conflict.")
    for key in ("MYSQL_PASSWORD", "MYSQL_TEST_PASSWORD"):
        if not re.fullmatch(r"[!-~]{12,128}", values.get(key, "")):
            raise DatabaseError("Please generate a strong local value for " + key)
    if values["MYSQL_PASSWORD"] == values["MYSQL_TEST_PASSWORD"]:
        raise DatabaseError("Development and test passwords must differ.")
    return values


@lru_cache(maxsize=1)
def local_engine() -> None:
    endpoint = subprocess.run(
        ["docker", "context", "inspect", "desktop-linux", "--format", "{{.Endpoints.docker.Host}}"],
        cwd=ROOT, capture_output=True, timeout=15)
    if endpoint.returncode or endpoint.stdout.strip() != b"npipe:////./pipe/dockerDesktopLinuxEngine":
        raise DatabaseError("Only the Windows Docker Desktop Linux named pipe is supported.")


def admin(sql: str, database: str = "") -> str:
    local_engine()
    if database and not re.fullmatch(r"[a-z][a-z0-9_]{1,63}", database):
        raise DatabaseError("Invalid database name.")
    command = [
        "docker", "--context", "desktop-linux", "compose", "--env-file", ".env",
        "-p", "enjoy-rent-dev", "-f", "infra/compose.yml", "-f", "infra/compose.redis-sentinel.yml",
        "exec", "-T", "mysql", "sh", "-ec",
        'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql --protocol=socket -uroot '
        '--default-character-set=utf8mb4 --binary-mode --batch --skip-column-names "$@"', "_",
    ]
    if database:
        command.append(database)
    result = subprocess.run(command, cwd=ROOT, input=sql.encode("utf-8"), capture_output=True, timeout=180)
    if result.returncode:
        error = re.search(rb"ERROR (\d+).*?at line (\d+)", result.stderr)
        details = ("MySQL error %s at line %s" % tuple(x.decode() for x in error.groups())
                   if error else "Check Docker Desktop, Compose and the mysql service.")
        raise DatabaseError("Administrative statement failed. " + details)
    return result.stdout.decode("utf-8").strip()


def connect(cfg: dict, test: bool = False):
    prefix = "MYSQL_TEST_" if test else "MYSQL_"
    return pymysql.connect(host="127.0.0.1", port=int(cfg.get("MYSQL_PORT", "13306")),
                           user=cfg[prefix + "USER"], password=cfg[prefix + "PASSWORD"],
                           database=cfg[prefix + "DATABASE"], charset="utf8mb4",
                           connect_timeout=5, read_timeout=90, write_timeout=45,
                           init_command="SET time_zone='+00:00'", autocommit=False)


def grant_name(database: str) -> str:
    # Underscores are database-level GRANT wildcards unless escaped when partial_revokes=OFF.
    return database.replace("_", r"\_")


def ensure_test_account(cfg: dict) -> None:
    name, user = cfg["MYSQL_TEST_DATABASE"], cfg["MYSQL_TEST_USER"]
    secret = cfg["MYSQL_TEST_PASSWORD"]
    if "'" in secret or "\\" in secret:
        raise DatabaseError("Regenerate MYSQL_TEST_PASSWORD without quotes or backslashes.")
    # The account can manage only the test schemas, never the development database.
    if admin("SELECT @@partial_revokes, @@log_bin_trust_function_creators") != "0\t1":
        raise DatabaseError("The project mysql service requires partial_revokes=OFF and log_bin_trust_function_creators=ON.")
    admin(f"""
        CREATE DATABASE IF NOT EXISTS `{name}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
        CREATE USER IF NOT EXISTS '{user}'@'%' IDENTIFIED BY '{secret}';
        GRANT SELECT,INSERT,UPDATE,DELETE ON `{grant_name(name)}`.* TO '{user}'@'%';
        GRANT ALL ON `{grant_name('enjoy_rent_wallet_test_')}%`.* TO '{user}'@'%';
        """)
    with connect(cfg, True) as db, db.cursor() as cur:
        cur.execute("SELECT DATABASE(), CURRENT_USER()")
        if cur.fetchone() != (name, user + "@%"):
            raise DatabaseError("Unexpected test database or account.")
        try:
            cur.execute("USE `" + cfg["MYSQL_DATABASE"] + "`")
        except pymysql.err.OperationalError as exc:
            if exc.args[0] != 1044:
                raise
        else:
            raise DatabaseError("Test account unexpectedly has access to development data.")
