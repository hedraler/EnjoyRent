"""Populate only the disposable pilot's new MySQL container. No external database arguments."""
import hashlib

import pymysql
from pymysql.constants.CLIENT import MULTI_STATEMENTS

from pg_copy import transfer
from pg_migrate import BACKEND, SERVICES


def seed(pilot, target):
    name = target.db
    if (not pilot.from_mysql or target.env != "exercise" or target.service not in SERVICES
            or target.host != "127.0.0.1" or target.port != 25532):
        raise RuntimeError("Expected the isolated exercise only")
    reader = "copy_" + target.service
    settings = dict(host="127.0.0.1", port=25533, charset="utf8mb4", autocommit=True,
                    connect_timeout=5, read_timeout=45, init_command="SET time_zone='+00:00'")
    password = pilot.secret("mysql-" + reader)
    with pymysql.connect(**settings, user="root", password=pilot.secret("mysql"),
                         client_flag=MULTI_STATEMENTS) as admin, admin.cursor() as db:
        # No IF NOT EXISTS. A previous database or role must abort the run.
        db.execute(f"CREATE DATABASE {name} CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci")
        db.execute("USE " + name)
        db.execute("""CREATE TABLE migration_history(version varchar(96) CHARACTER SET ascii PRIMARY KEY,
                   checksum varchar(64) CHARACTER SET ascii NOT NULL,
                   installed_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3))""")
        migrations = BACKEND / ("enjoy-" + target.service) / "src/main/resources/db/migration"
        for script in sorted(migrations.glob("V*.sql")):
            ddl = script.read_text("utf8")
            db.execute(ddl)
            while db.nextset():
                pass
            db.execute("INSERT INTO migration_history(version,checksum) VALUES(%s,%s)",
                       (script.stem, hashlib.sha256(ddl.encode()).hexdigest()))
        db.execute("INSERT INTO migration_history(version,checksum) VALUES('history',%s)",
                   (hashlib.sha256(pilot.scope.encode()).hexdigest(),))
        db.execute("""INSERT INTO operation_event(id,actor_user_id,actor_kind,subject_type,subject_id,action,detail,created_at)
                   VALUES(244,NULL,'SYSTEM','HOME',72,'VERIFY','验收🙂','2026-01-01 22:55:37.933')""")
        db.execute("ALTER TABLE operation_event AUTO_INCREMENT=550")
        db.execute("""INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,aggregate_id,
                   payload_json,delivery_channel,status,sent_at)
                   VALUES('fixture_42','HomeChanged',2,'HOME',72,'{"k":1.0,"嵌套":["x",true,2]}','FACT','SENT',NOW(3))""")
        db.execute("INSERT INTO fact_trace VALUES ('fixture_42','req_72')")
        if target.service == "property":
            pilot.properties(db)
        if target.service == "message":
            db.execute("UPDATE shard_map SET partition_id=3,epoch=12 WHERE bucket=4")
            # User 100103 hashes to bucket 4. Its route deliberately differs from the initial map.
            db.execute("""INSERT INTO notification_identity(id,recipient_user_id,source_event_id)
                       VALUES(11112222,100103,'pilot-moved-bucket')""")
            db.execute("""INSERT INTO social_notification_03
                       (id,recipient_user_id,actor_user_id,kind,source_event_id)
                       VALUES(11112222,100103,106,'FOLLOW','pilot-moved-bucket')""")
        if target.service == "user":
            db.execute("INSERT INTO mail_rate VALUES(UNHEX(REPEAT('4D',32)),20260201,1)")
        if pilot.business:
            import pg_business
            if target.service == "user":
                pg_business.users(pilot, db)
            if target.service == "wallet":
                pg_business.members(db)
        db.execute("CREATE USER %s@'%%' IDENTIFIED BY %s", (reader, password))
        db.execute(f"GRANT SELECT ON {name}.* TO %s@'%%'", (reader,))
    return pymysql.connect(**settings, user=reader, password=password, database=name)


def copy(pilot, target):
    try:
        with seed(pilot, target) as source:
            first = transfer(target, source, pilot.scope, load=True)
            second = transfer(target, source, pilot.scope, load=True)
            if first != second:
                raise RuntimeError("Snapshot changed during import")
        with target.connect() as db:
            if db.execute("SELECT next_id FROM pg_import_manifest WHERE relation_name='operation_event'").fetchone() != (550,):
                raise RuntimeError("Lost source AUTO_INCREMENT high-water mark")
        return dict(tables=len(first), rows=sum(first.values()), differences=0, nextOperationId=550)
    except pymysql.MySQLError as exc:
        raise RuntimeError("Synthetic source failed for " + target.service + ": " + type(exc).__name__
                           + " " + str(exc.args[0])[:6]) from None
