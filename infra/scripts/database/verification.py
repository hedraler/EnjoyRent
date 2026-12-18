"""Verify complete object definitions against a clean MySQL 8.4 installation."""
from __future__ import annotations

import hashlib
import json
import re
from pathlib import Path
from collections import defaultdict

from common import admin, DatabaseError, SQL

LOCK = Path(__file__).with_name("schema-lock.json")
CASE_LOCK = Path(__file__).with_name("case-notice-lock.json")
CASE_MIGRATION = "migrate_case_notices.sql"
MISSING_CASE = """SELECT 1 FROM support_case sc
    JOIN notification n ON n.user_id=sc.reporter_user_id AND n.subject_type='CASE' AND n.subject_id=sc.id
    LEFT JOIN business_notice_entry b ON b.notice_id=n.id
    WHERE sc.status='CLOSED' AND b.notice_id IS NULL LIMIT 1"""


def signatures(*, legacy: bool = False) -> dict[str, str]:
    """The original manifest must remain byte-stable for existing DPAPI archives."""
    base = json.loads(LOCK.read_text(encoding="utf-8"))
    if legacy:
        return base
    changes = json.loads(CASE_LOCK.read_text(encoding="utf-8"))["current"]
    if set(changes) != {"business_notice_backfill", "notification"}:
        raise DatabaseError("Unexpected objects in the notice migration lock.")
    return base | changes

# Ignore AUTO_INCREMENT positions, creation times and generated schema qualifiers.
# Include actual constraints, trigger bodies, sort direction, generated expressions and defaults.
METADATA = """
SELECT TABLE_NAME, 'table', JSON_ARRAY(ENGINE, TABLE_COLLATION)
FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_TYPE='BASE TABLE';
SELECT TABLE_NAME, 'column', JSON_ARRAY(ORDINAL_POSITION, COLUMN_NAME, COLUMN_TYPE,
    COLLATION_NAME, IS_NULLABLE, COLUMN_DEFAULT, EXTRA, GENERATION_EXPRESSION)
FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE();
SELECT TABLE_NAME, 'index', JSON_ARRAY(INDEX_NAME, NON_UNIQUE, INDEX_TYPE, SEQ_IN_INDEX, COLUMN_NAME,
    COLLATION, SUB_PART, EXPRESSION, IS_VISIBLE)
FROM information_schema.STATISTICS WHERE TABLE_SCHEMA=DATABASE();
SELECT TABLE_NAME, 'constraint', JSON_ARRAY(CONSTRAINT_NAME, CONSTRAINT_TYPE, ENFORCED)
FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA=DATABASE();
SELECT k.TABLE_NAME, 'foreignKey', JSON_ARRAY(k.CONSTRAINT_NAME,k.ORDINAL_POSITION,k.COLUMN_NAME,
    k.REFERENCED_TABLE_SCHEMA=DATABASE(), k.REFERENCED_TABLE_NAME,k.REFERENCED_COLUMN_NAME,
    r.UPDATE_RULE,r.DELETE_RULE)
FROM information_schema.KEY_COLUMN_USAGE k JOIN information_schema.REFERENTIAL_CONSTRAINTS r
    USING (CONSTRAINT_SCHEMA,CONSTRAINT_NAME,TABLE_NAME)
WHERE k.TABLE_SCHEMA=DATABASE() AND k.REFERENCED_TABLE_NAME IS NOT NULL;
SELECT t.TABLE_NAME, 'check', JSON_ARRAY(c.CONSTRAINT_NAME,c.CHECK_CLAUSE)
FROM information_schema.CHECK_CONSTRAINTS c JOIN information_schema.TABLE_CONSTRAINTS t
    USING(CONSTRAINT_SCHEMA,CONSTRAINT_NAME)
WHERE t.TABLE_SCHEMA=DATABASE() AND t.CONSTRAINT_TYPE='CHECK';
SELECT EVENT_OBJECT_TABLE, 'trigger', JSON_ARRAY(TRIGGER_NAME,EVENT_MANIPULATION,ACTION_TIMING,
    ACTION_ORDER,ACTION_STATEMENT)
FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE();
SELECT TABLE_NAME, 'view', JSON_ARRAY(CHECK_OPTION, SECURITY_TYPE,
    REPLACE(VIEW_DEFINITION,CONCAT('`',DATABASE(),'`.'),''))
FROM information_schema.VIEWS WHERE TABLE_SCHEMA=DATABASE();
"""


