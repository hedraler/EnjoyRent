"""Start the optional local Kibana without recreating or reconfiguring Elasticsearch."""
import base64
import http.client
import json
import os
import secrets
import subprocess
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
LOCAL = HERE.parents[1] / ".local/ms-261218"
PROJECT = "er-ms-261218-kibana"
ES, KB = 29200, 5601
SPACE = "enjoyrent-dev"
PREFIX = "/s/" + SPACE
LOGIN = "erms_kibana_dev"
PASSWORD = LOCAL / "dev/keys/kibana.key"
ALIASES = ["erms-dev-posts", "erms-dev-units"]
DASHBOARD = "enjoyrent-dev-search"


def request(port, path, method="GET", data=None, *, viewer=False, missing=False):
    """Local connections only. No proxy, redirect handling, or credential logging."""
    if viewer:
        auth = LOGIN + ":" + PASSWORD.read_text("ascii").strip()
    else:
        auth = "elastic:" + json.loads((LOCAL / "lab.json").read_text("utf8"))["ES_PASSWORD"]
    headers = {"Authorization": "Basic " + base64.b64encode(auth.encode()).decode(),
               "Content-Type": "application/json", "kbn-xsrf": "enjoyrent"}
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
    try:
        conn.request(method, path, body=json.dumps(data) if data is not None else None, headers=headers)
        response = conn.getresponse()
        body = response.read()
        if missing and response.status == 404:
            return None
        if not 200 <= response.status < 300:
            message = ""
            if port == KB and "security" not in path and body.startswith(b"{"):
                message = str(json.loads(body).get("message", ""))[:500]
            raise RuntimeError(f"{method} {path} returned HTTP {response.status} {message}")
        return json.loads(body) if body else {}
    finally:
        conn.close()


def docker(*args, value=None):
    env = {k: v for k, v in os.environ.items() if not k.startswith(("COMPOSE_", "DOCKER_"))}
    env["COMPOSE_DISABLE_ENV_FILE"] = "1"
    proc = subprocess.run(["docker", "--context", "desktop-linux", *args], cwd=HERE, env=env,
                          input=value.encode() if value is not None else None, capture_output=True,
                          timeout=120)
    if proc.returncode:
        detail = proc.stderr.decode("utf8", errors="replace")[-700:] if value is None else "keystore write failed"
        raise RuntimeError(detail)
    return proc.stdout.decode("utf8").strip()


def compose(*args, **kwargs):
    return docker("compose", "-p", PROJECT, "-f", "compose.kibana.yaml", *args, **kwargs)


def check_es():
    endpoint = docker("context", "inspect", "desktop-linux", "--format", "{{.Endpoints.docker.Host}}")
    if endpoint != "npipe:////./pipe/dockerDesktopLinuxEngine":
        raise RuntimeError("Expected local Docker Desktop.")
    if docker("port", "er-ms-261218-elastic-1", "9200/tcp") != "127.0.0.1:29200":
        raise RuntimeError("Unexpected Elasticsearch port mapping.")
    info = request(ES, "/")
    if info["cluster_name"] != "er-ms-261218" or info["version"]["number"] != "9.6.0":
        raise RuntimeError("Expected the EnjoyRent Elasticsearch 9.6.0 node.")
    for alias in ALIASES:
        request(ES, f"/_alias/{alias}")


