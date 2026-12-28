"""Explicit local service targets. Credentials are read from pinned files, never inherited.

This module has no PostgreSQL imports on the original MySQL-only startup path.
A candidate is checked independently; changing the active selection requires a stopped
deployment. A previous PostgreSQL writer cannot be pointed back at MySQL by this tool.
"""
from __future__ import annotations

import hashlib
import json
import re
import socket
from dataclasses import dataclass, field
from pathlib import Path
from urllib.parse import quote

import lab

MODES = {"off", "shadow", "pgvector", "milvus"}
KEYS = {"environment", "postgres", "discovery", "targets", "vectors", "plan", "modelAccess"}
PG_PORT = 25432
NACOS_PORT = 28848


def _file(path: Path) -> bytes:
    if path.resolve() != path or not path.is_file():
        raise RuntimeError("Missing or linked runtime file: " + path.name)
    return path.read_bytes()


def _digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _validate(env, config):
    # Read old signed target files without modifying their digest. They never opt in to cloud calls.
    if isinstance(config, dict) and "billing" in config and "modelAccess" not in config:
        config = dict(config)
        if config.pop("billing") not in ("offline", "existing"):
            raise RuntimeError("Invalid legacy target")
        config["modelAccess"] = "offline"
    if (not isinstance(config, dict) or set(config) - {"pgvectorPercent"} != KEYS
            or config["environment"] != env):
        raise RuntimeError("Invalid local target file or environment")
    pg, destinations = config["postgres"], config["targets"]
    if not isinstance(pg, dict) or not set(pg) <= set(lab.SERVICES) | {"agent"}:
        raise RuntimeError("Unknown PostgreSQL destination")
    for name, snapshot in pg.items():
        pattern = r"[0-9a-f]{64}" if name == "agent" else r"[A-Za-z0-9_.-]{1,100}"
        if not isinstance(snapshot, str) or not re.fullmatch(pattern, snapshot) or snapshot == "empty":
            raise RuntimeError("Imported snapshot identity required: " + name)
    if ("wallet" in pg) != ("trade" in pg):
        raise RuntimeError("Switch wallet and trade together")
    if type(config["discovery"]) is not bool or not isinstance(destinations, list) or any(
        name not in (*lab.SERVICES, "agent") for name in destinations
    ) or len(set(destinations)) != len(destinations) or (destinations and not config["discovery"]):
        raise RuntimeError("Invalid service discovery targets")
    if config["vectors"] not in MODES or config["plan"] not in {"off", "exact", "half", "float32"}:
        raise RuntimeError("Unknown retrieval mode")
    if "pgvectorPercent" in config:
        percent = config["pgvectorPercent"]
        if config["vectors"] != "pgvector" or type(percent) is not int or percent not in (5, 25, 100):
            raise RuntimeError("pgvectorPercent must be 5, 25 or 100 in pgvector mode")
    if config["plan"] != "off" and "search" not in pg:
        raise RuntimeError("The semantic projection requires a PostgreSQL search service")
    if config["vectors"] in {"pgvector", "shadow"} and config["plan"] == "off":
        raise RuntimeError("Remote vector queries require the search projection")
    if config["modelAccess"] not in ("offline", "cloud"):
        raise RuntimeError("Unknown model access mode")


