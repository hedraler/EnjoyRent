"""Reproducible, disposable exercise. Uses locally cached images and synthetic records only."""
from __future__ import annotations

import argparse
import hashlib
import base64
import json
import os
import re
import secrets
import shutil
import socket
import subprocess
import sys
import uuid
import time
from contextlib import ExitStack, contextmanager

import jwt
import psycopg
import redis
import requests

import lab
import pg_migrate
import pg_semantic
import releases
import runner

PG = 25532
NACOS = "http://127.0.0.1:28948/nacos/v3"
ES = "http://127.0.0.1:29588"
NAMESPACE = "enjoyrent-exercise"
GROUP = "ENJOYRENT_exercise"
SERVICES = ("gateway", "property", "promotion", "search")
PORTS = (PG, 28948, 29948, 28082, 29588, *range(28683, 28687), 24600, 24602, 24603, 24607, 24617, 24627)
OWNER = "er-pg-pilot-"


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def wait_for(predicate, what, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        runner.check()
        try:
            value = predicate()
            if value:
                return value
        except (requests.RequestException, psycopg.OperationalError, redis.ConnectionError, TimeoutError):
            pass
        time.sleep(0.6)
    raise RuntimeError("Timeout waiting for " + what)


class Pilot:
    def __init__(self, business=False, from_mysql=False, *, recovery=False):
        self.recovery = recovery
        self.from_mysql = from_mysql
        self.business = business
        self.services = runner.JAVA if business else SERVICES
        self.redis_port = 28683
        self.scope = OWNER + secrets.token_hex(6)
        self.root = lab.ROOT / ".local" / "pgcloud-pilot" / self.scope
        self.root.mkdir(mode=0o700, parents=True)
        self.trade_log = self.root / "24604/service.log"
        self.http = requests.Session()
        self.http.trust_env = False
        self.secrets = {}
        self.report = {"scope": self.scope, "environment": "exercise", "modelCalls": 0}
        self.docker_env = dict(
            runner.clean_env(), ER_PG_SCOPE=self.scope, ER_PG_PORT=str(PG),
            ER_NACOS_PORT="28948", ER_NACOS_GRPC_PORT="29948", ER_NACOS_CONSOLE="28082",
            ER_PG_BOOTSTRAP_PASSWORD=self.secret("admin"), ER_PILOT_MYSQL=self.secret("mysql"),
            ER_NACOS_TOKEN=base64.b64encode(secrets.token_bytes(48)).decode(),
            ER_NACOS_KEY="id" + secrets.token_hex(8), ER_NACOS_VALUE=self.secret("identity"),
            ER_PILOT_CACHE=self.secret("redis"), ER_PILOT_ES=self.secret("elastic"),
            COMPOSE_DISABLE_ENV_FILE="1"
        )
        self.compose = ("compose", "-p", self.scope, "-f", str(lab.HERE / "compose.pgcloud.yaml"),
                        "--profile", "pilot")
        if recovery:
            self.compose += ("-f", str(lab.HERE / "compose.pg-recovery.yaml"))
        if business:
            self.compose += ("--profile", "messaging")
        if from_mysql:
            self.compose += ("--profile", "source")

    def secret(self, name):
        return self.secrets.setdefault(name, secrets.token_hex(20))

    def docker(self, *args):
        process = subprocess.run(["docker", "--context", "desktop-linux", *args],
                                 stdin=subprocess.DEVNULL, capture_output=True, cwd=lab.HERE,
                                 env=self.docker_env, timeout=180)
        if process.returncode:
            raise RuntimeError("Pilot Docker operation failed: " + args[0] + ". Check local images and ports.")
        return process.stdout.decode("utf8").strip()

    def check_ownership(self, *, complete):
        label = "label=com.docker.compose.project=" + self.scope
        containers = self.docker("ps", "-aq", "--filter", label).split()
        volumes = self.docker("volume", "ls", "-q", "--filter", label).split()
        for item in containers:
            tag = self.docker("inspect", "--format", '{{index .Config.Labels "enjoy.scope"}}', item)
            require(tag == self.scope, "Unexpected container in pilot project")
        for item in volumes:
            tag = self.docker("volume", "inspect", "--format", '{{index .Labels "enjoy.scope"}}', item)
            require(tag == self.scope, "Unexpected volume in pilot project")
        if complete:
            require(len(containers) == (6 if self.business else 4) + int(self.from_mysql) and len(volumes) == 2, "Incomplete pilot resources")

    @contextmanager
    def infrastructure(self, *, mysql_only=False):
        runner.check()
        endpoint = self.docker("context", "inspect", "desktop-linux", "--format", "{{.Endpoints.docker.Host}}")
        require(endpoint == "npipe:////./pipe/dockerDesktopLinuxEngine", "Expected local Docker Desktop")
        self.docker(*self.compose, "config", "--quiet")
        ports = (*PORTS, 24608, 24601, 24604, 24605, 24606, 29766, 21911, 21909) if self.business else PORTS
        if self.from_mysql:
            ports = (*ports, 25533)
        if mysql_only:
            require(self.from_mysql and not self.business and not self.recovery, "Expected a MySQL-only trial")
            ports = tuple(p for p in ports if p != PG) + tuple(range(24300, 24309))
        if self.recovery:
            import pg_recovery
            ports = (*ports, pg_recovery.PRIMARY, pg_recovery.STANDBY)
        for port in ports:
            with socket.socket() as sock:
                sock.settimeout(.25)
                require(sock.connect_ex(("127.0.0.1", port)) != 0, f"Busy pilot port {port}")
        print("Starting isolated pilot", self.scope, flush=True)
        try:
            subset = ("nacos", "pilot-mysql", "pilot-cache", "pilot-elastic") if mysql_only else ()
            self.docker(*self.compose, "up", "-d", "--pull", "never", "--no-recreate",
                        "--wait", "--wait-timeout", "125", *subset)
            self.check_ownership(complete=not mysql_only)
            if mysql_only:
                actual = self.docker(*self.compose, "ps", "--services", "--status", "running").splitlines()
                require(set(actual) == set(subset), "Expected only MySQL and governance dependencies")
            yield
        finally:
            self.check_ownership(complete=False)
            # Only the randomly named, labelled volumes created above contain pilot records.
            self.docker(*self.compose, "down", "--volumes", "--timeout", "12")
            self.http.close()

    @contextmanager
    def target(self, service, *, vector_load=False):
        require(service in (*pg_migrate.SERVICES, "agent"), "Unexpected service")
        credentials = {"MS_PG_ADMIN": "postgres", "MS_PG_ADMIN_PASSWORD": self.secret("admin"),
                       "MS_PG_PASSWORD": self.secret(service), "MS_PG_OWNER_PASSWORD": self.secret(service + ".owner"),
                       "MS_PG_READER_PASSWORD": self.secret(service + ".reader")}
        old = {key: os.environ.get(key) for key in credentials}
        os.environ.update(credentials)
        try:
            if vector_load:
                require(service == "search", "Only search participates in the vector load test")
                yield pg_migrate.Target("bench", service, port=25534, sslmode="disable")
            else:
                yield pg_migrate.Target("exercise", service, port=PG, sslmode="disable")
        finally:
            for key, value in old.items():
                if value is None:
                    os.environ.pop(key, None)
                else:
                    os.environ[key] = value

    def databases(self, services):
        reports = []
        for name in services:
            with self.target(name) as target:
                def ready():
                    with target.connect("admin") as admin:
                        return admin.execute("SELECT 1").fetchone()
                wait_for(ready, "PostgreSQL")
                pg_migrate.provision(target)
                if self.from_mysql:
                    import pg_source_fixture
                    summary = pg_source_fixture.copy(self, target)
                    self.report.setdefault("transfer", {})[name] = summary
                    print("MySQL snapshot verified twice", name, summary, flush=True)
                else:
                    pg_migrate.migrate(target)
                require(not pg_migrate.migrate(target), "Repeated DDL")
                reports.append(pg_migrate.verify(target))
        self.report["databases"] = reports
        print("Verified", len(reports), "service databases", flush=True)

    def verify_artifacts(self):
        """Apply the normal release checks to this run's imported snapshot and packaged JARs."""
        import pg_runtime
        services = list(pg_migrate.SERVICES)
        cfg = dict(environment="exercise", postgres={name: self.scope for name in services},
                   discovery=True, targets=services, vectors="off", plan="float32", modelAccess="offline")
        profile = pg_runtime.Profile("exercise", cfg, {s: self.secret(s) for s in services}, {},
                                     pg_port=PG, nacos_port=28948)
        result = profile.verify()
        libraries = releases.check_packaged()
        jars = {name: releases.built(name) for name in runner.JAVA}
        releases.require_capabilities(profile, jars)
        self.report["release"] = {"databases": len(result["postgres"]), "artifacts": len(jars),
                                  "matchedHistory": True, "packagedVersions": libraries}
        print("Release capabilities and PostgreSQL checksums verified", flush=True)

    def java_integration(self):
        """Run only against the disposable exercise databases, after source comparisons."""
        import suite_results
        self.check_ownership(complete=True)
        expected = sorted(path.stem for path in
                          (lab.ROOT / "backend").glob("enjoy-*/src/test/java/**/Postgres*IT.java"))
        require(expected and len(set(expected)) == len(expected), "Missing or duplicate PostgreSQL test names")
        jdk = runner.jdk21()
        mvn = shutil.which("mvn.cmd")
        require(mvn, "Maven is required on PATH")
        env = dict(runner.clean_env(), JAVA_HOME=str(jdk), PATH=str(jdk / "bin") + os.pathsep + os.environ["PATH"],
                   MAVEN_OPTS="-Xmx448m -XX:ActiveProcessorCount=3 -Dfile.encoding=UTF-8",
                   ER_PG_INTEGRATION="exercise", MS_PG_PORT=str(PG),
                   ER_PG_SEARCH_OWNER_PASSWORD=self.secret("search.owner"))
        for service in pg_migrate.SERVICES:
            env["ER_PG_" + service.upper() + "_PASSWORD"] = self.secret(service)
        command = [mvn, "-o", "-B", "-ntp", "-f", "backend/pom.xml",
                   "-Dtest=Postgres*IT", "-Dsurefire.failIfNoSpecifiedTests=false", "test"]
        private = self.root / "java-it.log"
        with private.open("xb") as log:
            process = subprocess.run(command, cwd=lab.ROOT, env=env, stdin=subprocess.DEVNULL,
                                     stdout=log, stderr=subprocess.STDOUT, timeout=600)
        require(process.returncode == 0, "PostgreSQL integration tests failed. Check the private java-it.log")
        step = {"requiredClasses": expected}
        content = re.sub(r"\x1b\[[0-9;]*[mK]", "", private.read_text("utf8", errors="replace"))
        suite_results.maven("pg-it", content, step)
        require(step["classes"] == expected and step["skipped"] == 0, "Incomplete PostgreSQL integration tests")
        self.report["javaIntegration"] = {k: step[k] for k in ("classes", "total", "success", "skipped")}
        print("PostgreSQL integration tests passed", step["success"], flush=True)

    def agent_database(self, *, agent_it=False):
        with self.target("agent") as target:
            pg_migrate.provision(target)
            env = dict(runner.clean_env(), RENT_ENV="exercise", RENT_SOURCE="enjoyrent",
                       RENT_VECTORS="offline", PYTHON_DOTENV_DISABLED="1")
            for key, name, role in (("RENT_AGENT_OWNER_URL", "agent.owner", "_owner"),
                                    ("RENT_AGENT_POSTGRES_URL", "agent", "")):
                env[key] = (f"postgresql://{target.db}{role}:{self.secret(name)}@127.0.0.1:"
                            f"{PG}/{target.db}?sslmode=disable")
        task = subprocess.run([str(lab.AGENT / ".venv/Scripts/python.exe"), "-B", "-X", "utf8",
                               "-m", "evals.pg_storage_fixture"], cwd=lab.AGENT,
                              env=env, capture_output=True, timeout=60)
        require(task.returncode == 0, "Agent snapshot and booking receipt exercise failed")
        self.report["agent"] = json.loads(task.stdout)
        print("Imported Agent history, preference, draft and receipt", flush=True)
        if agent_it:
            # Use only the exercise application role. The competition tests share no production credentials.
            import suite_results
            settings = dict(runner.clean_env(), RENT_ENV="exercise", RENT_VECTORS="offline",
                            RENT_PG_TEST_URL=env["RENT_AGENT_POSTGRES_URL"], PYTHON_DOTENV_DISABLED="1",
                            PYTHONUTF8="1", OMP_NUM_THREADS="1", OPENBLAS_NUM_THREADS="1")
            command = [str(lab.AGENT / ".venv/Scripts/python.exe"), "-B", "-m", "pytest", "-v",
                       "-p", "no:cacheprovider", "--tb=no", "--color=no", "tests/test_booking_postgres.py"]
            test = subprocess.run(command, cwd=lab.AGENT, env=settings, stdin=subprocess.DEVNULL,
                                  capture_output=True, timeout=120)
            log = test.stdout.decode("utf8", errors="replace")
            require(test.returncode == 0 and "test_postgresql_storage_booking_and_competing_sessions PASSED" in log
                    and "test_pool_reuse_bounds_and_rollback PASSED" in log,
                    "Agent database competition test failed or missing")
            result = {}
            suite_results.verify("agent-pg", "pytest", log, result)
            require(not result["skipped"], "Missing PostgreSQL Agent tests")
            self.report["agentIntegration"] = result
            print("PostgreSQL Agent tests passed", result["success"], flush=True)

    def nacos_request(self, path, form=None, query=None):
        params = {"accessToken": self.access, **(query or {})}
        r = self.http.request("GET" if form is None else "POST", NACOS + path, params=params,
                              data=form, allow_redirects=False, timeout=6)
        require(r.status_code == 200 and r.json().get("code") in (0, 200), "Nacos operation failed: " + path)
        return r.json().get("data")

    def nacos(self):
        auth = {"username": "nacos", "password": self.secret("nacos-admin")}
        def initialize():
            response = self.http.post(NACOS + "/auth/user/admin", data={"password": auth["password"]}, timeout=3)
            return response.status_code == 200
        wait_for(initialize, "Nacos first administrator", 110)
        login = self.http.post(NACOS + "/auth/user/login", data=auth, timeout=5)
        self.access = login.json()["accessToken"]
        self.nacos_request("/admin/core/namespace", {"namespaceId": NAMESPACE, "namespaceName": NAMESPACE})
        self.nacos_request("/auth/user", {"username": NAMESPACE, "password": self.secret("nacos-client")})
        role = "PILOT_EXERCISE"
        self.nacos_request("/auth/role", {"username": NAMESPACE, "role": role})
        for name in self.services:
            service = "enjoy-" + name
            self.nacos_request("/admin/cs/config", dict(namespaceId=NAMESPACE, groupName=GROUP,
                dataId=service + ".properties", type="properties",
                content="ms.pilot=exercise\n" + ("ms.edge.agent-qps=1\n" if name == "gateway" else "")))
            for item, action in [("naming/" + service, "rw"), ("config/" + service + ".properties", "r")]:
                self.nacos_request("/auth/permission", dict(
                    role=role, resource=f"{NAMESPACE}:{GROUP}:{item}", action=action))
        def client_can_read():
            login = self.http.post(NACOS + "/auth/user/login", data={
                "username": NAMESPACE, "password": self.secret("nacos-client")}, timeout=5)
            if not login.ok:
                return False
            token = login.json()["accessToken"]
            reply = self.http.get(NACOS + "/client/cs/config", params=dict(
                namespaceId=NAMESPACE, groupName=GROUP, dataId="enjoy-gateway.properties",
                accessToken=token), timeout=4)
            return reply.ok and reply.json().get("code") == 0
        wait_for(client_can_read, "application configuration authorization", 35)
        print("Nacos namespace and restricted client ready", flush=True)

    def instances(self):
        result = self.nacos_request("/admin/ns/instance/list", query=dict(
            namespaceId=NAMESPACE, groupName=GROUP, serviceName="enjoy-search"))
        hosts = result if isinstance(result, list) else result.get("hosts", [])
        return {h["port"]: h["metadata"]["ms-role"] for h in hosts if h.get("healthy") and
                h["ip"] == "127.0.0.1" and h["metadata"].get("ms-env") == "exercise"}

    def middleware(self):
        client = redis.Redis(port=28683, password=self.secret("redis"), socket_timeout=3)
        run_id = wait_for(lambda: client.info("server").get("run_id"), "Redis")
        client.close()
        (self.root / "permit.properties").write_text(
            f"runId={run_id}\nconfigEpoch=0\nrecoveryId={secrets.token_hex(16)}\n", "ascii")
        auth = ("elastic", self.secret("elastic"))
        wait_for(lambda: self.http.get(ES, auth=auth, timeout=3).ok, "Elasticsearch")
        for role, rights in [("writer", ["all"]), ("reader", ["read", "view_index_metadata"])]:
            name = "pilot_" + role
            self.http.put(ES + "/_security/role/" + name, auth=auth, timeout=40, json={
                "indices": [{"names": ["erms-exercise-*"], "privileges": rights}]
            }).raise_for_status()
            self.http.put(ES + "/_security/user/" + name, auth=auth, timeout=40, json={
                "password": self.secret(name), "roles": [name]
            }).raise_for_status()
        print("Read and write roles ready", flush=True)

    def messaging(self):
        for suffix, mode in (("facts","NORMAL"),("due","DELAY")):
            result = self.docker(*self.compose, "exec", "-T", "pilot-broker", "sh", "mqadmin",
                                 "updateTopic", "-n", "pilot-namesrv:9876", "-b", "127.0.0.1:21911",
                                 "-t", "erms-exercise-" + suffix, "-a", "+message.type=" + mode,
                                 "-r", "4", "-w", "4")
            require("success" in result, "RocketMQ topic configuration failed")
        print("Isolated RocketMQ topics ready", flush=True)

    @contextmanager
    def identities(self):
        # Only delete newly created secrets within this run. Keep logs and public certificates for diagnostics.
        keys = self.root / "keys"
        require(self.root.resolve() == self.root and self.root.name == self.scope and
                re.fullmatch(r"er-pg-pilot-[0-9a-f]{12}", self.scope), "Unsafe pilot key path")
        keys.mkdir(mode=0o700)
        issued = [keys / name / "jwt-private.pem" for name in (*runner.JAVA, "login", "vector-worker")]
        if self.business:
            issued.append(keys / "login/owner.key")
        try:
            self._write_identities(keys)
            yield
        finally:
            for file in issued:
                require(file.resolve() == file and file.is_relative_to(keys), "Unexpected pilot key link")
                file.unlink(missing_ok=True)
            self.report["privateKeysRemoved"] = all(not file.exists() for file in issued)

    def _write_identities(self, keys):
        for name in (*runner.JAVA, "login", "vector-worker"):
            lab.keys(keys / name)
        if self.business:
            (keys / "agent/public").mkdir(parents=True)
            (keys / "agent/public/gateway.pem").write_bytes((keys / "gateway/jwt-public.pem").read_bytes())
            (keys / "login/owner.key").write_bytes(secrets.token_bytes(32))
            for directory in ("uploads", "drill"):
                (self.root / directory).mkdir()
        for name in self.services:
            folder = keys / name / "public"
            folder.mkdir()
            for issuer in (*runner.JAVA, "login", *(["vector-worker"] if name == "search" else [])):
                (folder / (issuer + ".pem")).write_bytes((keys / issuer / "jwt-public.pem").read_bytes())

    @staticmethod
    def properties(db):
        for uid in (81, 82):
            pid = uid + 1000
            details = {"orientation": "朝南", "toilet": "PRIVATE"}
            if uid == 81:
                details["photoFileIds"] = [11001]
            unit = dict(code="A", name="整套", monthlyRentFen=(uid - 80) * 220000, area=58.0, details=details)
            snapshot = dict(
                input=dict(title="样例南园二室一厅", city="上海市", province="上海", district="浦东新区",
                           community="南园", rentalMode="WHOLE", description="允许养猫",
                           address=f"演练路 {pid} 号", ownershipFileId=20000 + uid, photoFileIds=[11001],
                           units=[unit]),
                units=[dict(id=uid, **unit)],
            )
            db.execute("""INSERT INTO rental_property(id,owner_user_id,verified_owner_id,rental_mode,
                address_key,status,published,version) VALUES(%s,101,201,'WHOLE',%s,'APPROVED',true,1)""",
                       (pid, hashlib.sha256(str(uid).encode()).hexdigest()))
            db.execute("INSERT INTO rental_unit(id,property_id,unit_code) VALUES(%s,%s,'A')", (uid, pid))
            db.execute("""INSERT INTO property_revision(property_id,revision_number,snapshot_json)
                          VALUES(%s,1,%s)""", (pid, json.dumps(snapshot)))
            # Both issued and historical homes are valid. Older revisions have no housing application.
            if uid == 81:
                db.execute("""INSERT INTO housing_link(housing_id,property_id,fingerprint,confirmed)
                              VALUES(1801,%s,%s,true)""", (pid, hashlib.sha256(b"approved-home-81").hexdigest()))

    def seed(self):
        if not self.from_mysql:
            with self.target("property") as target, target.connect("app") as db, db.transaction():
                self.properties(db)
        with self.target("search") as target:
            pg_semantic.prepare(target, 1)
            with target.connect() as db, db.transaction(force_rollback=True):
                pg_semantic.require_index(db, 1, "exact")
                require(not pg_semantic.index_ready(db, 1, "float32"), "Unexpected prebuilt ANN index")
                db.execute("CREATE INDEX semantic_float32_g1 ON semantic.unit_vector_g1(unit_id)")
                try:
                    pg_semantic.require_index(db, 1, "float32")
                except RuntimeError as exc:
                    require("incompatible vector index" in str(exc), "Unexpected index check failure")
                else:
                    raise RuntimeError("A B-tree was accepted as an HNSW index")
            for precision in ("float32", "half"):
                pg_semantic.build_index(target, 1, precision)
                pg_semantic.build_index(target, 1, precision)
                with target.connect("app") as db:
                    pg_semantic.require_index(db, 1, precision)
            self.report["indexChecks"] = dict(wrongMethodRejected=True, absentDetected=True,
                                              verified=["exact", "float32", "half"])

    @staticmethod
    def stop(process):
        if process.poll() is None:
            process.terminate()
            process.wait(timeout=20)

    def launch(self, stack, name, port, role="writer"):
        runner.check()
        allowed = {24600 + runner.PORTS[n]: n for n in self.services} | {24617: "search", 24627: "search"}
        require(name == allowed.get(port), "Invalid pilot identity")
        env = runner.clean_env()
        env.update(
            MS_ENV="exercise", MS_KEY_DIR=str(self.root / "keys" / name), SERVER_PORT=str(port),
            MS_NACOS_ADDRESS="127.0.0.1:28948", MS_NACOS_NAMESPACE=NAMESPACE, MS_REGISTER_IP="127.0.0.1",
            MS_NACOS_USER=NAMESPACE, MS_NACOS_PASSWORD=self.secret("nacos-client"),
            MS_DISCOVERY_TARGETS=",".join(lab.SERVICES) if self.business else "search,property,promotion",
            MS_AGENT_ORIGIN="http://127.0.0.1:24608", SPRING_MAIN_BANNER_MODE="off",
            SPRING_PROFILES_ACTIVE="cloud", SERVER_FORWARD_HEADERS_STRATEGY="NONE",
        )
        if name != "gateway":
            reader = role == "reader"
            env.update(
                SPRING_PROFILES_ACTIVE="cloud,postgresql", MS_PG_PORT=str(PG), MS_PG_SSLMODE="disable",
                MS_PG_USER="ms_exercise_" + name + ("_reader" if reader else ""),
                MS_PG_PASSWORD=self.secret(name + (".reader" if reader else "")),
                MS_JOBS_ENABLED="true" if name == "search" and not reader else "false",
                MS_REDIS_SENTINELS="127.0.0.1:28684,127.0.0.1:28685,127.0.0.1:28686",
                REDIS_DATABASE="0", REDIS_PASSWORD=self.secret("redis"),
                CACHE_MASTER_PERMIT_FILE=str(self.root / "permit.properties"),
                APP_BOOKING_MQ_ENABLED="false", APP_BUSINESSCACHE_REPLICAACKENABLED="false",
                APP_PHASE3_ENABLED="false" if name == "search" else "true",
                APP_PHASE4_ENABLED="false" if name == "search" else "true",
                MS_MQ_NAMESRV="127.0.0.1:29766",
            )
        if self.business and name != "gateway":
            env.update(MS_JOBS_ENABLED="false" if reader else "true", APP_BOOKING_MQ_ENABLED="true",
                       APP_PHASE3_ENABLED="true", APP_PHASE4_ENABLED="true")
            if name == "user":
                env.update(JWT_KEY_DIRECTORY=str(self.root / "keys/login"),
                           OWNER_IDENTITY_KEY_FILE=str(self.root / "keys/login/owner.key"),
                           FILE_STORAGE_ROOT=str(self.root / "uploads"), REGISTRATION_CODE_KEY=self.secret("codes"),
                           SMTP_HOST="127.0.0.1", SMTP_PORT="24620", SMTP_TLS_MODE="LOCAL",
                           SMTP_FROM="exercise@example.invalid")
            if name == "message":
                env["WS_ALLOWED_ORIGINS"] = "http://127.0.0.1:24600"
            if name in ("trade", "wallet"):
                env["SPRING_PROFILES_ACTIVE"] += ",demo"
                env["MS_DRILL_DIR"] = str(self.root / "drill")
        if name == "search":
            env.update(MS_SEARCH_ROLE=role, MS_ELASTIC_USER="pilot_" + role,
                       MS_ELASTIC_ORIGIN=ES, MS_ELASTIC_PASSWORD=self.secret("pilot_" + role),
                       MS_SEMANTIC_ENABLED="true", MS_SEMANTIC_PLAN="half" if reader else "float32")
        return self.start_java(stack, name, port, env)

    def start_java(self, stack, name, port, env):
        runner.check()
        require(name in self.services and env.get("MS_ENV") == "exercise" and env.get("SERVER_PORT") == str(port)
                and env.get("MS_KEY_DIR") == str(self.root / "keys" / name), "Wrong exercise identity")
        jar = releases.built(name)
        require(jar.is_file(), "Build Java services before running the pilot")
        home = self.root / str(port)
        home.mkdir(exist_ok=True)
        with (home / "service.log").open("ab") as log:
            process = subprocess.Popen(
                [str(runner.jdk21() / "bin/java.exe"), "-Xmx230m", "-XX:ActiveProcessorCount=2",
                 "-Dfile.encoding=UTF-8", "-Duser.home=" + str(home), "-jar", str(jar)],
                cwd=home, env=env, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
                creationflags=subprocess.CREATE_NO_WINDOW,
            )
        stack.callback(self.stop, process)
        return process

    def ready(self, process, port, path):
        def probe():
            require(process.poll() is None, f"Process stopped. Inspect pilot {port}/service.log")
            response = self.http.get(f"http://127.0.0.1:{port}" + path, timeout=3)
            return response.status_code == 200 and response.json().get("status") == "UP"
        wait_for(probe, str(port) + path, timeout=120)
        print("UP", port, flush=True)

    def rpc(self, port, method, path, role="TENANT", body=None, expected=(200,)):
        now = int(time.time())
        claims = dict(iss="erms/exercise/gateway", aud="erms/exercise/search", iat=now, exp=now + 18,
                      sub="102", token_use="delegate", scope=method + " " + path, username="synthetic",
                      roles=[role], sid=str(uuid.uuid4()), jti=str(uuid.uuid4()),
                      requestId=str(uuid.uuid4()), ip="127.0.0.1")
        key = (self.root / "keys/gateway/jwt-private.pem").read_bytes()
        token = jwt.encode(claims, key, algorithm="RS256", headers={"kid": "gateway"})
        response = self.http.request(method, f"http://127.0.0.1:{port}" + path, json=body,
                                     headers={"X-Er-Delegation": token}, timeout=30)
        require(response.status_code in expected, f"{path} returned {response.status_code}")
        return response

    def sentinel(self):
        # This anonymous route is rejected by the gateway before any Agent or model can be called.
        url = "http://127.0.0.1:24600/api/agent/v1/sessions"
        first = self.http.get(url, timeout=10)
        require(first.status_code == 401, "Expected anonymous session denial")
        for _ in range(6):
            r = self.http.get(url, timeout=4)
            if r.status_code == 429:
                require(r.headers.get("Retry-After") == "1" and r.json().get("code") == 42901,
                        "Missing Sentinel rejection envelope")
                wait_for(lambda: self.http.get(url, timeout=4).status_code == 401, "Sentinel reset", 8)
                self.report["sentinel"] = [401, 429, 401]
                print("Sentinel isolated route limit and recovery passed", flush=True)
                return
        raise RuntimeError("Nacos route limit did not take effect")

    def project(self, generation):
        with self.target("search") as target, target.connect() as db:
            def scanned():
                state = pg_semantic.report(db, generation)
                return state["scanned"] and state["tasks"] == 2 and not state["es_pending"]
            wait_for(scanned, "public projection")
        env = dict(runner.clean_env(), RENT_ENV="exercise", RENT_VECTORS="offline",
                   RENT_VECTOR_WORKER_KEY=str(self.root / "keys/vector-worker/jwt-private.pem"),
                   ER_EXERCISE_GENERATION=str(generation),
                   PYTHON_DOTENV_DISABLED="1")
        task = subprocess.run([str(lab.AGENT / ".venv/Scripts/python.exe"), "-B", "-X", "utf8",
                               "-m", "evals.pg_projection_fixture"],
                              cwd=lab.AGENT, env=env, capture_output=True, timeout=40)
        require(not task.returncode, "Projection worker did not commit the two approved synthetic units")
        result = json.loads(task.stdout)
        require(result == dict(generation=generation, committed=2, modelCalls=0), "Unexpected worker result")
        return result

    def vector_worker(self):
        self.report["worker"] = self.project(1)
        with self.target("search") as target:
            self.report["switch"] = pg_semantic.select_slot(target, 1, "shadow", 0, plan="float32")
            try:
                pg_semantic.select_slot(target, 1, "shadow", 0, plan="float32")
            except RuntimeError as exc:
                require(str(exc) == "Active generation changed", "Unexpected activation failure")
                self.report["staleSwitchRejected"] = True
            else:
                raise RuntimeError("Stale activation succeeded")
        if self.from_mysql:
            import pg_runtime
            for plan in ("exact", "float32", "half"):
                cfg = dict(environment="exercise", postgres={"search": self.scope}, discovery=False,
                           targets=[], vectors="shadow", plan=plan, modelAccess="offline")
                pg_runtime.Profile("exercise", cfg, {"search": self.secret("search")}, {}, pg_port=PG).verify()
            self.report["indexChecks"]["shadowProfileVerified"] = True
        for port in (24607, 24617):
            ctx = self.rpc(port, "GET", "/api/rent-assistant/vector-context").json()["data"]
            require(ctx["ready"] and ctx["generation"] == 1, "Wrong active generation")
            ask = dict(generation=1, model=ctx["model"], template=ctx["template"], vector=[0., 1.] + [0.] * 1022,
                       city="上海", district="浦东新区", rentalMode="WHOLE", minRentFen=10, maxRentFen=320000,
                       exclude=[], keywordIds=[81, 82], limit=80)
            broad = dict(ask, city=None, district=None, maxRentFen=None)
            both = self.rpc(port, "POST", "/api/rent-assistant/vector-candidates", body=broad).json()["data"]
            require([row["unitId"] for row in both["hits"]] == [81, 82], "Wrong broad vector order")
            data = self.rpc(port, "POST", "/api/rent-assistant/vector-candidates", body=ask).json()["data"]
            require([row["unitId"] for row in data["hits"]] == [81] and set(data["keys"]) == {"81", "82"},
                    "Inconsistent search result")
        self.report["vectorQueries"] = {"float32": [81], "half": [81]}
        with self.target("search") as target:
            pg_semantic.prepare(target, 2)
        self.report["secondWorker"] = self.project(2)
        with self.target("search") as target:
            try:
                pg_semantic.select_slot(target, 2, "shadow", 1, plan="half")
            except RuntimeError as exc:
                require("Missing half HNSW" in str(exc), "Unexpected index guard failure")
                self.report["indexChecks"]["missingAtSwitchRejected"] = True
            else:
                raise RuntimeError("Activated a generation without the requested HNSW index")
            for plan in ("float32", "half"):
                pg_semantic.build_index(target, 2, plan)
            self.report["secondSwitch"] = pg_semantic.select_slot(target, 2, "shadow", 1, plan="half")
        self.check_generation(2, stale=1, expected_ids=[81, 82])
        print("Verified both precision paths, generation switch and stale reads", flush=True)

    def check_generation(self, generation, *, stale, expected_ids):
        for port in (24607, 24617):
            ctx = self.rpc(port, "GET", "/api/rent-assistant/vector-context").json()["data"]
            require(ctx["ready"] and ctx["generation"] == generation, "Reader observed the wrong generation")
            query = dict(generation=stale, model=ctx["model"], template=ctx["template"],
                         vector=[0., 1.] + [0.] * 1022, exclude=[], keywordIds=[81, 82], limit=80)
            route = "/api/rent-assistant/vector-candidates"
            self.rpc(port, "POST", route, body=query, expected=(409,))
            query["generation"] = generation
            data = self.rpc(port, "POST", route, body=query).json()["data"]
            require(data["generation"] == generation and [hit["unitId"] for hit in data["hits"]] == expected_ids
                    and set(data["keys"]) == {str(uid) for uid in expected_ids}, "Stale hits or document keys")
        self.report.setdefault("generationReads", []).append(
            dict(generation=generation, staleStatus=409, instances=2, visible=expected_ids))

    def block_index(self, blocked):
        auth = ("elastic", self.secret("elastic"))
        response = self.http.put(ES + "/erms-exercise-units-*/_settings", auth=auth, timeout=10,
                                 json={"index.blocks.write": blocked})
        require(response.ok and response.json().get("acknowledged"), "ES exercise block change failed")

    def withdraw_unit(self):
        # A source commit including the matching outbox event. Only the exercise DB created by this process.
        key = "HomeChanged_1082_2"
        with self.target("property") as target, target.connect("app") as db, db.transaction():
            changed = db.execute("""UPDATE rental_property SET published=false,version=2
                                    WHERE id=1082 AND version=1 AND published""").rowcount
            require(changed == 1, "Unexpected source record")
            payload = json.dumps(dict(id=1082, version=2, visible=False, title=None, photo=None))
            db.execute("""INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,
                    aggregate_id,aggregate_version,payload_json,delivery_channel)
                    VALUES(%s,'HomeChanged',2,'PROPERTY',1082,2,%s,'FACT')""", (key, payload))
            db.execute("INSERT INTO fact_trace VALUES(%s,%s)", (key, str(uuid.uuid4())))
        with self.target("search") as target, target.connect() as db:
            def pending():
                return db.execute("""SELECT count(*) FROM index_work WHERE event_id=%s AND failures>0""",
                                  (key,)).fetchone()[0]
            self.report["blockedTasks"] = wait_for(pending, "persisted task during ES write block")
            require(db.execute("""SELECT count(*) FROM event_receipt WHERE source='property' AND event_id=%s""",
                               (key,)).fetchone() == (1,), "Missing or duplicate receipt")
            wait_for(lambda: db.execute("""SELECT count(*) FROM semantic.unit_state
                    WHERE generation IN (1,2) AND unit_id=82 AND tombstone AND doc_key IS NULL
                    AND content_key IS NULL AND revision=2""").fetchone() == (2,), "both semantic withdrawals")
            require(db.execute("""SELECT count(*) FROM semantic.unit_vector WHERE generation IN (1,2)
                                  AND unit_id=82""").fetchone() == (0,), "Withdrawn vector still present")
            require(db.execute("""SELECT generation,SUM(units) FROM semantic.region WHERE generation IN (1,2)
                                  GROUP BY generation ORDER BY generation""").fetchall() == [(1,1),(2,1)],
                    "Region dictionary disagrees with withdrawal")
        self.check_generation(2, stale=1, expected_ids=[81])

    def verify_resumed(self):
        with self.target("search") as target, target.connect() as db:
            wait_for(lambda: db.execute("SELECT count(*) FROM index_work").fetchone() == (0,),
                     "durable ES work queue")
            counts = db.execute("""SELECT count(*),count(*) FILTER (WHERE c.version=2 AND NOT c.visible)
                        FROM index_generation g LEFT JOIN index_checkpoint c
                        ON c.generation=g.generation AND c.object_id=82
                        WHERE g.kind='units' AND g.phase IN ('LIVE','STANDBY')""").fetchone()
            require(counts[0] == counts[1] and counts[0] >= 2, "Both ES aliases must include the withdrawal")
        self.report["recoveredGenerations"] = counts[0]
        self.report["remainingWork"] = 0
        wait_for(lambda: self.query(1), "withdrawal visible at the gateway")
        # Rebuild the former standby from current authority before restoring its alias.
        with self.target("search") as target, target.connect() as db:
            def live():
                return db.execute("SELECT generation FROM index_generation WHERE kind='units' AND phase='LIVE'").fetchall()
            before = live()
            changed = self.rpc(24607, "POST", "/api/admin/search/units/rollback", "ADMIN").json()["data"]
            require(len(before) == 1 and live() == [(changed,)] and before != [(changed,)], "ES alias did not change")
            wait_for(lambda: self.query(1), "fresh results after ES alias rollback")
            self.report["esRollback"] = {"aliasChanged": True, "visible": 1}
            self.report["shadowRollback"] = pg_semantic.select_slot(target, 1, "shadow", 2, plan="float32")
        self.check_generation(1, stale=2, expected_ids=[81])
        print("ES outage, restart, withdrawal, queue drain and both index rollbacks passed", flush=True)

    def query(self, expected=2):
        response = self.http.get("http://127.0.0.1:24600/api/properties", params={"q": "样例"}, timeout=8)
        return response.status_code == 200 and response.json()["data"]["total"] == expected

    def verify_cluster(self, stack):
        self.seed()
        if self.business:
            import pg_business
            import pg_gateway
            pg_gateway.start(self, stack, wait_for)
            pg_business.seed(self)
            self.report["buckets"] = pg_business.buckets(self)
            print("Verified three populated bucket roundtrips and stale epoch refusal", flush=True)
            for group in (("user","wallet"),("message","trade")):
                workers = [(24600 + runner.PORTS[s], self.launch(stack, s, 24600 + runner.PORTS[s])) for s in group]
                for port, process in workers:
                    self.ready(process, port, "/actuator/health/infra")
        units = [(port, self.launch(stack, service, port)) for service, port in [
            ("gateway", 24600), ("property", 24602), ("promotion", 24603)]]
        for port, process in units:
            self.ready(process, port, "/api/health" if port == 24600 else "/actuator/health/infra")
        writer = self.launch(stack, "search", 24607)
        self.ready(writer, 24607, "/actuator/health/readiness")
        reader = self.launch(stack, "search", 24617, "reader")
        self.ready(reader, 24617, "/actuator/health/readiness")
        wait_for(lambda: self.instances() == {24607:"writer",24617:"reader"}, "two search instances")
        self.report["readerAdmin"] = [
            self.rpc(24617, "POST", "/api/admin/search/units/" + action, "ADMIN",
                     expected=(403,503)).status_code for action in ("rebuild", "rollback")
        ]
        self.sentinel()
        with self.target("search") as target, target.connect("reader") as reader_db:
            try:
                reader_db.execute("UPDATE index_generation SET cursor_id=0 WHERE false")
            except psycopg.errors.InsufficientPrivilege:
                self.report["readerDbWriteRefused"] = True
            else:
                raise RuntimeError("Reader has database write privilege")
        self.rpc(24607, "POST", "/api/admin/search/units/rebuild", "ADMIN")
        self.vector_worker()
        wait_for(self.query, "two non-empty filtered search results")
        if self.business:
            self.report["business"] = pg_business.Business(self).run()
            self.report["gateway"] = pg_gateway.exercise(self)
        contender = self.launch(stack, "search", 24627)
        require(contender.wait(timeout=90) != 0 and b"Background worker already running" in
                (self.root / "24627/service.log").read_bytes(), "Expected the second writer to be rejected")
        self.report["writerConflictRejected"] = True
        self.stop(writer)
        wait_for(lambda: self.instances() == {24617:"reader"}, "writer deregistration")
        wait_for(self.query, "gateway reader routing")
        require(all(self.query() for _ in range(3)), "Remaining reader did not serve all requests")
        self.report["successfulReadsAfterFailover"] = 3
        print("Read failover and writer exclusion passed", flush=True)
        if self.business:
            writer = self.launch(stack, "search", 24607)
            self.ready(writer, 24607, "/actuator/health/readiness")
            self.block_index(True)
            try:
                self.withdraw_unit()
                self.stop(writer)
            finally:
                self.block_index(False)
            wait_for(lambda: self.instances() == {24617: "reader"}, "outage test writer exit")
            resumed = self.launch(stack, "search", 24607)
            self.ready(resumed, 24607, "/actuator/health/readiness")
            self.verify_resumed()

    def run(self, *, infra_only=False, restore=False, java_it=False, agent_it=False):
        require(not agent_it or self.business, "Agent integration tests require --business")
        started = time.monotonic()
        with self.infrastructure():
            self.databases(pg_migrate.SERVICES)
            if java_it:
                self.java_integration()
            self.nacos()
            if self.from_mysql and not infra_only:
                self.verify_artifacts()
            self.middleware()
            if self.business:
                self.agent_database(agent_it=agent_it)
                self.messaging()
            if not infra_only:
                with self.identities(), ExitStack() as stack:
                    self.verify_cluster(stack)
            if self.recovery:
                import pg_recovery
                self.report["recovery"] = pg_recovery.Drill(self, wait_for).run()
            if restore:
                import pg_snapshot
                self.report["restore"] = pg_snapshot.rehearsal(self)
        runner.check()
        self.report["elapsedSeconds"] = round(time.monotonic() - started, 2)
        lab.write_json(self.root / "report.json", self.report)
        print(json.dumps(self.report, ensure_ascii=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--infra-only", action="store_true")
    parser.add_argument("--java-it", action="store_true", help="Run the PostgreSQL integration tests before startup")
    parser.add_argument("--agent-it", action="store_true", help="Include the Agent PostgreSQL booking tests")
    parser.add_argument("--business", action="store_true", help="Include RocketMQ and the trade/wallet exercise")
    parser.add_argument("--recovery", action="store_true", help="Rehearse standby promotion and named WAL recovery")
    parser.add_argument("--restore", action="store_true", help="Check all logical restores after stopping the clients")
    parser.add_argument("--from-mysql", action="store_true",
                        help="Copy a frozen seven-database MySQL fixture through pg_copy before starting Java")
    args = parser.parse_args()
    try:
        require(__debug__, "Assertions must stay enabled")
        Pilot(args.business, args.from_mysql, recovery=args.recovery).run(
            infra_only=args.infra_only, restore=args.restore, java_it=args.java_it, agent_it=args.agent_it)
    except (requests.RequestException, OSError, KeyError, ValueError, redis.RedisError,
            subprocess.SubprocessError, psycopg.Error) as exc:
        state = (" " + str(exc.sqlstate)) if isinstance(exc, psycopg.Error) else ""
        sys.exit("Pilot stopped: " + type(exc).__name__ + state)
