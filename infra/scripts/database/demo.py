"""Seed a fresh local demo through the project's real HTTP workflows, resumable after interruption."""
from __future__ import annotations

import http.client
import json
from pathlib import Path
import uuid
from datetime import datetime, timedelta, timezone

import pymysql
from common import DatabaseError, connect
from schema import USERS

IMAGES = Path(__file__).with_name("images")
HOMES = (
    ("杭州", "余杭区", "松影里", "南向阳台一居", "阳台朝南，独立厨房带推拉门。窗边留出一块能放矮柜的位置。",
     ["living", "kitchen"], [("整套一居", 46.5, 2920, "南")]),
    ("杭州", "西湖区", "临溪小筑", "餐厨分开的两居", "餐桌挨着厨房，两间卧室在客厅两侧，方便作息不同的室友。",
     ["dining", "study"], [("整套两居", 78.2, 4150, "东南")]),
    ("杭州", "拱墅区", "晴川庭", "窗边有书桌的开间", "书桌和床分列窗户两侧，进门有一排到顶的衣柜。",
     ["studio", "desk-bed"], [("整套开间", 32.8, 2280, "东")]),
    ("杭州", "余杭区", "听雨西庭", "阳台主卧和书桌次卧", "两间卧室独立出租。厨房、客厅和洗衣机共用，主卧通阳台。",
     ["south-bed", "rain-desk"], [("南向主卧", 19.8, 1760, "南"), ("书桌次卧", 13.5, 1280, "东")]),
    ("苏州", "吴中区", "望竹公馆", "厨房独立的一居", "床头朝窗，厨房有门，洗衣机在独立生活阳台。",
     ["suzhou-bed", "kitchen"], [("整套一居", 51.7, 2760, "南")]),
    ("杭州", "滨江区", "云栖南苑", "带生活阳台的三居", "客餐厅相连，三间卧室可以分别安排睡眠、学习和储物。",
     ["family", "dining"], [("整套三居", 108.6, 5500, "南北")]),
    ("杭州", "滨江区", "栖岸新里", "两间卧室各有办公区", "共用厨房和卫浴，公共过道直通晾衣区。",
     ["desk-bed", "study"], [("东向大卧", 18.5, 1680, "东"), ("书桌小卧", 11.8, 1080, "北")]),
)


def key(label: str) -> str:
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "enjoy-rent/local-demo/v1/" + label))


def demo_identity(owner: int) -> str:
    """The fictitious, stable identity used by the local seed and preflight check."""
    return f"000000{owner:012d}"


