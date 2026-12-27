"""Verify deployment grants and manage isolated six-process Redis Sentinel tests."""
import argparse
from functools import lru_cache
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import tempfile
import time

NAME = "enjoy-cache"
DOCKER = ("docker", "--context", "desktop-linux")
PROJECT = "er-ms-261218" if os.getenv("ER_MS_SIMULATION") == "1" else "enjoy-rent-dev"
target = "127.0.0.1"
credential = None
RUN_KEY = "enjoy-rent:sentinel-simulation:run"


def read_resp(stream):
    line = stream.readline()
    if not line.endswith(b"\r\n"):
        raise ConnectionError("incomplete Redis response")
    tag, value = line[:1], line[1:-2]
    if tag == b"-":
        raise RuntimeError(value.decode())
    if tag == b"*":
        return [read_resp(stream) for _ in range(int(value))]
    if tag == b"$":
        length = int(value)
        if length < 0:
            return None
        data = stream.read(length)
        if stream.read(2) != b"\r\n":
            raise ConnectionError("incomplete Redis bulk response")
        return data.decode()
    return value.decode()


def commands(port, *requests, host="127.0.0.1", password=None, timeout=1.5):
    with socket.create_connection((host, port), timeout) as sock, sock.makefile("rb") as stream:
        results = []
        if password:
            requests = (("AUTH", password), *requests)
        for words in requests:
            parts = [str(w).encode() for w in words]
            sock.sendall(b"*%d\r\n" % len(parts) + b"".join(b"$%d\r\n" % len(p) + p + b"\r\n" for p in parts))
            results.append(read_resp(stream))
        return results


def command(port, *words):
    return commands(port, words, host=target, password=credential)[-1]


def details(port):
    values = command(port, "SENTINEL", "master", NAME)
    return dict(zip(values[::2], values[1::2]))


def runid(port):
    return re.search(r"^run_id:([a-f0-9]{40})", command(port, "INFO", "server"), re.M)[1]


def wait_for(probe, timeout=45):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            result = probe()
            if result:
                return result
        except (ConnectionError, OSError, RuntimeError):
            pass
        time.sleep(.15)
    raise TimeoutError("ensemble did not reach the required state")


@lru_cache(maxsize=1)
def local_engine():
    """Verify the named context once per short-lived simulation command, before creating resources."""
    try:
        info = subprocess.run(["docker", "context", "inspect", "desktop-linux",
                               "--format", "{{.Endpoints.docker.Host}}"], capture_output=True, timeout=15)
    except (OSError, subprocess.TimeoutExpired):
        raise SystemExit("Cannot verify the Windows Docker Desktop Linux engine pipe.") from None
    if info.returncode or info.stdout.strip() != b"npipe:////./pipe/dockerDesktopLinuxEngine":
        raise SystemExit("Expected the Windows Docker Desktop Linux engine pipe.")


def docker(*args):
    local_engine()
    result = subprocess.run([*DOCKER, *map(str, args)], check=True, stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, universal_newlines=True)
    return result.stdout.strip()


def start_container(image, root, ports):
    group = root.name
    label = "enjoyrent.sentinel.run=" + group
    publish = [value for p in ports for value in ("-p", f"127.0.0.1:{p}:{p}")]
    # Keep this disposable container out of Compose, but identify both its project and its individual run.
    ident = docker("run", "--pull=never", "-d", "--name", group, "--label", label,
                   "--label", "enjoyrent.sentinel.project=" + PROJECT, *publish, "--tmpfs", "/data",
                   "--user", "redis", "--tmpfs", "/simulation:mode=1777",
                   "--entrypoint", "sleep", image, "infinity")
    return {"id": ident, "label": group}


def verify_container(managed, root):
    if not re.fullmatch(r"[a-f0-9]{64}", managed["id"]) or managed["label"] != root.name:
        raise ValueError("invalid simulation container inventory")
    labels = docker("inspect", "--format",
                    '{{index .Config.Labels "enjoyrent.sentinel.project"}}|{{index .Config.Labels "enjoyrent.sentinel.run"}}',
                    managed["id"])
    if labels != PROJECT + "|" + root.name:
        raise ValueError("refusing an unrelated Docker container")