@dataclass(frozen=True)
class Profile:
    env: str
    config: dict
    secrets: dict = field(repr=False)
    hashes: dict
    pg_port: int = PG_PORT
    nacos_port: int = NACOS_PORT

    @property
    def postgres(self):
        return self.config["postgres"]

    @property
    def model_access(self):
        if self.config["vectors"] == "off":
            return "offline"
        return self.config.get("modelAccess", "offline")

    @property
    def needs_milvus(self):
        mode = self.config["vectors"]
        return mode in {"milvus", "shadow"} or (mode == "pgvector" and self.config.get("pgvectorPercent", 100) < 100)

    @property
    def signature(self):
        return _digest(json.dumps([self.config, self.hashes], sort_keys=True).encode())

    def runtime(self, service, variables):
        """Only copy the selected unit's application credentials into its clean environment."""
        mode = self.config["vectors"]
        # Only a launcher can supply a model secret path to the online Agent.
        for name in ("DASHSCOPE_API_KEY", "RENT_MODEL_SECRET", "RENT_INDEX_DOCUMENTS", "RENT_REPLAY_CAPTURE"):
            variables.pop(name, None)
        if service == "agent":
            variables["RENT_PLATFORM_VECTORS"] = mode
            if "agent" in self.postgres:
                db = f"ms_{self.env}_agent"
                password = quote(self.secrets["agent"], safe="")
                variables["RENT_AGENT_POSTGRES_URL"] = (
                    f"postgresql://{db}:{password}@127.0.0.1:{self.pg_port}/{db}?sslmode=disable"
                )
            variables.pop("RENT_PGVECTOR_PERCENT", None)
            if mode == "pgvector":
                variables["RENT_PGVECTOR_PERCENT"] = str(self.config.get("pgvectorPercent", 100))
            if not self.needs_milvus:
                for key in list(variables):
                    if key.startswith("RENT_MILVUS") or key == "RENT_INDEX_DIR":
                        variables.pop(key)
                variables["RENT_MILVUS"] = "0"
            if self.model_access == "offline":
                variables.update(RENT_VECTORS="offline", RENT_RERANK="0")
            else:
                variables.update(RENT_VECTORS="cloud", RENT_RERANK="1")
            return
        if service not in (*lab.SERVICES, "gateway"):
            return
        profiles = list(filter(None, variables.get("SPRING_PROFILES_ACTIVE", "").split(",")))
        if self.config["discovery"]:
            profiles.append("cloud")
            variables.update(MS_NACOS_ADDRESS=f"127.0.0.1:{self.nacos_port}",
                             MS_REGISTER_IP="127.0.0.1", MS_NACOS_NAMESPACE="enjoyrent-" + self.env,
                             MS_NACOS_USER="enjoyrent-" + self.env, MS_NACOS_PASSWORD=self.secrets["nacos"],
                             MS_DISCOVERY_TARGETS=",".join(self.config["targets"]))
        if service in self.postgres:
            profiles.append("postgresql")
            variables.pop("MS_DB_PASSWORD", None)
            variables.update(MS_PG_HOST="127.0.0.1", MS_PG_PORT=str(self.pg_port), MS_PG_SSLMODE="disable",
                             MS_PG_USER=f"ms_{self.env}_{service}", MS_PG_PASSWORD=self.secrets[service])
            if service == "search" and self.config["plan"] != "off":
                variables.update(MS_SEMANTIC_ENABLED="true", MS_SEMANTIC_PLAN=self.config["plan"],
                                 MS_SEMANTIC_SLOT="active" if mode == "pgvector" else "shadow")
        if profiles:
            variables["SPRING_PROFILES_ACTIVE"] = ",".join(profiles)

    def connect(self, name):
        from pg_migrate import Target
        if name not in self.postgres:
            raise RuntimeError("Database not in the pinned release")
        target = Target(self.env, name, port=self.pg_port, sslmode="disable")
        return target._open(target.db, target.db, self.secrets[name])

    def history(self, service):
        with self.connect(service) as db:
            versions = db.execute("SELECT version,checksum,source_id FROM pg_release_history ORDER BY version").fetchall()
            if not versions or versions[0][2] != self.postgres[service]:
                raise RuntimeError("Wrong imported PostgreSQL snapshot: " + service)
            if db.execute("""SELECT has_schema_privilege('public','CREATE') OR
                    has_table_privilege('operation_event','UPDATE,DELETE,TRUNCATE') OR
                    has_table_privilege('pg_migration_history','UPDATE,INSERT,DELETE,TRUNCATE')""").fetchone()[0]:
                raise RuntimeError("Excessive PostgreSQL runtime privileges: " + service)
            return {name: checksum for name, checksum, _ in versions}

    def verify(self):
        if self.config["discovery"]:
            for port in (self.nacos_port, self.nacos_port + 1000):
                with socket.create_connection(("127.0.0.1", port), timeout=3):
                    pass
        for service in self.postgres:
            if service == "agent":
                with self.connect("agent") as db:
                    if db.execute("""SELECT environment,version,source_sha256 FROM agent_schema
                                     WHERE singleton""").fetchall() != [(self.env, 1, self.postgres["agent"])]:
                        raise RuntimeError("Wrong Agent installation or SQLite snapshot")
                continue
            from pg_migrate import Target, versioned_scripts
            if self.history(service) != {v: h for v, h, _ in versioned_scripts(Target(self.env, service))}:
                raise RuntimeError("PostgreSQL release history mismatch: " + service)
        if self.config["vectors"] in {"pgvector", "shadow"}:
            slot = "active" if self.config["vectors"] == "pgvector" else "shadow"
            with self.connect("search") as db:
                row = db.execute("""SELECT g.generation FROM semantic.active_generation a
                          JOIN semantic.generation g USING(generation) WHERE a.slot=%s AND g.phase='READY'
                          AND g.environment=%s AND g.scanned AND g.dimensions=1024 AND g.model='text-embedding-v4'
                          AND g.template='rent-v1'""", (slot, self.env)).fetchone()
                if not row:
                    raise RuntimeError("No verified generation for " + slot)
                from pg_semantic import require_index
                require_index(db, row[0], self.config["plan"])
        return {"environment": self.env, "postgres": sorted(self.postgres), "cloud": self.config["discovery"],
                "vectors": self.config["vectors"], "signature": self.signature,
                "pgvectorPercent": self.config.get("pgvectorPercent", 100)
                if self.config["vectors"] == "pgvector" else 0}