class Demo:
    def __init__(self, db, cfg, port):
        self.db = db
        self.port = port
        self.password = cfg["DEMO_PASSWORD"]
        self.sessions = {}
        self.ids = {}

    def row(self, sql, *args):
        with self.db.cursor(pymysql.cursors.DictCursor) as cur:
            cur.execute(sql, args)
            return cur.fetchone()

    def api(self, method, route, who=None, body=None, *, upload=None, workspace=None):
        headers = {}
        if who:
            headers["Authorization"] = "Bearer " + self.sessions[who]["accessToken"]
        if workspace:
            headers["X-Chat-Workspace"] = workspace
        if upload:
            purpose, filename, data = upload
            boundary = uuid.uuid4().hex
            mime = "image/png" if filename.endswith(".png") else "image/jpeg"
            headers["Content-Type"] = "multipart/form-data; boundary=" + boundary
            payload = (f'--{boundary}\r\nContent-Disposition: form-data; name="purpose"\r\n\r\n{purpose}\r\n'
                       f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"\r\n'
                       f'Content-Type: {mime}\r\n\r\n').encode() + data + f"\r\n--{boundary}--\r\n".encode()
        elif body is not None:
            headers["Content-Type"] = "application/json"
            payload = json.dumps(body, ensure_ascii=False).encode()
        else:
            payload = None
        # No redirect, proxy, third-party hostname or token in the URL.
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=30)
        try:
            conn.request(method, route, body=payload, headers=headers)
            response = conn.getresponse()
            raw = response.read()
            if response.status // 100 != 2:
                raise DatabaseError(f"Demo {method} {route} returned HTTP {response.status}.")
            result = json.loads(raw)
            if result["code"] != 0:
                raise DatabaseError(f"Demo {method} {route} returned a business error.")
            return result["data"]
        finally:
            conn.close()

    def login(self, who):
        if who in self.sessions:
            self.logout(who)
        username = "demo_" + who
        session = self.api("POST", "/api/auth/login", body={"username": username, "password": self.password})
        self.sessions[who] = session
        user = session["user"]
        stored = self.row("SELECT id FROM app_user WHERE enabled=1 AND username=%s", username)
        if not stored or user["username"] != username or user["id"] != stored["id"]:
            raise DatabaseError("Local backend and database identities disagree.")
        self.ids[who] = stored["id"]
        return user["roles"]

    def logout(self, who):
        self.api("POST", "/api/auth/logout", body={"refreshToken": self.sessions.pop(who)["refreshToken"]})

    def file(self, who, label, purpose="PUBLIC_IMAGE"):
        filename = "local-demo-" + label + (".jpg" if purpose == "PUBLIC_IMAGE" else ".png")
        found = self.row("""SELECT id FROM file_object WHERE uploader_user_id=%s AND original_filename=%s
                          AND purpose=%s AND status='READY' ORDER BY id LIMIT 1""", self.ids[who], filename, purpose)
        if found:
            return found["id"]
        data = (IMAGES / (label + Path(filename).suffix)).read_bytes()
        return self.api("POST", "/api/files", who, upload=(purpose, filename, data))["id"]

    def creator(self):
        request = key("creator")
        row = self.row("SELECT id,status FROM creator_application WHERE applicant_user_id=%s AND request_id=%s",
                       self.ids["creator"], request)
        if not row:
            name, bio = USERS["demo_creator"]
            row = self.api("POST", "/api/me/creator-enrollment", "creator", {
                "displayName": name, "bio": bio, "agreeRules": True, "sampleType": "DRAFT",
                "draftTitle": "看房前，把书桌尺寸记在手机里",
                "draftBody": "我会把书桌和显示器的尺寸带到现场，量一下窗台高度，再试试柜门能否打开。"
                             "窗边插座离桌子多远，往往比宣传图上的面积更能说明问题。",
                "requestId": request})
        if row["status"] == "PENDING":
            self.api("POST", f"/api/admin/creator-applications/{row['id']}/review", "admin",
                     {"approve": True, "reason": "已审核本地演示样稿。"})
        if "CREATOR" not in self.login("creator"):
            raise DatabaseError("Creator review did not grant the creator role.")

    def housing(self, n, address):
        owner, request = self.ids["owner"], key(f"housing/{n}")
        proof = self.file("owner", f"proof-{n}", "PROPERTY_OWNERSHIP")
        lookup = """SELECT id,status,identity_application_id,rental_property_id FROM owner_housing_application
                    WHERE applicant_user_id=%s AND request_id=%s"""
        row = self.row(lookup, owner, request)
        if not row:
            payload = {"requestId": request, "housing": {"certificateFileIds": [proof],
                       "certificateNumber": f"ER-DEMO-{n}", "propertyLocation": address}}
            if n == 1:
                documents = [self.file("owner", "identity-" + i, "OWNER_IDENTITY") for i in ("a", "b")]
                self.api("POST", "/api/owner-applications", "owner",
                         {**payload, "legalName": "演示林舟", "identityFileIds": documents})
            else:
                self.api("POST", "/api/owner/housing-applications", "owner", payload)
            row = self.row(lookup, owner, request)
        if not row:
            raise DatabaseError("Backend did not write to the expected local database.")
        if n == 1:
            identity = self.row("SELECT id,status FROM owner_application WHERE id=%s AND applicant_user_id=%s",
                                row["identity_application_id"], owner)
            if identity and identity["status"] == "PENDING":
                self.api("POST", f"/api/admin/owner-applications/{identity['id']}/review", "admin",
                         {"approve": True, "reason": "仅用于本地演示的虚构身份材料。",
                          "identityNumber": demo_identity(owner)})
        if row["status"] == "PENDING":
            self.api("POST", f"/api/admin/housing-applications/{row['id']}/review", "admin",
                     {"approve": True, "reason": "本地虚构产权材料中的姓名、编号和坐落一致。"})
        if n == 1 and "OWNER" not in self.login("owner"):
            raise DatabaseError("Owner verification failed.")
        return proof, row["rental_property_id"]

    def property(self, n, home):
        city, area, estate, title, desc, images, rooms = home
        address = f"{city}市{area}{estate}演示住区{n}幢{300+n}室"
        proof, pid = self.housing(n, address)
        if not pid:
            photos = [self.file("owner", label) for label in images]
            whole = len(rooms) == 1
            use = "PRIVATE" if whole else "SHARED"
            units = [{"code": "WHOLE" if whole else "ROOM_" + chr(65+i), "name": name, "area": meters,
                      "monthlyRentFen": rent * 100,
                      "details": {"orientation": facing, "description": desc,
                                  "photoFileIds": photos if whole else [photos[i]],
                                  "toilet": use, "shower": use, "wifi": True, "washer": use}}
                     for i, (name, meters, rent, facing) in enumerate(rooms)]
            pid = self.api("POST", "/api/owner/properties", "owner", {
                "rentalMode": "WHOLE" if whole else "ROOM", "title": f"{estate} · {title}",
                "province": "浙江省" if city == "杭州" else "江苏省", "city": city, "district": area,
                "community": estate, "address": address, "description": desc + " 本房源仅供本地演示。",
                "ownershipFileId": proof, "photoFileIds": photos, "units": units})["id"]
        route = f"/api/owner/properties/{pid}"
        view = self.api("GET", route, "owner")
        if view["status"] == "DRAFT":
            view = self.api("POST", route + "/submit", "owner", {"version": view["version"]})
        if view["status"] == "PENDING":
            view = self.api("POST", f"/api/admin/properties/{pid}/review", "admin",
                            {"approve": True, "reason": "本地演示房源已核对产权及室内照片。", "version": view["version"]})
        if view["status"] == "APPROVED" and not view["published"]:
            view = self.api("PUT", route + "/publication", "owner", {"published": True, "version": view["version"]})
        if not view["published"]:
            raise DatabaseError("Demo property requires manual review.")
        return view

    def post(self, who, title, body, **extra):
        found = self.row("SELECT id FROM community_post WHERE author_user_id=%s AND title=%s LIMIT 1",
                         self.ids[who], title)
        if found:
            return found["id"]
        route = "/api/creator/posts" if extra.get("cooperationId") else "/api/posts"
        return self.api("POST", route, who, {"title": title, "body": body, **extra})["id"]

    def promote(self, home, unit):
        request = key(f"offer/{unit['id']}")
        offer = self.row("SELECT id,status,version FROM cooperation WHERE creator_user_id=%s AND request_id=%s",
                         self.ids["creator"], request)
        if not offer:
            expiry = datetime.now(timezone.utc) + timedelta(days=180)
            offer = self.api("POST", "/api/cooperations", "creator",
                             {"unitId": unit["id"], "arrivalFen": 2000, "dealFen": 100000,
                              "expiresAt": expiry.isoformat(timespec="milliseconds"), "requestId": request})
        if offer["status"] == "PENDING":
            offer = self.api("POST", f"/api/cooperations/{offer['id']}/decision", "owner",
                             {"version": offer["version"], "approve": True, "reason": "同意本地演示推广报价。"})
        if offer["status"] != "ACTIVE":
            raise DatabaseError("Existing demo offer was changed. No decision has been overwritten.")
        _, _, estate, title, desc, images, _ = home
        text = f"{estate}的{unit['name']}约 {unit['area']} 平方米，月租 {unit['monthlyRentFen']//100} 元。{desc}"
        photos = [self.file("creator", images[1])] if unit["code"] == "ROOM_B" else []
        return self.post("creator", f"{estate}｜{unit['name']}，{title}", text,
                         photoFileIds=photos, cooperationId=offer["id"])

    def fill(self):
        for who in ("tenant", "admin", "owner", "creator"):
            self.login(who)
        if not self.api("GET", "/api/wallet/top-up-options", "owner")["enabled"]:
            raise DatabaseError("Refusing to seed a backend without the local demo profile.")
        self.creator()
        properties = [self.property(n, home) for n, home in enumerate(HOMES, start=1)]
        for n in range(2):
            self.api("POST", "/api/demo/wallet/top-ups", "owner",
                     {"packageCode": "LARGE", "requestId": key(f"top-up/{n}")})
        posts = [self.promote(home, unit) for home, view in zip(HOMES[:-1], properties[:-1])
                 for unit in view["units"]]
        self.post("tenant", "看一居时，我先试厨房的门", "炒菜前把门带上，再走一趟从水槽到餐桌的路，才知道做饭方不方便。",
                  province="浙江省", city="杭州", district="余杭区", photoFileIds=[self.file("tenant", "kitchen")])
        self.post("creator", "合租之前聊聊洗衣机", "作息不一样，入住前约好晚上几点前洗完衣服，省去许多麻烦。",
                  province="浙江省", city="杭州", district="滨江区", photoFileIds=[self.file("creator", "study")])
        path = f"/api/posts/{posts[0]}/comments"
        question = self.api("POST", path, "tenant", {"body": "厨房和客厅之间有门吗？", "requestId": key("comment")})
        self.api("POST", path, "owner", {"body": "有推拉门，看房时可以试一下。", "requestId": key("reply"),
                                          "replyToCommentId": question["id"]})
        self.api("PUT", f"/api/posts/{posts[0]}/like", "tenant")
        chat = self.api("POST", "/api/conversations", "tenant",
                        {"contextType": "PROPERTY", "contextId": properties[0]["id"]})
        route = f"/api/conversations/{chat['id']}/messages"
        self.api("POST", route, "tenant", {"body": "周末方便看看厨房和阳台吗？", "requestId": key("chat/q")})
        self.api("POST", route, "owner", {"body": "可以，选好时间后请从房源页预约。", "requestId": key("chat/a")},
                 workspace="OWNER")
        result = self.api("GET", f"/api/admin/wallet/reconciliation/{self.ids['owner']}", "admin")
        if not result["consistent"]:
            raise DatabaseError("Demo wallet reconciliation failed.")
        print(f"HTTP demo complete. {len(properties)} properties, {len(posts)} active offers and "
              f"{len(posts) + 2} posts. Wallet reconciled.")


