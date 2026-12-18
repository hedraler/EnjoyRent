"""DDL for empty local schemas only. There are no destructive migrations here."""
from __future__ import annotations

import re
import bcrypt

from common import DatabaseError, SQL, admin, connect, ensure_test_account, grant_name
from verification import CASE_MIGRATION, check_schema

# The base already includes coupons, owner verification, scoped chat, ngram search,
# append-only transfers and personal profiles. The case extension follows the phase 4 snapshot.
INSTALL = (
    "enjoy_rent_schema.sql",
    "migrate_phase3_outbox.sql",
    "migrate_phase3_posts.sql",
    "migrate_workflow_due_indexes.sql",
    "migrate_phase4.sql",
)
SYSTEM_WALLETS = """
INSERT INTO wallet_account(account_code, account_type)
VALUES ('SYSTEM:SIMULATION_CLEARING', 'SIMULATION_CLEARING'), ('SYSTEM:PLATFORM_FEE', 'PLATFORM_FEE');
"""
USERS = {
    "demo_tenant": ("夏禾", "想找一间能摆下书桌、走路就能到地铁站的房间。"),
    "demo_owner": ("林舟", "周末可约看，欢迎询问采光和房间尺寸。"),
    "demo_creator": ("阿竹看房", "记录窗边的光线、收纳与厨房动线。"),
    "demo_admin": ("本地审核员", "审核本地演示资料。"),
}


def source(*, legacy: bool = False) -> str:
    files = INSTALL if legacy else (*INSTALL, CASE_MIGRATION)
    ddl = "\n".join((SQL / name).read_text(encoding="utf-8-sig") for name in files)
    if re.search(r"(?im)^\s*(?:DROP|TRUNCATE|USE|DELETE|REPLACE|SOURCE)\b", ddl):
        raise DatabaseError("An unreviewed destructive statement was found in the empty-schema plan.")
    return ddl + "\n" + SYSTEM_WALLETS


def restrict_application(cfg: dict) -> None:
    # mysql:8.4 initially grants ALL for MYSQL_DATABASE. The web process needs DML only.
    user, database = cfg["MYSQL_USER"], cfg["MYSQL_DATABASE"]
    escaped = grant_name(database)
    statement = f"SHOW GRANTS FOR '{user}'@'%'"
    grants = admin(statement).replace("\\\\", "\\")
    expected = f"ON `{escaped}`.*"
    if f"GRANT ALL PRIVILEGES {expected}" in grants:
        admin(f"REVOKE ALL PRIVILEGES {expected} FROM '{user}'@'%';"
              f"GRANT SELECT,INSERT,UPDATE,DELETE {expected} TO '{user}'@'%';")
        grants = admin(statement).replace("\\\\", "\\")
    if not all(g.startswith("GRANT USAGE ON *.*") or
               g.startswith("GRANT SELECT, INSERT, UPDATE, DELETE " + expected)
               for g in grants.splitlines()):
        raise DatabaseError("Unexpected app account privileges. Review grants locally.")


def seed_users(cfg: dict, test: bool) -> None:
    """Install the four development logins atomically, never promote an existing user."""
    password = cfg.get("DEMO_PASSWORD", "")
    if not re.fullmatch(r"[!-~]{12,64}", password):
        raise DatabaseError("DEMO_PASSWORD must contain 12-64 visible ASCII characters.")
    with connect(cfg, test) as db, db.cursor() as cursor:
        cursor.execute("SELECT username,password_hash FROM app_user WHERE username IN %s FOR UPDATE",
                       (tuple(USERS),))
        found = dict(cursor.fetchall())
        if found:
            if set(found) != set(USERS) or not all(
                    bcrypt.checkpw(password.encode(), h.encode()) for h in found.values()):
                raise DatabaseError("Existing demo names or password differ. No account was changed.")
            return
        cursor.execute("SELECT 1 FROM app_user LIMIT 1")
        if cursor.fetchone():
            raise DatabaseError("Refusing to add demo logins to a populated database. Use -NoDemo.")
        for name, (nickname, bio) in USERS.items():
            password_hash = bcrypt.hashpw(password.encode(), bcrypt.gensalt(rounds=10)).decode()
            cursor.execute("INSERT INTO app_user(username,password_hash) VALUES(%s,%s)", (name, password_hash))
            uid = cursor.lastrowid
            cursor.execute("INSERT INTO user_role(user_id,role) VALUES(%s,'TENANT')", (uid,))
            if name == "demo_admin":
                cursor.execute("INSERT INTO user_role(user_id,role) VALUES(%s,'ADMIN')", (uid,))
            cursor.execute("INSERT INTO user_profile(user_id,display_name,bio) VALUES(%s,%s,%s)",
                           (uid, nickname, bio))
        db.commit()


def initialize(cfg: dict, test: bool = False, seed: bool = True) -> None:
    ensure_test_account(cfg)
    dbname = cfg["MYSQL_TEST_DATABASE" if test else "MYSQL_DATABASE"]
    # Hold a dedicated connection until setup finishes. MySQL releases the named lock on disconnect.
    with connect(cfg, test) as db, db.cursor() as cursor:
        cursor.execute("SELECT GET_LOCK(CONCAT(DATABASE(),':demo-seed'),60), @@server_uuid")
        locked, expected_id = cursor.fetchone()
        if locked != 1:
            raise DatabaseError("Another initialization is running. No schema changes made.")
        version, token_size, timezone, server_id, count = admin("""
            SELECT VERSION(),@@ngram_token_size,@@time_zone,@@server_uuid,
              (SELECT count(*) FROM information_schema.tables WHERE table_schema=DATABASE())
        """, dbname).split("\t")
        if not version.startswith("8.4.") or token_size != "2" or timezone != "+00:00":
            raise DatabaseError("Expected the project MySQL 8.4, UTC and ngram_token_size=2.")
        if expected_id != server_id:
            raise DatabaseError("The Windows port is not the local Compose database.")
        if count == "0":
            admin(source(), dbname)
            print(f"{dbname}: applied reviewed empty-schema plan.")
        else:
            print(f"{dbname}: keeping existing objects and data.")
        # Only an exact, previously validated local schema is eligible for a forward migration.
        check_schema(dbname, migrate=True)
        if not test:
            restrict_application(cfg)
        if seed:
            seed_users(cfg, test)
            print(f"{dbname}: 4 demo identities present. Run Seed-Demo.ps1 after backend startup.")