def _read(env, config):
    _validate(env, config)
    secrets, hashes = {}, {}
    folder = lab.LOCAL / "pgcloud" / env
    for key in [*config["postgres"], *(["nacos"] if config["discovery"] else [])]:
        raw = _file(folder / (key + ".secret"))
        password = raw.decode("utf8").rstrip("\r\n")
        if not password or any(ord(c) < 32 for c in password):
            raise RuntimeError("Invalid service credential: " + key)
        secrets[key], hashes[key] = password, _digest(raw)
    if len(set(secrets.values())) != len(secrets):
        raise RuntimeError("Service credentials must be distinct")
    if config["plan"] != "off":
        public = lab.LOCAL / env / "delegation/search/public/vector-worker.pem"
        hashes["worker-public"] = _digest(_file(public))
    return Profile(env, config, secrets, hashes)


def _pins(env):
    return lab.LOCAL / env / "runtime-targets.json", lab.LOCAL / f"runtime-{env}.sha256"


def _seal(config, signature):
    return _digest(json.dumps(config, sort_keys=True).encode()) + ":" + signature


def load(env):
    if env not in lab.ENVS:
        return None
    active, stamp = _pins(env)
    if not (active.exists() or stamp.exists() or active.is_symlink() or stamp.is_symlink()):
        return None
    config = json.loads(_file(active))
    profile = _read(env, config)
    if _seal(config, profile.signature) != _file(stamp).decode("ascii"):
        raise RuntimeError("Runtime target or credential changed. Verify and pin the release before starting.")
    return profile


def candidate(env, *, pin=False):
    if env not in lab.ENVS:
        raise RuntimeError("Expected dev or test")
    import runner
    runner.check()
    cfg = json.loads(_file(lab.LOCAL / "pgcloud" / env / "candidate.json"))
    profile = _read(env, cfg)
    active, stamp = _pins(env)
    if active.exists() or stamp.exists():
        old = json.loads(_file(active))
        _validate(env, old)
        if not _file(stamp).decode("ascii").startswith(_seal(old, "")):
            raise RuntimeError("Restore the prior target record before a new selection")
        if not old["postgres"].items() <= cfg["postgres"].items():
            raise RuntimeError("No automatic reversal or replacement of PostgreSQL writers")
    result = profile.verify()
    import releases
    releases.check_selected(env, profile)
    if pin:
        if any(runner.owned(runner.path(env, unit)) for unit in (*runner.PORTS, "demo")):
            raise RuntimeError("Stop this environment before changing service targets")
        import preflight
        preflight.listeners()
        runner.check()
        lab.write_json(active, cfg)
        temporary = stamp.with_suffix(".new")
        with temporary.open("x", encoding="ascii") as f:
            f.write(_seal(cfg, profile.signature))
        temporary.replace(stamp)
        if load(env).signature != profile.signature:
            raise RuntimeError("Runtime pin verification failed")
    return result
