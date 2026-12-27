"""Physical recovery rehearsal on copies of a labelled exercise cluster. No external target options."""
from __future__ import annotations

import os
import re
import time
from dataclasses import replace

import pg_snapshot

ROOT = "/tmp/enjoy-pg-recovery"
PRIMARY, STANDBY = 25535, 25536
PORTS = {"source": 5432, "primary": 5433, "standby": 5434, "restore": 5433, "reseed": 5433}
MARKER_DATABASES = ("wallet", "trade")


def require(ok, message):
    if not ok:
        raise RuntimeError("Isolated recovery: " + message)


def guard(pilot):
    require(re.fullmatch(r"er-pg-pilot-[a-f0-9]{12}", pilot.scope) and pilot.recovery
            and pilot.report.get("environment") == "exercise" and pilot.report.get("scope") == pilot.scope
            and pilot.docker_env.get("ER_PG_SCOPE") == pilot.scope, "expected a disposable exercise")
    pilot.check_ownership(complete=True)


def verify_markers(seen, expected):
    require(set(seen) == set(MARKER_DATABASES) and all(ids == list(expected) for ids in seen.values()),
            "missing, duplicate or unexpected committed marker")
    return sum(map(len, seen.values()))


def elapsed(start):
    return round(time.monotonic() - start, 3)