def seed(cfg, test, base):
    port = 18088 if test else 8088
    if base and base.rstrip("/") not in (f"http://127.0.0.1:{port}", f"http://localhost:{port}"):
        raise DatabaseError("Only the matching local demo or test backend is allowed.")
    with connect(cfg, test) as db:
        db.autocommit(True)
        demo = Demo(db, cfg, port)
        marker = "DEMO_SEED_V1"
        lock = demo.row("SELECT GET_LOCK(CONCAT(DATABASE(),':demo-seed'),30) AS ok")
        if lock["ok"] != 1:
            raise DatabaseError("Another local demo initialization is in progress.")
        if demo.row("SELECT id FROM operation_event WHERE subject_type=%s AND subject_id=1 AND action='COMPLETE'",
                    marker):
            print("Demo already initialized. Existing user changes preserved.")
            return
        try:
            demo.fill()
            with db.cursor() as cur:
                cur.execute("""INSERT INTO operation_event(actor_kind,subject_type,subject_id,action,detail)
                    VALUES ('SYSTEM',%s,1,'COMPLETE','Windows 本地演示数据已通过 HTTP 创建')""", (marker,))
        finally:
            for who in list(demo.sessions):
                try:
                    demo.logout(who)
                except (OSError, DatabaseError):
                    print("Could not close a local demo session. Its normal expiration still applies.")
