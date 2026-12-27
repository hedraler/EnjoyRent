"""Validate the first rollout and its reversal with MySQL only. No external URLs or databases."""
from __future__ import annotations

import subprocess
import time
from contextlib import ExitStack

import pymysql
import requests

import lab
import pg_source_fixture
import runner
from pg_pilot import ES, NAMESPACE, Pilot, require, wait_for

FIXED = {24300: "gateway", 24302: "property", 24303: "promotion", 24307: "search"}
DYNAMIC = {24600: "gateway", 24607: "search", 24617: "search", 24627: "search"}


class CloudTrial(Pilot):
    def __init__(self):
        super().__init__(from_mysql=True)
        self.report["storage"] = "mysql"
        self.report["discoveryTargets"] = ["search"]

    def mysql(self, user, database=None):
        password = self.secret("mysql" if user == "root" else "cloud-" + user)
        return pymysql.connect(host="127.0.0.1", port=25533, charset="utf8mb4", autocommit=True,
                               user=user, password=password, database=database, connect_timeout=4,
                               read_timeout=8, init_command="SET time_zone='+00:00'")

    def fixtures(self):
        for service in ("property", "promotion", "search"):
            # Reuse only the source generator. No connection to PostgreSQL is made.
            with self.target(service) as target, pg_source_fixture.seed(self, target):
                dbname = target.db
            with self.mysql("root") as admin, admin.cursor() as cur:
                for user in ([dbname, dbname + "_reader"] if service == "search" else [dbname]):
                    cur.execute("CREATE USER %s@'%%' IDENTIFIED BY %s", (user, self.secret("cloud-" + user)))
                    grants = "SELECT" if user.endswith("_reader") else "SELECT, INSERT, UPDATE, DELETE"
                    cur.execute(f"GRANT {grants} ON {dbname}.* TO %s@'%%'", (user,))
        with self.mysql("ms_exercise_search_reader", "ms_exercise_search") as reader, reader.cursor() as cur:
            cur.execute("SELECT COUNT(*) FROM migration_history WHERE version='V007__index_work'")
            require(cur.fetchone() == (1,), "Missing MySQL dispatch migration")
            try:
                cur.execute("UPDATE index_generation SET cursor_id=0 WHERE false")
            except pymysql.MySQLError as exc:
                require(exc.args[0] == 1142, "Reader refusal must be caused by insufficient privileges")
                self.report["readerDbWriteRefused"] = True
            else:
                raise RuntimeError("MySQL reader is writable")

    def node(self, stack, port):
        cloud = port in DYNAMIC
        name = (DYNAMIC if cloud else FIXED)[port]
        reader = port == 24617
        role = "reader" if reader else "writer"
        clean = runner.clean_env()
        clean.update(MS_ENV="exercise", MS_KEY_DIR=str(self.root / "keys" / name), SERVER_PORT=str(port),
                     SERVER_FORWARD_HEADERS_STRATEGY="NONE", SPRING_MAIN_BANNER_MODE="off")
        if cloud:
            clean.update(SPRING_PROFILES_ACTIVE="cloud", MS_DISCOVERY_TARGETS="search",
                         MS_NACOS_ADDRESS="127.0.0.1:28948", MS_NACOS_NAMESPACE=NAMESPACE,
                         MS_REGISTER_IP="127.0.0.1", MS_NACOS_USER=NAMESPACE,
                         MS_NACOS_PASSWORD=self.secret("nacos-client"))
        if name != "gateway":
            db = "ms_exercise_" + name
            user = db + ("_reader" if reader else "")
            clean.update(
                SPRING_DATASOURCE_URL=f"jdbc:mysql://127.0.0.1:25533/{db}?sslMode=DISABLED"
                    "&allowPublicKeyRetrieval=true&connectTimeout=2200&socketTimeout=8000"
                    "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&rewriteBatchedStatements=true",
                SPRING_DATASOURCE_USERNAME=user, MS_DB_PASSWORD=self.secret("cloud-" + user),
                MS_JOBS_ENABLED="true" if name == "search" and not reader else "false",
                MS_REDIS_SENTINELS="127.0.0.1:28684,127.0.0.1:28685,127.0.0.1:28686",
                REDIS_DATABASE="0", REDIS_PASSWORD=self.secret("redis"),
                CACHE_MASTER_PERMIT_FILE=str(self.root / "permit.properties"),
                APP_BOOKING_MQ_ENABLED="false", APP_BUSINESSCACHE_REPLICAACKENABLED="false",
                APP_PHASE3_ENABLED="false" if name == "search" else "true",
                APP_PHASE4_ENABLED="false" if name == "search" else "true")
        if name == "search":
            clean.update(MS_SEARCH_ROLE=role, MS_ELASTIC_USER="pilot_" + role,
                         MS_ELASTIC_ORIGIN=ES, MS_ELASTIC_PASSWORD=self.secret("pilot_" + role))
        return self.start_java(stack, name, port, clean)

    def ready_node(self, stack, port):
        process = self.node(stack, port)
        name = (DYNAMIC | FIXED)[port]
        probe = {"gateway": "/api/health", "search": "/actuator/health/readiness"}.get(
            name, "/actuator/health/infra")
        self.ready(process, port, probe)
        return process

    def response(self, port):
        require(port in (24300, 24600), "Bad gateway")
        return self.http.get(f"http://127.0.0.1:{port}/api/properties", params={"q": "样例"}, timeout=8)

    def matching(self, port):
        result = self.response(port)
        return result.status_code == 200 and result.json()["data"]["total"] == 2

    def work(self):
        # Challenge the MySQL V007 dispatcher with an already indexed source revision.
        with self.mysql("ms_exercise_search", "ms_exercise_search") as db, db.cursor() as cur:
            cur.execute("""INSERT INTO index_work(source,event_id,kind,generation,object_id,min_version)
                           SELECT 'property','CloudReplay1081','units',generation,1081,1
                           FROM index_generation WHERE kind='units' AND phase='LIVE'""")
            require(cur.rowcount == 1, "Expected one live units index")

            def drained():
                cur.execute("SELECT count(*) FROM index_work WHERE event_id='CloudReplay1081'")
                return cur.fetchone() == (0,)
            wait_for(drained, "MySQL index dispatch", 25)
            cur.execute("""SELECT count(*) FROM index_checkpoint c JOIN index_generation g USING(generation)
                           WHERE g.kind='units' AND g.phase='LIVE' AND c.visible AND c.version=1""")
            require(cur.fetchone() == (2,), "Index replay changed published versions")
            self.report["queueDrained"] = True

    def exercise(self, stack):
        services = [(port, self.node(stack, port)) for port in (24302, 24303)]
        for port, process in services:
            self.ready(process, port, "/actuator/health/infra")
        static_search = self.ready_node(stack, 24307)
        fixed = self.ready_node(stack, 24300)
        wait_for(lambda: self.matching(24300), "original fixed gateway")
        self.report["before"] = {"addressing": "static", "total": 2}
        self.work()
        self.stop(fixed)
        self.stop(static_search)
        print("MySQL static search and V007 replay verified", flush=True)

        writer = self.ready_node(stack, 24607)
        reader = self.ready_node(stack, 24617)
        dynamic = self.ready_node(stack, 24600)
        wait_for(lambda: self.instances() == {24607: "writer", 24617: "reader"}, "two MySQL search roles")
        wait_for(lambda: self.matching(24600), "MySQL discovery gateway")
        self.sentinel()
        self.report["readerAdmin"] = [
            self.rpc(24617, "POST", "/api/admin/search/units/" + op, role="ADMIN",
                     expected=(403, 503)).status_code for op in ("rebuild", "rollback")
        ]
        self.rpc(24607, "POST", "/api/admin/search/units/rebuild", role="ADMIN")
        wait_for(lambda: self.matching(24600), "MySQL after rebuild")
        self.rpc(24607, "POST", "/api/admin/search/units/rollback", role="ADMIN")
        wait_for(lambda: self.matching(24600), "MySQL after rollback")
        conflict = self.node(stack, 24627)
        require(conflict.wait(timeout=90) != 0 and b"Background worker already running" in
                (self.root / "24627/service.log").read_bytes(), "MySQL writer exclusion failed")
        self.report["writerConflictRejected"] = True
        self.stop(writer)
        wait_for(lambda: self.instances() == {24617: "reader"}, "writer withdrawal")
        wait_for(lambda: self.matching(24600), "reader-only search")
        require(all(self.matching(24600) for _ in range(3)), "reader lost a request")
        self.report["discovery"] = {"total": 2, "successfulReadsAfterFailover": 3, "rebuildAndRollback": True}
        print("MySQL roles, rebuild, rollback, one writer and reader failover verified", flush=True)

        self.stop(reader)
        # Prove the fallback address is healthy while the cloud gateway still has no eligible target.
        self.ready_node(stack, 24307)
        self.ready_node(stack, 24300)
        wait_for(lambda: self.matching(24300), "restored static route")
        wait_for(lambda: self.response(24600).status_code == 503, "discovery fail closed")
        denied = [self.response(24600).status_code for _ in range(3)]
        require(denied == [503, 503, 503], "discovery failed open to local port")
        self.report["emptyRegistryWithHealthyStaticRoute"] = denied
        self.stop(dynamic)
        require(all(self.matching(24300) for _ in range(3)), "static route rollback failed")
        self.report["after"] = {"addressing": "static", "total": 2, "successfulReads": 3}
        print("Empty discovery refused fallback, explicit static rollback verified", flush=True)

    def run(self):
        runner.check()
        started = time.monotonic()
        with self.infrastructure(mysql_only=True):
            self.fixtures()
            self.nacos()
            self.middleware()
            with self.identities(), ExitStack() as stack:
                self.exercise(stack)
        runner.check()
        self.report["elapsedSeconds"] = round(time.monotonic() - started, 2)
        lab.write_json(self.root / "report.json", self.report)
        print("MySQL governance verified", self.scope, flush=True)


if __name__ == "__main__":
    try:
        require(__debug__, "Assertions must stay enabled")
        CloudTrial().run()
    except pymysql.MySQLError as exc:
        raise SystemExit("Synthetic MySQL stopped: " + type(exc).__name__ + " " + str(exc.args[0])[:6]) from None
    except (requests.RequestException, OSError, KeyError, ValueError, subprocess.SubprocessError) as exc:
        raise SystemExit("MySQL governance stopped: " + type(exc).__name__) from None