def start():
    check_es()
    # Run the CLI in the same config volume. Pass secrets through stdin only.
    def keystore(*args, value=None):
        return compose("run", "--rm", "--no-deps", "-T", "--pull", "never",
                       "--entrypoint", "/usr/share/kibana/bin/kibana-keystore",
                       "kibana", *args, value=value)

    if not compose("ps", "--all", "-q", "kibana"):
        exists = compose("run", "--rm", "--no-deps", "-T", "--pull", "never",
                         "--entrypoint", "/bin/sh", "kibana", "-c",
                         "if test -f config/kibana.keystore; then echo exists; fi")
        if exists != "exists":
            keystore("create")
        keys = keystore("list").splitlines()
        for name in ("xpack.security.encryptionKey", "xpack.encryptedSavedObjects.encryptionKey",
                     "xpack.reporting.encryptionKey"):
            if name not in keys:
                keystore("add", name, "--stdin", value=secrets.token_hex(32))
        if "elasticsearch.serviceAccountToken" not in keys:
            path = "/_security/service/elastic/kibana/credential/token/" + PROJECT + "-" + secrets.token_hex(4)
            token = request(ES, path, "POST")["token"]["value"]
            try:
                keystore("add", "elasticsearch.serviceAccountToken", "--stdin", value=token)
            except Exception:
                request(ES, path, "DELETE")
                raise
    compose("up", "-d", "--no-recreate", "--pull", "never", "kibana")
    if compose("port", "kibana", "5601") != "127.0.0.1:5601":
        raise RuntimeError("Unexpected Kibana port mapping.")
    print("Waiting for Kibana on 127.0.0.1:5601", flush=True)
    for _ in range(80):
        try:
            status = request(KB, "/api/status")
            if status["version"]["number"] == "9.6.0" and status["status"]["overall"]["level"] == "available":
                print("Kibana 9.6.0 available")
                return
        except (OSError, http.client.HTTPException, RuntimeError, KeyError):
            pass
        if not compose("ps", "--status", "running", "-q", "kibana"):
            break
        time.sleep(4)
    raise RuntimeError("Kibana is not ready. Inspect docker logs enjoyrent-kibana.")


def setup_access():
    """Leave existing users and passwords alone. Limit reads to the two current aliases."""
    space_path = "/api/spaces/space"
    if request(KB, f"{space_path}/{SPACE}", missing=True) is None:
        request(KB, space_path, "POST", {"id": SPACE, "name": "享租客 · 开发环境",
                                       "initials": "ER", "color": "#007D73", "solution": "classic"})
    role_path = "/api/security/role/" + LOGIN
    if request(KB, role_path, missing=True) is None:
        features = {item["id"] for item in request(KB, "/api/features") if not item.get("deprecated")}
        allowed = {}
        for base in ("discover", "dashboard", "visualize"):
            key = next(k for k in (base + "_v3", base + "_v2", base) if k in features)
            allowed[key] = ["all"]
        request(KB, role_path, "PUT", {
            "elasticsearch": {"indices": [{"names": ALIASES, "privileges": ["read", "view_index_metadata"]}]},
            "kibana": [{"spaces": [SPACE], "base": [], "feature": allowed}],
        })
    user_path = "/_security/user/" + LOGIN
    existing = request(ES, user_path, missing=True)
    if not existing:
        if not PASSWORD.exists():
            sid = subprocess.check_output(["whoami.exe", "/user", "/fo", "csv", "/nh"]).split(b",")[-1]
            trustee = "*" + sid.strip().strip(b'"').decode("ascii") + ":(F)"
            with PASSWORD.open("x", encoding="ascii") as dest:
                subprocess.run(["icacls.exe", str(PASSWORD), "/inheritance:r", "/grant:r", trustee],
                               check=True, stdout=subprocess.DEVNULL)
                dest.write(secrets.token_urlsafe(24))
        request(ES, user_path, "PUT", {"password": PASSWORD.read_text("ascii").strip(),
                                      "roles": [LOGIN], "full_name": "EnjoyRent Dev"})
    elif existing[LOGIN]["roles"] != [LOGIN]:
        raise RuntimeError("Login already in use by another role.")
    request(ES, "/_security/_authenticate", viewer=True)
    print("Kibana login verified:", LOGIN)


