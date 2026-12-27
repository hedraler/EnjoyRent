"""Exercise the disposable gateway, Agent history, SSE, WebSocket and shared OpenAPI checks."""
from __future__ import annotations

import json
import re
import subprocess
import time
import uuid

from websockets.sync.client import connect

import lab
import runner
import verify_contract_http

GATEWAY = "http://127.0.0.1:24600"
ROLES = {"tenant": 104, "admin": 103, "owner": 101, "creator": 106}


def require(condition, what):
    if not condition:
        raise RuntimeError("Gateway pilot: " + what)


def start(pilot, stack, wait_for):
    home = pilot.root / "24608"
    home.mkdir()
    database = "ms_exercise_agent"
    dsn = f"postgresql://{database}:{pilot.secret('agent')}@127.0.0.1:25532/{database}?sslmode=disable"
    env = dict(runner.clean_env(), RENT_SOURCE="enjoyrent", ENJOY_RENT_URL=GATEWAY, RENT_ENV="exercise",
               MS_KEY_DIR=str(pilot.root / "keys/agent"), RENT_RUNTIME=str(home / "runtime"),
               RENT_PARSER="local", RENT_MILVUS="0", RENT_RERANK="0", RENT_PLATFORM_VECTORS="pgvector",
               RENT_VECTORS="offline", RENT_LANGFUSE="0", RENT_AMAP_ACTIVE="0", RENT_AGENT_POSTGRES_URL=dsn,
               PYTHON_DOTENV_DISABLED="1", PYTHONUTF8="1",
               OPENBLAS_NUM_THREADS="1", OMP_NUM_THREADS="1")
    with (home / "service.log").open("xb") as log:
        process = subprocess.Popen(
            [str(lab.AGENT / ".venv/Scripts/python.exe"), "-B", "-m", "uvicorn", "backend.app:app",
             "--host", "127.0.0.1", "--port", "24608", "--no-proxy-headers", "--no-access-log"],
            cwd=lab.AGENT, env=env, stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
            creationflags=subprocess.CREATE_NO_WINDOW)
    stack.callback(pilot.stop, process)

    def ready():
        require(process.poll() is None, "Agent stopped. Inspect private 24608/service.log")
        response = pilot.http.get("http://127.0.0.1:24608/api/agent/v1/health", timeout=4)
        if response.status_code != 200:
            return False
        data = response.json()
        return (data["mode"] == "enjoyrent" and data["storage"] == "postgresql"
                and data["vectors"] == "offline" and data["index"]["engine"] == "pgvector")

    wait_for(ready, "Agent with isolated PostgreSQL history", timeout=80)
    print("UP 24608 (offline PostgreSQL Agent)", flush=True)


class PilotClient:
    env = "exercise"

    def __init__(self, pilot):
        self.pilot = pilot
        self.next_call = {}

    def credentials(self, role):
        uid = ROLES[role]
        return {"username": "PilotUser" + str(uid), "password": self.pilot.secret("login-" + str(uid))}

    def request(self, label, route, status=200, token=None, body=None, method=None, params=None):
        runner.check()
        verb = method or ("POST" if body is not None else "GET")
        # The exercise config sets 1 request/s on each Agent route. Space duplicates
        # deliberately. Never hide a 429 or replay a write after an unknown response.
        if route.startswith("/api/agent/"):
            key = (verb, re.sub(r"/sessions/[^/]+", "/sessions/{sid}", route))
            time.sleep(max(0, self.next_call.get(key, 0) - time.monotonic()))
            self.next_call[key] = time.monotonic() + 1.2
        headers = {"Authorization": "Bearer " + token} if token else {}
        result = self.pilot.http.request(verb, GATEWAY + route, headers=headers, json=body, params=params,
                                         timeout=30, allow_redirects=False)
        if status is not None:
            require(result.status_code == status, label + " HTTP " + str(result.status_code))
        return result


def exercise(pilot):
    client = PilotClient(pilot)
    api = client.request
    tenant = api("login", "/api/auth/login", body=client.credentials("tenant")).json()["data"]
    other = api("login", "/api/auth/login", body=client.credentials("admin")).json()["data"]
    token = tenant["accessToken"]
    callback_status = {}
    for path, body in (("candidates", {}), ("vector-candidates", {}), ("vector-context", None)):
        response = api("callback isolation", "/api/rent-assistant/" + path, status=401, token=token, body=body)
        callback_status[path] = response.status_code
    with connect("ws://127.0.0.1:24600/ws/conversations", origin=GATEWAY,
                 proxy=None, open_timeout=12, close_timeout=3) as socket:
        require(socket.response.status_code == 101, "WebSocket handshake")
        socket.send(json.dumps(dict(type="AUTH", accessToken=token, workspace="PERSONAL")))
        require(json.loads(socket.recv(timeout=7))["data"]["type"] == "AUTHENTICATED", "WebSocket identity")
        socket.send(json.dumps(dict(type="PING")))
        require(json.loads(socket.recv(timeout=7))["data"]["type"] == "PONG", "WebSocket ping")
    session = api("new session", "/api/agent/v1/sessions", token=token, body={}).json()
    path = "/api/agent/v1/sessions/" + session["sessionId"]
    api("session isolation", path, status=404, token=other["accessToken"])
    message = dict(text="上海浦东新区，月租三千元以内的整租房源", clientMessageId=str(uuid.uuid4()))
    for replay in (False, True):
        reply = api("SSE replay" if replay else "SSE", path + "/runs", token=token, body=message)
        require(reply.headers["Content-Type"].startswith("text/event-stream"), "SSE media")
        events = re.findall(r"(?m)^event: *([a-z_-]+)", reply.content.decode("utf8"))
        require(events and events[-1] == "completed" and "error" not in events, "SSE completion")
        require(events == ["completed"] if replay else "candidates" in events, "SSE event sequence")
    state = api("read session", path, token=token).json()
    require(len(state["messages"]) == 2 and state["version"] == 1, "Duplicate Agent turn")
    for login in (tenant, other):
        api("logout", "/api/auth/logout", body={"refreshToken": login["refreshToken"]})
    api("revoked session", "/api/me", status=401, token=token)
    print("Authenticated WebSocket, Agent SSE replay and isolation verified", flush=True)
    report = verify_contract_http.check_gateway(client, client.credentials, pilot.root / "contracts")
    return {"contract": {key: report[key] for key in ("schemaSha256", "uniqueOperations", "requests",
                                                       "collectionGets", "failed", "missing", "passed")},
            "directCallbacks": callback_status,
            "websocket": [101, "AUTHENTICATED", "PONG"], "agent": {"history": "postgresql",
            "duplicateSseTurns": 0, "sessionVersion": state["version"], "otherAccount": 404, "revoked": 401}}