def fingerprint(name: str) -> tuple[dict[str, str], dict[str, int]]:
    groups, counts = defaultdict(list), defaultdict(int)
    for line in admin(METADATA, name).splitlines():
        table, kind, definition = line.split("\t", 2)
        groups[table].append(kind + ":" + definition)
        counts[kind] += 1
    return ({table: hashlib.sha256("\n".join(sorted(lines)).encode()).hexdigest()
             for table, lines in sorted(groups.items())}, dict(counts))


def check_schema(name: str, *, migrate: bool = False, legacy: bool = False, allow_legacy: bool = False) -> bool:
    """Return True for a verified legacy snapshot. Only backup accepts either intact release."""
    expected = signatures(legacy=legacy)
    previous = signatures(legacy=True)
    actual, counts = fingerprint(name)
    if allow_legacy and not migrate and actual == previous:
        expected, legacy = previous, True
    if migrate and not legacy and actual == {
            k: v for k, v in previous.items() if k != "booking_reschedule"}:
        admin((SQL / "migrate_booking_reschedule.sql").read_text(encoding="utf-8-sig"), name)
        actual, counts = fingerprint(name)
        print(f"{name}: installed missing booking_reschedule. Existing bookings unchanged.")
    if migrate and not legacy:
        # DDL commits individually. Resume only the two exact intermediate signatures
        # after installing the companion trigger or the updated view, without dropping either.
        trigger = json.loads(CASE_LOCK.read_text(encoding="utf-8"))["after_trigger"]
        trigger_only = previous | {"notification": trigger}
        before_index = expected | {"notification": trigger}
        if actual in (previous, trigger_only, before_index):
            admin((SQL / CASE_MIGRATION).read_text(encoding="utf-8-sig"), name)
            actual, counts = fingerprint(name)
            print(f"{name}: updated case inbox routing and backfilled eligible rows.")
        elif actual == expected and admin(MISSING_CASE, name) == "1":
            # The index commit can survive interruption immediately before the last DML statement.
            plan = (SQL / CASE_MIGRATION).read_text(encoding="utf-8-sig")
            admin(plan[plan.rindex("\nINSERT INTO business_notice_entry"):], name)
            print(f"{name}: resumed closed-case backfill after DDL.")
    names = sorted(set(expected) | set(actual))
    mismatch = [n for n in names if actual.get(n) != expected.get(n)]
    if mismatch:
        raise DatabaseError("Schema drift detected. Data preserved. Review: " + ", ".join(mismatch))
    print(f"{name}: {counts['table']} tables, {counts['trigger']} triggers, {counts['view']} view. "
          "Column, index and constraint signatures match.")
    return legacy


def check_foreign_keys(cursor) -> None:
    """MySQL does not re-check historical rows when foreign_key_checks is re-enabled."""
    cursor.execute("""SELECT TABLE_NAME, CONSTRAINT_NAME, REFERENCED_TABLE_NAME,
        COLUMN_NAME, REFERENCED_COLUMN_NAME FROM information_schema.KEY_COLUMN_USAGE
        WHERE TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME IS NOT NULL
        ORDER BY TABLE_NAME,CONSTRAINT_NAME,ORDINAL_POSITION""")
    groups = defaultdict(list)
    for child, key, parent, left, right in cursor.fetchall():
        groups[child, key, parent].append((left, right))
    for (child, key, parent), columns in groups.items():
        joins = " AND ".join(f"c.`{left}`=p.`{right}`" for left, right in columns)
        required = " AND ".join(f"c.`{left}` IS NOT NULL" for left, _ in columns)
        cursor.execute(f"SELECT 1 FROM `{child}` c LEFT JOIN `{parent}` p ON {joins} "
                       f"WHERE {required} AND p.`{columns[0][1]}` IS NULL LIMIT 1")
        if cursor.fetchone():
            raise DatabaseError(f"Orphan row in {child} ({key}).")
    print(f"All {len(groups)} foreign keys checked against data.")