def setup_views():
    root = PREFIX + "/api/data_views"
    views = {v["title"]: v["id"] for v in request(KB, root)["data_view"]}
    for alias, label in zip(ALIASES, ("社区与推广帖子", "出租单元")):
        if alias not in views:
            # Omit the time filter so that older records and tombstones are visible.
            view = {"title": alias, "name": f"{label} · {alias}"}
            created = request(KB, root + "/data_view", "POST", {"data_view": view})
            views[alias] = created["data_view"]["id"]
    if not request(KB, root + "/default").get("data_view_id"):
        request(KB, root + "/default", "POST", {"data_view_id": views[ALIASES[0]]})
    visible = request(KB, root, viewer=True)["data_view"]
    print("Data views:", [item["title"] for item in visible])


def dashboard():
    """Use only live aliases, never a wildcard over all rebuild generations."""
    panels = []
    posts, units = (f"FROM {alias}" for alias in ALIASES)
    shown = " | WHERE visible == true"
    for index, (title, source, label) in enumerate([
        ("帖子索引总量", posts, "条记录"), ("可见帖子", posts + shown, "条帖子"),
        ("出租单元索引总量", units, "条记录"), ("可见出租单元", units + shown, "个单元"),
    ]):
        panels.append({
            "type": "vis", "grid": {"x": index * 12, "y": 0, "w": 12, "h": 6},
            "config": {"type": "metric", "title": title,
                       "data_source": {"type": "esql", "query": source + f" | STATS `{label}` = COUNT(*)"},
                       "metrics": [{"type": "primary", "column": label}]},
        })

    def bars(x, y, title, source, dimension, by, measure, operation):
        query = (f"{source} | STATS `{measure}` = {operation} BY `{dimension}` = {by}"
                 f" | SORT `{measure}` DESC, `{dimension}` ASC | LIMIT 10")
        colors = {"单元数": "#087E77", "月租（元）": "#3366B2", "帖子数": "#7750AA"}
        layer = {"type": "bar_horizontal", "data_source": {"type": "esql", "query": query},
                 "x": {"column": dimension},
                 "y": [{"column": measure, "color": {"type": "static", "color": colors[measure]}}]}
        panels.append({"type": "vis", "grid": {"x": x, "y": y, "w": 24, "h": 12},
                       "config": {"type": "xy", "title": title, "layers": [layer],
                                  "styling": {"bars": {"data_labels": {"visible": True}}}}})

    district = 'CONCAT(city, " · ", district)'
    bars(0, 6, "各区可见出租单元", units + shown, "区域", district, "单元数", "COUNT(*)")
    bars(24, 6, "各区平均月租（元）", units + shown + " AND rent IS NOT NULL",
         "区域", district, "月租（元）", "ROUND(AVG(rent) / 100.0, 2)")
    bars(0, 18, "可见帖子类型", posts + shown, "类型",
         'CASE(promotion, "推广帖", "普通帖")', "帖子数", "COUNT(*)")
    bars(24, 18, "可见出租单元的租赁方式", units + shown, "方式",
         'CASE(mode == "WHOLE", "整租", mode == "ROOM", "分间", "其他")', "单元数", "COUNT(*)")
    return {"title": "享租客 · 帖子与出租单元", "panels": panels,
            "description": "开发环境。索引总量包含不可见记录。图表只统计可见记录，月租由分换算为元。"}


def setup_dashboard():
    path = PREFIX + "/api/dashboards/" + DASHBOARD
    if request(KB, path, missing=True) is None:
        definition = dashboard()
        for panel in definition["panels"]:
            cfg = panel["config"]
            query = cfg.get("layers", [cfg])[0]["data_source"]["query"]
            request(ES, "/_query", "POST", {"query": query}, viewer=True)
        request(KB, path, "PUT", definition)
    request(KB, path, viewer=True)
    print("http://127.0.0.1:5601" + PREFIX + "/app/dashboards#/view/" + DASHBOARD)


if __name__ == "__main__":
    start()
    setup_access()
    setup_views()
    setup_dashboard()