def start(executable, root, port, args, container=None):
    work = root / str(port)
    work.mkdir()
    conf = work / "redis.conf"
    listen = "0.0.0.0" if container else target
    binding = f"bind {listen}\nprotected-mode yes\n"
    if credential:
        binding += f"requirepass {credential}\n"
        if "sentinel monitor" in args:
            args += f"sentinel auth-pass {NAME} {credential}\n"
        else:
            binding += f"masterauth {credential}\n"
    content = (binding + "port %s\n" % port + args).encode("ascii")
    if container:
        folder = "/simulation/" + str(port)
        ident = container["id"]
        docker("exec", ident, "mkdir", folder)
        # The redis user owns this path so Sentinel can atomically rewrite the config after an election.
        subprocess.run([*DOCKER, "exec", "-i", "-w", folder, ident, "sh", "-c", "umask 077; cat > redis.conf"],
                       input=content, check=True)
        mode = ["--sentinel"] if "sentinel monitor" in args else []
        docker("exec", "-d", "-w", folder, ident, "redis-server", "redis.conf", *mode)
        wait_for(lambda: command(port, "PING") == "PONG")
        return runid(port)
    conf.write_bytes(content)
    cmd = [str(executable), str(conf)] + (["--sentinel"] if "sentinel monitor" in args else [])
    with (work / "output.log").open("wb") as log:
        proc = subprocess.Popen(cmd, cwd=work, stdin=subprocess.DEVNULL, stdout=log, stderr=log,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    def ready():
        if proc.poll() is not None:
            raise SystemExit((work / "output.log").read_text(errors="replace")[-1000:])
        return command(port, "PING") == "PONG"
    wait_for(ready)
    return runid(port)


def stable_observer(report):
    """A suspended or unidentifiable Sentinel must not authorize a recovery."""
    return [line for line in report.splitlines() if line.startswith("sentinel_tilt:")] == ["sentinel_tilt:0"]


def write_grant(peers, destination, master_name=NAME, password=None, sentinel_password=None):
    def call(host, port, *words):
        auth = sentinel_password if sentinel_password is not None and (host, port) in peers else password
        return commands(port, words, host=host, password=auth)[-1]

    def agreed():
        votes = {}
        for host, port in peers:
            try:
                raw = call(host, port, "SENTINEL", "master", master_name)
                master = dict(zip(raw[::2], raw[1::2]))
                if not stable_observer(call(host, port, "INFO", "sentinel")):
                    continue
                identity = re.search(r"^run_id:([a-f0-9]{40})", call(host, port, "INFO", "server"), re.M)
                if (identity and master["flags"] == "master" and master.get("role-reported") == "master"
                        and master["quorum"] == "2"):
                    key = (master["ip"], int(master["port"]), master["runid"], master["config-epoch"])
                    votes.setdefault(key, set()).add(identity[1])
            except (ConnectionError, OSError):
                continue
        majorities = [key for key, peers_seen in votes.items() if len(peers_seen) >= 2]
        if len(majorities) != 1:
            return None
        host, port, run_id, epoch = majorities[0]
        if (host not in {peer for peer, _ in peers}
                or not re.fullmatch("[0-9a-f]{40}", run_id) or not epoch.isdecimal()
                or not re.search(r"^run_id:" + run_id + r"\r?$", call(host, port, "INFO", "server"), re.M)
                or not re.search(r"^role:master\r?$", call(host, port, "INFO", "replication"), re.M)):
            return None
        return dict(runId=run_id, configEpoch=epoch, recoveryId=secrets.token_hex(12))
    data = wait_for(agreed)
    with tempfile.NamedTemporaryFile(mode="w", dir=destination.parent, delete=False, encoding="ascii") as temp:
        for key, value in data.items():
            temp.write(f"{key}={value}\n")
    Path(temp.name).replace(destination)
    return data


def write_manifest(root, state):
    return write_grant([(target, port) for port in state["sentinels"]], root / "permit.properties", password=credential)


def restore_after_restart(peers, destination, master_name, password, sentinel_password=None):
    """Only replace an existing operator grant when the verified primary identity changed."""
    original = destination.read_bytes()
    old = dict(line.split("=", 1) for line in original.decode("ascii").splitlines() if "=" in line)
    if (not re.fullmatch(r"[a-f0-9]{40}", old.get("runId", ""))
            or not old.get("configEpoch", "").isdecimal()
            or not re.fullmatch(r"[A-Za-z0-9_-]{1,80}", old.get("recoveryId", ""))):
        raise ValueError("Invalid existing grant; no change made")
    with tempfile.TemporaryDirectory(dir=destination.parent) as tmp:
        candidate = Path(tmp) / "verified.properties"
        grant = write_grant(peers, candidate, master_name, password, sentinel_password)
        if destination.read_bytes() != original:
            raise RuntimeError("Grant changed during verification; no replacement made")
        if (old["runId"], old["configEpoch"]) == (grant["runId"], grant["configEpoch"]):
            return False
        candidate.replace(destination)
        return True


def grant_peers(endpoints):
    peers = [(host, int(port)) for host, port in (s.strip().rsplit(":", 1) for s in endpoints.split(","))]
    if len(peers) != 3 or len(set(peers)) != 3:
        raise ValueError("Specify exactly three distinct Sentinel endpoints")
    return peers


def local_permit(action, renew):
    """Check both the announced primary and the real Windows loopback connections."""
    from dotenv import dotenv_values
    root = Path(__file__).resolve().parents[2]
    cfg = dotenv_values(root / ".env", encoding="utf-8-sig", interpolate=False)
    password = cfg.get("REDIS_PASSWORD")
    peers = grant_peers(cfg.get("REDIS_SENTINEL_NODES", ""))
    master_name = cfg.get("REDIS_SENTINEL_MASTER") or NAME
    destination = (root / cfg["CACHE_MASTER_PERMIT_FILE"]).resolve()
    if (not password or destination != (root / ".local/windows-dev/cache-primary.properties").resolve()
            or set(peers) != {("127.0.0.1", p) for p in (27379, 27380, 27381)}):
        raise ValueError("Invalid desktop topology or permit destination")
    stamp = destination.with_suffix(".initialized")
    destination.parent.mkdir(parents=True, exist_ok=True)
    def call(port, *words):
        return commands(port, words, password=password, timeout=3)[-1]

    def converged():
        primary = set()
        observers = set()
        for _, port in peers:
            reply = call(port, "SENTINEL", "master", master_name)
            info = dict(zip(reply[::2], reply[1::2]))
            if not stable_observer(call(port, "INFO", "sentinel")):
                return False
            if (info["flags"] != "master" or info["role-reported"] != "master" or info["quorum"] != "2"
                    or info["num-other-sentinels"] != "2" or info["num-slaves"] != "2"
                    or info["ip"] != "127.0.0.1" or not call(port, "SENTINEL", "ckquorum", master_name).startswith("OK")):
                return False
            primary.add((int(info["port"]), info["runid"], info["config-epoch"]))
            observers.add(re.search(r"^run_id:([a-f0-9]{40})", call(port, "INFO", "server"), re.M)[1])
        if len(primary) != 1 or len(observers) != 3:
            return False
        active, identity, epoch = primary.pop()
        if active not in (17379, 17380, 17381):
            raise ValueError("Unexpected primary port")
        for node in (17379, 17380, 17381):
            role = call(node, "INFO", "replication")
            if node == active:
                if ("role:master" not in role or "connected_slaves:2" not in role
                        or f"run_id:{identity}" not in call(node, "INFO", "server")):
                    return False
            elif ("role:slave" not in role or "master_link_status:up" not in role
                  or f"master_port:{active}" not in role or "master_host:127.0.0.1" not in role):
                return False
            if (call(node, "CONFIG", "GET", "appendonly")[-1] != "yes"
                    or int(call(node, "CONFIG", "GET", "maxmemory")[-1]) <= 0
                    or call(node, "CONFIG", "GET", "maxmemory-policy")[-1] != "noeviction"):
                raise ValueError("Unexpected Redis persistence or eviction policy")
        return active, identity, epoch

    active, identity, epoch = wait_for(converged, 90)
    barrier = "enjoy-rent:health:" + secrets.token_hex(16)
    replies = commands(active, ("SET", barrier, "ok", "EX", 15), ("WAIT", 2, 4000), password=password, timeout=6)
    if replies[-2:] != ["OK", "2"] or not all(call(p, "GET", barrier) == "ok" for p in (17379, 17380, 17381)):
        raise RuntimeError("Replication barrier did not reach both replicas")
    if action == "deploy-local" and (renew or (not destination.exists() and not stamp.exists())):
        write_grant(peers, destination, master_name, password)
        print("Issued fresh local master permit.")
    elif action in ("deploy-local", "restore-dev-permit"):
        if not destination.is_file():
            raise ValueError("Withdrawn permit. Inspect the topology before explicitly using -RenewPermit.")
        changed = restore_after_restart(peers, destination, master_name, password)
        print("Verified changed primary; renewed permit." if changed else "Verified existing permit, sessions retained.")
    grant = dict(line.split("=", 1) for line in destination.read_text(encoding="ascii").splitlines() if "=" in line)
    if ((grant.get("runId"), grant.get("configEpoch")) != (identity, epoch)
            or not re.fullmatch("[A-Za-z0-9_-]{1,80}", grant.get("recoveryId", ""))):
        raise ValueError("Local permit does not match the elected primary")
    if action == "deploy-local" and not stamp.exists():
        stamp.touch(exist_ok=False)
    print(f"redis master=127.0.0.1:{active} observers=3 replicas=2 epoch={epoch} permit=valid aof=yes tilt=0")


def set_target(host, use_container=False):
    global target, credential
    if host != "127.0.0.1":
        raise ValueError("isolated tests must run on loopback")
    target = host
    credential = os.getenv("REDIS_SIM_PASSWORD")
    if (use_container or credential) and not re.fullmatch(r"[A-Za-z0-9_-]{24,128}", credential or ""):
        raise ValueError("Set an isolated REDIS_SIM_PASSWORD for this disposable test.")


def verify_inventory(state):
    ports = state["data"] + state["sentinels"]
    if len(set(ports)) != 6 or any(not 30000 <= p <= 65535 for p in ports) or not re.fullmatch("[a-f0-9]{32}", state["run"]):
        raise ValueError("invalid simulation inventory")
    for port in state["sentinels"]:
        if runid(port) != state["nodes"].get(str(port)):
            raise ValueError("unrecognized Sentinel identity")
    master = details(state["sentinels"][0])
    port = int(master["port"])
    if (master["ip"] != target or port not in state["data"] or runid(port) != state["nodes"].get(str(port))
            or command(port, "GET", RUN_KEY) != state["run"]):
        raise ValueError("master is not owned by this isolated run")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["start", "status", "failover", "crash", "rejoin", "authorize", "replicated", "stop",
                                          "grant-deployment", "restore-dev-permit", "deploy-local", "check-local"])
    parser.add_argument("--renew", action="store_true")
    parser.add_argument("--server", type=Path)
    parser.add_argument("--docker-image", help="use the installed Docker Desktop Redis image")
    parser.add_argument("--host", choices=["127.0.0.1"], default="127.0.0.1")
    parser.add_argument("--ports", help="six distinct local ports from 30000 to 65535; defaults to ephemeral ports")
    parser.add_argument("--state", type=Path, help="new state file, subsequently reused for this ensemble")
    parser.add_argument("--endpoints", help="three comma-separated Sentinel host:port addresses")
    parser.add_argument("--manifest", type=Path, help="operator-owned recovery grant destination")
    parser.add_argument("--master", default=os.getenv("REDIS_SENTINEL_MASTER", NAME))
    args = parser.parse_args()
    if args.action in ("restore-dev-permit", "deploy-local", "check-local"):
        try:
            local_permit(args.action, args.renew)
        except (OSError, ValueError, RuntimeError) as error:
            raise SystemExit(f"Dev permit recovery stopped: {error}") from None
        return
    if args.action == "grant-deployment":
        if not args.endpoints or not args.manifest:
            parser.error("grant-deployment requires --endpoints and --manifest")
        try:
            peers = grant_peers(args.endpoints)
        except ValueError as error:
            parser.error(str(error))
        write_grant(peers, args.manifest, args.master,
                            os.getenv("REDIS_PASSWORD") or os.getenv("REDIS_SIM_PASSWORD"),
                            os.getenv("REDIS_SENTINEL_PASSWORD"))
        print("Deployment primary verified.")
        return
    if not args.state:
        parser.error("ensemble actions require --state")
    if args.action == "start":
        if args.state.exists() or bool(args.server) == bool(args.docker_image) or (args.server and not args.server.is_file()):
            parser.error("start requires either --server executable or --docker-image and a new --state file")
        set_target(args.host, bool(args.docker_image))
        if args.docker_image and args.docker_image != "redis:7.4":
            parser.error("The local Docker test uses redis:7.4")
        if args.docker_image:
            local_engine()
        requested = list(map(int,args.ports.split(","))) if args.ports else [0] * 6
        if args.ports and (len(set(requested)) != 6 or len(requested) != 6 or any(not 30000 <= p <= 65535 for p in requested)):
            parser.error("specify six different high-numbered ports")
        root = Path(tempfile.mkdtemp(prefix="enjoy-sentinel-")).resolve()
        sockets = [socket.socket() for _ in range(6)]
        try:
            for sock, port in zip(sockets, requested):
                sock.bind((target, port))
            ports = [s.getsockname()[1] for s in sockets]
        finally:
            for sock in sockets:
                sock.close()
        state = {"root":str(root), "host":target, "run":secrets.token_hex(16),
                 "data":ports[:3], "sentinels":ports[3:], "nodes":{}}
        if args.docker_image:
            state["docker"] = start_container(args.docker_image, root, ports)
            args.state.write_text(json.dumps(state), encoding="ascii")
        for i, port in enumerate(ports):
            opts = "appendonly no\nsave \"\"\nmaxmemory 64mb\n" if i < 3 else ""
            if 0 < i < 3:
                opts += f"replicaof {target} {ports[0]}\n"
            if i >= 3:
                opts += (f"sentinel monitor {NAME} {target} {ports[0]} 2\nsentinel down-after-milliseconds {NAME} 3000\n"
                         f"sentinel failover-timeout {NAME} 12000\nsentinel announce-ip {target}\nsentinel announce-port {port}\n")
            # Native loopback nodes already announce the correct address and port.
            elif args.docker_image:
                opts += f"replica-announce-ip {target}\nreplica-announce-port {port}\n"
            state["nodes"][port] = start(args.server.resolve() if args.server else None, root, port, opts, state.get("docker"))
            args.state.write_text(json.dumps(state), encoding="ascii")
        wait_for(lambda: all(details(p)["num-other-sentinels"] == "2" and details(p)["num-slaves"] == "2" for p in ports[3:]))
        command(ports[0], "SET", RUN_KEY, state["run"])
        write_manifest(root, state)
        print("Disposable Sentinel group ready. Inventory saved.")
        return
    state = json.loads(args.state.read_text(encoding="ascii"))
    set_target(state.get("host", "127.0.0.1"), "docker" in state)
    root = Path(state["root"]).resolve()
    if root.parent != Path(tempfile.gettempdir()).resolve() or not root.name.startswith("enjoy-sentinel-"):
        raise ValueError("refusing a state outside the disposable ensemble directory")
    if "docker" in state:
        verify_container(state["docker"], root)
    if args.action != "stop":
        sentinel = state["sentinels"][0]
        verify_inventory(state)
    if args.action == "status":
        print(json.dumps([details(p) for p in state["sentinels"]]))
    elif args.action == "authorize":
        write_manifest(root, state)
        print("Verified new test permit.")
    elif args.action == "rejoin":
        if "docker" not in state:
            parser.error("rejoin requires the Docker Desktop simulation state")
        managed = state["docker"]
        primary_port = int(details(sentinel)["port"])
        for port in state["data"]:
            try:
                if runid(port) != state["nodes"][str(port)]:
                    raise ValueError("unexpected live Redis at inventory port")
            except (ConnectionError, TimeoutError):
                folder = "/simulation/" + str(port)
                docker("exec", "-d", "-w", folder, managed["id"], "redis-server", "redis.conf",
                       "--replicaof", target, primary_port)
                wait_for(lambda: "master_link_status:up" in command(port, "INFO", "replication"))
                state["nodes"][str(port)] = runid(port)
                args.state.write_text(json.dumps(state), encoding="ascii")
        wait_for(lambda: "connected_slaves:2" in command(primary_port, "INFO", "replication"))
        print("replicas=2")
    elif args.action == "replicated":
        primary = details(sentinel)
        port = int(primary["port"])
        if runid(port) != state["nodes"].get(str(port)):
            raise ValueError("refusing an unrecognized master")
        # A newly elected primary can accept writes before the other nodes finish PSYNC.
        replicas = [p for p in state["data"] if p != port]
        def online():
            if "connected_slaves:2" not in command(port, "INFO", "replication"):
                return False
            for peer in replicas:
                role = command(peer, "INFO", "replication")
                if (f"master_port:{port}" not in role or "master_link_status:up" not in role
                        or "master_sync_in_progress:0" not in role or runid(peer) != state["nodes"][str(peer)]):
                    return False
            return all(details(s)["runid"] == primary["runid"] for s in state["sentinels"])
        wait_for(online)
        key = "test:replica-barrier:" + secrets.token_hex(16)
        replies = commands(port, ("SET", key, "1", "EX", 15), ("WAIT", 2, 3000),
                           host=target, password=credential, timeout=5)
        if replies[-2:] != ["OK", "2"] or not all(command(p, "GET", key) == "1" for p in replicas):
            raise RuntimeError("two replicas have not acknowledged and read the barrier")
        print("replicas=2")
    elif args.action in ("failover", "crash"):
        old = details(sentinel)
        old_port = int(old["port"])
        expected = state["nodes"].get(str(old_port))
        if old_port not in state["data"] or not expected or old["runid"] != expected or runid(old_port) != expected:
            raise ValueError("refusing a failover outside this disposable ensemble")
        started = time.monotonic()
        if args.action == "failover":
            command(sentinel, "SENTINEL", "FAILOVER", NAME)
        else:
            try:
                command(old_port, "SHUTDOWN", "NOSAVE")
            except ConnectionError:
                pass
        def promoted():
            candidate = details(sentinel)
            port = int(candidate["port"])
            if (port in state["data"] and candidate["runid"] == state["nodes"].get(str(port))
                    and candidate["runid"] != old["runid"] and runid(port) == candidate["runid"]
                    and candidate["role-reported"] == "master" and candidate["flags"] == "master"):
                return candidate
            return None
        master = wait_for(promoted)
        print(json.dumps({"changed": True, "epoch":master["config-epoch"],
                          "observedMs":round((time.monotonic()-started)*1000)}))
    elif args.action == "stop":
        for port, identity in ({} if "docker" in state else state["nodes"]).items():
            try:
                if runid(int(port)) != identity:
                    raise ValueError("refusing to stop a process started by another run")
                command(int(port), "SHUTDOWN", "NOSAVE")
            except ConnectionError:
                pass
            except TimeoutError:
                # Some Windows sandbox sessions drop loopback SYNs after their processes exit.
                # Only continue if this host can acquire the exact port, proving there is no listener.
                with socket.socket() as free:
                    if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
                        free.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
                    free.bind((target, int(port)))
        if "docker" in state:
            managed = state["docker"]
            docker("rm", "-f", managed["id"])
        # Windows may still hold output.log briefly after SHUTDOWN has closed the socket.
        for attempt in range(20):
            try:
                shutil.rmtree(root)
                break
            except PermissionError as error:
                if getattr(error, "winerror", None) != 32 or attempt == 19:
                    raise
                time.sleep(.1)
        args.state.unlink()


if __name__ == "__main__":
    main()