def verify_data(db, *, legacy: bool = False) -> None:
    """Validate invariants in one transaction and leave no probe rows behind."""
    import secrets
    import pymysql

    checks = {
        "maintenance gates": """SELECT COUNT(*)=2 FROM maintenance_gate
            WHERE resource_name IN ('rental_property','community_post')""",
        "system wallets": """SELECT COUNT(*)=2 FROM wallet_account WHERE account_code IN
            ('SYSTEM:SIMULATION_CLEARING','SYSTEM:PLATFORM_FEE') AND owner_user_id IS NULL""",
        "rank singleton": "SELECT COUNT(*)=1 FROM home_rank_build WHERE singleton=1",
        "inbox cursor": "SELECT COUNT(*)=1 FROM notice_backfill_progress WHERE singleton=1",
        "inbox wording": "SELECT COUNT(*)>=11 FROM business_notice_wording",
        "wallet conservation": "SELECT COALESCE(SUM(available_fen + frozen_fen),0)=0 FROM wallet_account",
        "per-transfer conservation": """SELECT NOT EXISTS(
            SELECT t.id FROM wallet_transaction t LEFT JOIN wallet_entry e ON e.transaction_id=t.id
            GROUP BY t.id HAVING COUNT(e.id)<>2 OR SUM(e.delta_fen)<>0)""",
        "wallet projection": """SELECT NOT EXISTS(
            SELECT a.id FROM wallet_account a LEFT JOIN wallet_entry e ON a.id=e.account_id
            GROUP BY a.id HAVING MAX(a.available_fen) <> SUM(IF(e.bucket='AVAILABLE',e.delta_fen,0))
            OR MAX(a.frozen_fen) <> SUM(IF(e.bucket='FROZEN',e.delta_fen,0)))""",
        "frozen rewards": """SELECT NOT EXISTS(
            SELECT a.id FROM wallet_account a LEFT JOIN wallet_reservation r ON r.account_id=a.id
            GROUP BY a.id HAVING MAX(a.frozen_fen) <> SUM(IF(r.status='RESERVED',r.amount_fen,0)))""",
    }
    try:
        with db.cursor() as cursor:
            cursor.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ")
            cursor.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT")
            for title, sql in checks.items():
                cursor.execute(sql)
                if cursor.fetchone()[0] != 1:
                    raise DatabaseError("Failed integrity check: " + title)
            phase4 = (SQL / "migrate_phase4.sql").read_text(encoding="utf-8-sig")
            wording = phase4.split("INSERT INTO business_notice_wording VALUES", 1)[1].split(";", 1)[0]
            if not legacy:
                wording += (SQL / CASE_MIGRATION).read_text(encoding="utf-8-sig")
                cursor.execute(MISSING_CASE)
                if cursor.fetchone():
                    raise DatabaseError("Missing closed-case inbox rows. Re-run the case migration.")
                cursor.execute("""SELECT 1 FROM business_notice_entry b
                    JOIN notification n ON n.id=b.notice_id
                    LEFT JOIN support_case sc ON sc.id=n.subject_id
                    WHERE b.subject_type='CASE' AND (n.subject_type<>'CASE' OR b.subject_id<>n.subject_id
                        OR sc.id IS NULL OR sc.status<>'CLOSED' OR n.user_id<>sc.reporter_user_id
                        OR b.user_id<>n.user_id OR b.audience<>'TENANT' OR NOT (b.action <=> 'RESOLVE')
                        OR b.booking_id IS NOT NULL OR b.contract_id IS NOT NULL OR b.home_title IS NOT NULL
                        OR NOT (b.read_at <=> n.read_at) OR b.created_at<>n.created_at) LIMIT 1""")
                if cursor.fetchone():
                    raise DatabaseError("Closed-case inbox recipient, status or snapshot is invalid.")
            expected = set(re.findall(r"\('([A-Z_]+)','([A-Z_]+)'", wording))
            cursor.execute("SELECT subject_type,action FROM business_notice_wording")
            if len(expected) != (11 if legacy else 16) or not expected.issubset(set(cursor.fetchall())):
                raise DatabaseError("Missing required inbox action wording.")
            check_foreign_keys(cursor)
            cursor.execute("SELECT * FROM business_notice_backfill LIMIT 0")
            cursor.execute("SHOW CREATE TABLE community_post")
            if "WITH PARSER `ngram`" not in cursor.fetchone()[1]:
                raise DatabaseError("Missing ngram full-text parser.")
            # A negative transient ID avoids consuming the application sequence.
            probe = -1 - secrets.randbelow(10**12)
            cursor.execute("""INSERT INTO operation_event(id,actor_kind,subject_type,subject_id,action,detail)
                VALUES (%s,'SYSTEM','CHECK',1,'CHECK','local transaction probe')""", (probe,))
            cursor.execute("SELECT COUNT(*) FROM operation_event WHERE id=%s", (probe,))
            if cursor.fetchone()[0] != 1:
                raise DatabaseError("The business connection cannot read its own write.")
            try:
                cursor.execute("UPDATE operation_event SET detail='probe' WHERE id=%s", (probe,))
            except pymysql.MySQLError as exc:
                if exc.args[0] != 1644:
                    raise
            else:
                raise DatabaseError("Append-only audit trigger is inactive.")
            db.rollback()
            cursor.execute("SELECT COUNT(*) FROM operation_event WHERE id=%s", (probe,))
            if cursor.fetchone()[0]:
                raise DatabaseError("Transaction rollback failed.")
    finally:
        db.rollback()
    print("Windows TCP business account: base rows, ledger, ngram, immutable audit and rollback OK.")