class Drill:
    """Two loopback endpoints, distinct socket ports and disposable data directories.

    PGDATA (the original exercise source) is never a pg_ctl target. Its postmaster remains
    available for a final comparison and the subsequent independent logical restore.
    """
    def __init__(self, pilot, wait_for):
        from pg_migrate import SERVICES
        guard(pilot)
        self.pilot = pilot
        self.wait = wait_for
        self.services = (*SERVICES, "agent") if "agent" in pilot.report else SERVICES
        self.baseline = {}
        self.running = {}
        self.result = {"mode": "single-host exercise", "verifiedBackups": 0, "modelCalls": 0}

    def command(self, *args):
        return self.pilot.docker(*self.pilot.compose, "exec", "-T", "-u", "postgres", "postgres", *args)

    def session(self, port, service=None):
        require(port in (PRIMARY, STANDBY) and service in (*MARKER_DATABASES, None), "unexpected probe target")
        with self.pilot.target(service or "wallet") as base:
            target = replace(base, port=port)
            name = target.db if service else "postgres"
            db = target._open(name, "postgres", os.environ["MS_PG_ADMIN_PASSWORD"])
        try:
            db.execute("SET statement_timeout='20s'")
            require(port in self.running and db.execute("SHOW data_directory").fetchone()[0]
                    == ROOT + "/" + self.running[port], "wrong physical database directory")
            return db
        except Exception:
            db.close()
            raise

    def snapshot(self, port=None):
        sums = dict(relations=0, rows=0, sequences=0, differences=0)
        for service in self.services:
            with self.pilot.target(service) as target:
                if port:
                    require(port in (PRIMARY, STANDBY), "unexpected snapshot endpoint")
                    target = replace(target, port=port)
                with target.connect() as db:
                    actual = pg_snapshot.fingerprint(db)
                if not self.baseline.get(service):
                    require(port is None, "missing exercise baseline")
                    self.baseline[service] = actual
                counts = pg_snapshot.compare(self.baseline[service], actual)
                for key in sums:
                    sums[key] += counts[key]
        return dict(databases=len(self.services), **sums)

    def backup(self, source, destination):
        require((source, destination) in (("source", "primary"), ("primary", "restore"),
                                         ("standby", "reseed")), "unexpected backup direction")
        path = ROOT + "/" + destination
        self.command("pg_basebackup", "-h", "/var/run/postgresql", "-p", str(PORTS[source]), "-U", "postgres",
                     "-w", "-D", path, "--checkpoint=fast", "-X", "stream", "--manifest-checksums=SHA256")
        self.command("pg_verifybackup", "--quiet", path)
        self.result["verifiedBackups"] += 1

    def start(self, node):
        require(node in ("primary", "standby", "restore", "reseed"), "no original startup permitted")
        port = STANDBY if node == "standby" else PRIMARY
        require(port not in self.running, "recovery endpoint already in use")
        folder = ROOT + "/" + node
        settings = ["max_connections=110", "shared_buffers='32MB'", "max_wal_size='192MB'",
                    "hot_standby=on", "unix_socket_directories='/var/run/postgresql'",
                    "port=" + str(PORTS[node]), "listen_addresses='*'"]
        if node == "primary":
            settings.extend(["archive_mode=on",
                             f"archive_command='test ! -f {ROOT}/archive/%f && cp %p {ROOT}/archive/%f'"])
        elif node == "restore":
            settings.extend(["archive_mode=off", "recovery_target_timeline='current'",
                             f"restore_command='cp {ROOT}/archive/%f %p'",
                             "recovery_target_name='er_before_second_pair'", "recovery_target_action='pause'"])
            self.command("touch", folder + "/recovery.signal")
        else:
            upstream = PORTS["primary" if node == "standby" else "standby"]
            settings.extend(["archive_mode=off", "primary_conninfo='host=/var/run/postgresql "
                             f"port={upstream} user=postgres application_name=er_{node}'"])
            self.command("touch", folder + "/standby.signal")
        # All configuration is fixed, with no user data, passwords, or SQL in the shell script.
        self.command("sh", "-ec", 'out=$1; shift; printf "%s\\n" "$@" >> "$out"',
                     "write-settings", folder + "/postgresql.auto.conf", *settings)
        try:
            # Recovery can fsync thousands of restored files before accepting connections.
            self.command("pg_ctl", "-D", folder, "-t", "135", "-l", folder + ".log", "-w", "start")
        except RuntimeError as exc:
            raise RuntimeError("Could not start temporary recovery instance " + node) from exc
        self.running[port] = node

    def stop(self, node):
        require(node in ("primary", "standby", "restore", "reseed"), "no original shutdown permitted")
        port = STANDBY if node == "standby" else PRIMARY
        require(self.running.get(port) == node, "recovery endpoint not owned by this node")
        mode = "immediate" if node == "primary" else "fast"
        self.command("pg_ctl", "-D", ROOT + "/" + node, "-m", mode, "-w", "-t", "35", "stop")
        self.command("test", "!", "-f", ROOT + "/" + node + "/postmaster.pid")
        del self.running[port]

    def read(self, port, expected):
        pairs = {}
        for service in MARKER_DATABASES:
            with self.session(port, service) as db:
                pairs[service] = [r[0] for r in db.execute("SELECT id FROM er_probe.ack ORDER BY id")]
        return verify_markers(pairs, expected)

    def write(self, port, operation, *, replay=False, sync=False):
        for service in MARKER_DATABASES:
            with self.session(port, service) as db:
                if sync:
                    db.execute("SET synchronous_commit='remote_apply'")
                    require(db.execute("SHOW synchronous_standby_names").fetchone()[0] == "er_standby",
                            "synchronous standby missing")
                count = db.execute("INSERT INTO er_probe.ack VALUES(%s) ON CONFLICT(id) DO NOTHING",
                                   (operation,)).rowcount
                require(count == (0 if replay else 1), "unexpected probe replay result")

    def streaming(self, db, name, synchronous):
        state = "sync" if synchronous else "async"
        self.wait(lambda: db.execute("""SELECT count(*)=1 FROM pg_stat_replication
                        WHERE application_name=%s AND state='streaming' AND sync_state=%s
                        AND replay_lsn IS NOT NULL""", ("er_" + name, state)).fetchone()[0],
                  "standby WAL stream " + name)

    def replicate(self):
        import psycopg
        with self.session(PRIMARY) as primary:
            require(not primary.execute("SELECT pg_is_in_recovery()").fetchone()[0], "primary not writable")
            require(primary.execute("SHOW archive_mode").fetchone()[0] == "on", "WAL archive disabled")
            for service in MARKER_DATABASES:
                with self.session(PRIMARY, service) as db:
                    db.execute("CREATE SCHEMA er_probe")
                    db.execute("CREATE TABLE er_probe.ack (id integer PRIMARY KEY)")
            # This backup ends before either pair of markers. The restore must use the archive.
            self.backup("primary", "restore")
            self.command("cp", "-a", ROOT + "/restore", ROOT + "/standby")
            self.start("standby")
            self.streaming(primary, "standby", False)
            with self.session(STANDBY, "wallet") as db:
                require(db.execute("SELECT pg_is_in_recovery()").fetchone()[0], "expected read-only standby")
                try:
                    db.execute("INSERT INTO er_probe.ack VALUES(0)")
                except psycopg.errors.ReadOnlySqlTransaction:
                    self.result["standbyWriteRefused"] = True
                else:
                    raise RuntimeError("Standby accepted a write")
            primary.execute("ALTER SYSTEM SET synchronous_standby_names='er_standby'")
            primary.execute("SELECT pg_reload_conf()")
            self.streaming(primary, "standby", True)
            self.write(PRIMARY, 1, sync=True)
            self.read(STANDBY, [1])
            restore_lsn = primary.execute("SELECT pg_create_restore_point('er_before_second_pair')::text").fetchone()[0]
            self.write(PRIMARY, 2, sync=True)
            count = self.read(STANDBY, [1, 2])
            flush, segment = primary.execute("""SELECT pg_current_wal_flush_lsn()::text,
                    pg_walfile_name(pg_current_wal_flush_lsn())""").fetchone()
            primary.execute("SELECT pg_switch_wal()")
            self.wait(lambda: primary.execute("""SELECT last_archived_wal >= %s AND failed_count=0
                AND (pg_stat_file(%s,true)).size=pg_size_bytes(current_setting('wal_segment_size'))
                FROM pg_stat_archiver""", (segment, ROOT + "/archive/" + segment)).fetchone()[0],
                      "completed WAL archive")
            self.result.update(synchronousCommit="remote_apply", acknowledgedMarkers=count, archiveVerified=True,
                               restorePointLsn=restore_lsn, lastAcknowledgedLsn=flush, archiveSegment=segment)
            print("Recovery primary, verified backups, synchronous standby and archived WAL ready", flush=True)

    def takeover(self):
        started = time.monotonic()
        self.stop("primary")
        # No promotion until the old postmaster has stopped and the acknowledged commit is visible.
        with self.session(STANDBY) as db:
            require(db.execute("""SELECT pg_is_in_recovery() AND pg_last_wal_replay_lsn() >= %s::pg_lsn""",
                               (self.result["lastAcknowledgedLsn"],)).fetchone()[0], "standby behind confirmed WAL")
            require(db.execute("SELECT pg_promote(true,30)").fetchone()[0], "promotion failed")
            require(not db.execute("SELECT pg_is_in_recovery()").fetchone()[0], "standby not promoted")
        applied = self.read(STANDBY, [1, 2])
        self.write(STANDBY, 2, replay=True)
        self.write(STANDBY, 3)
        self.read(STANDBY, [1, 2, 3])
        self.result.update(oldPrimaryStopped=True, lostAcknowledged=self.result["acknowledgedMarkers"] - applied,
                           duplicateMarkers=0, failoverAndWriteSeconds=elapsed(started))
        self.result["promoted"] = self.snapshot(STANDBY)
        print("Promotion, replay and eight-domain snapshot checks passed" if "agent" in self.services
              else "Promotion and replay checks passed", flush=True)

    def recover(self):
        started = time.monotonic()
        self.command("pg_verifybackup", "--quiet", ROOT + "/restore")
        self.start("restore")
        with self.session(PRIMARY) as db:
            self.wait(lambda: db.execute("""SELECT pg_is_in_recovery() AND
                       pg_get_wal_replay_pause_state()='paused' AND pg_last_wal_replay_lsn() >= %s::pg_lsn""",
                       (self.result["restorePointLsn"],)).fetchone()[0], "paused at the named restore point", 35)
            require(db.execute("SHOW transaction_read_only").fetchone()[0] == "on", "restore is writable")
        first_pair = self.read(PRIMARY, [1])
        self.result.update(pausedReadOnly=True, recoveredMarkers=first_pair,
                           excludedMarkers=self.result["acknowledgedMarkers"] - first_pair,
                           recoveryAndReadSeconds=elapsed(started))
        self.result["restored"] = self.snapshot(PRIMARY)
        self.stop("restore")
        # The live primary must still contain both pairs plus the post-failover write.
        self.read(STANDBY, [1, 2, 3])
        print("WAL target paused read-only, later operations excluded, promoted node unchanged", flush=True)

    def rejoin(self):
        # Reuse only the old port. A fresh base backup is required, never restart the diverged data directory.
        started = time.monotonic()
        self.backup("standby", "reseed")
        self.start("reseed")
        with self.session(STANDBY) as db:
            self.streaming(db, "reseed", False)
        self.write(STANDBY, 4)
        with self.session(PRIMARY, "trade") as db:
            self.wait(lambda: db.execute("SELECT pg_is_in_recovery() AND count(*)=4 FROM er_probe.ack")
                      .fetchone()[0], "rebuilt replica to receive writes")
        self.read(PRIMARY, [1, 2, 3, 4])
        self.result["reseedAndReadSeconds"] = elapsed(started)
        self.result["rebuiltStandby"] = self.snapshot(PRIMARY)
        self.stop("reseed")
        self.stop("standby")
        require(not self.running, "unexpected recovery process remains")
        self.result["sourceAfterDrill"] = self.snapshot()
        print("Freshly seeded replica and original exercise snapshots verified", flush=True)

    def run(self):
        start = time.monotonic()
        # All extra files live in the disposable container's private /tmp. Reserve space before copying.
        free_kib = int(self.command("df", "-Pk", "/tmp").splitlines()[-1].split()[3])
        source_kib = int(self.command("sh", "-ec", 'du -sk "$PGDATA"').split()[0])
        require(free_kib >= max(2 * 1024**2, source_kib * 6), "not enough space for physical copies")
        self.command("mkdir", "-m", "700", ROOT, ROOT + "/archive")
        self.result["source"] = self.snapshot()
        self.backup("source", "primary")
        self.start("primary")
        self.replicate()
        self.takeover()
        self.recover()
        self.rejoin()
        self.result["elapsedSeconds"] = elapsed(start)
        return self.result
