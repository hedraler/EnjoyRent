"""Versioned additive operational tables. Only an owner connection may install or rearm a parked event."""
from __future__ import annotations

import hashlib
import re
from pathlib import Path
from psycopg import sql
from pg_migrate import SERVICES, Target

DDL = Path(__file__).resolve().parents[2] / "backend/enjoy-platform/src/main/resources/relay/V001__delivery.sql"

def require(condition, message):
    if not condition:
        raise RuntimeError(message)

def identity(target, db, owner):
    require(target.env in ("dev","exercise") and target.service in SERVICES
            and target.host == "127.0.0.1" and target.port == {"dev":25432, "exercise":25532}[target.env], "Unexpected target")
    expected = target.db + ("_owner" if owner else "")
    require(db.execute("SELECT current_database(),current_user").fetchone() == (target.db,expected), "Wrong relay role")
    require(db.execute("SELECT to_regclass('public.domain_event_outbox') IS NOT NULL").fetchone()[0], "Wrong database")

def install(target: Target, db):
    identity(target,db,True)
    body = DDL.read_text("utf8")
    checksum = hashlib.sha256(body.encode()).hexdigest()
    role = sql.Identifier(target.db)
    with db.transaction():
        db.execute("SET LOCAL lock_timeout='3s'")
        db.execute("SELECT pg_advisory_xact_lock(hashtextextended('relay_v1',0))")
        created = not db.execute("SELECT to_regnamespace('relay_v1') IS NOT NULL").fetchone()[0]
        if created:
            db.execute(body,prepare=False)
            db.execute("INSERT INTO relay_v1.installation(version,checksum) VALUES(1,%s)",(checksum,))
            for permission in ("USAGE ON SCHEMA relay_v1", "SELECT ON relay_v1.installation",
                    "SELECT,INSERT,UPDATE,DELETE ON relay_v1.deferred", "USAGE ON SEQUENCE relay_v1.deferred_ordinal_seq"):
                db.execute(sql.SQL("GRANT "+permission+" TO {}").format(role))
        row = db.execute("SELECT version,checksum FROM relay_v1.installation").fetchall()
        require(row == [(1,checksum)], "Unexpected operational schema")
        require(db.execute("""SELECT to_regclass('public.m75_pending_heads') IS NOT NULL AND
            has_table_privilege(%s,'relay_v1.deferred','INSERT') AND NOT
            has_table_privilege(%s,'relay_v1.replays','UPDATE,DELETE,INSERT')""",(target.db,target.db)).fetchone()[0],"Relay grants")
        return {"created":created,"checksum":checksum}

def status(target,db,owner=False):
    identity(target,db,owner)
    counts=db.execute("""SELECT stage, parked, count(*), max(attempts),
                    floor(extract(epoch from clock_timestamp()-min(created_at)))::bigint
                    FROM relay_v1.deferred GROUP BY stage,parked ORDER BY 1,2""").fetchall()
    parked=db.execute("""SELECT ordinal,stage,attempts FROM relay_v1.deferred
                            WHERE parked ORDER BY ordinal LIMIT 50""").fetchall()
    pending=db.execute("""SELECT count(*),floor(extract(epoch from clock_timestamp()-min(occurred_at)))::bigint
                       FROM domain_event_outbox WHERE status='PENDING' AND schema_version=2
                       AND (deliver_at IS NULL OR deliver_at<=clock_timestamp())""").fetchone()
    return {"pending":pending,"deferred":counts,"parked":parked}

def replay(target,db,ordinal,ticket):
    identity(target,db,True)
    require(ordinal>0 and re.fullmatch("[a-zA-Z0-9._-]{4,64}",ticket),"Ticket required")
    with db.transaction():
        row=db.execute("""SELECT stage,attempts FROM relay_v1.deferred WHERE ordinal=%s AND parked
                           AND stage IN ('SEND','APPLY') FOR UPDATE""",(ordinal,)).fetchone()
        require(row and row[1]>=8,"Unknown, invalid, or unparked entry")
        db.execute("INSERT INTO relay_v1.replays(ordinal,stage,ticket,previous_attempts) VALUES(%s,%s,%s,%s)",
                   (ordinal,row[0],ticket,row[1]))
        db.execute("""UPDATE relay_v1.deferred SET parked=false,attempts=0,retry_after=clock_timestamp(),
                        reason='operator' WHERE ordinal=%s""",(ordinal,))
    return {"rearmed":ordinal,"stage":row[0]}
