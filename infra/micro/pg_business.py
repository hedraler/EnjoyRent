"""Synthetic business probes for the disposable pg_pilot cluster only."""
from __future__ import annotations

import json
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone

import bcrypt
import requests

import runner
from verify_balances import Audit


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def instant(**offset):
    return (datetime.now(timezone.utc) + timedelta(**offset)).isoformat(timespec="milliseconds")


def wait_for(predicate, label, timeout=60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        runner.check()
        value = predicate()
        if value:
            return value
        time.sleep(0.6)
    raise RuntimeError("Timed out: " + label)


ROLES = {101: ("OWNER",), 103: ("TENANT", "ADMIN"), 104: ("TENANT",), 105: ("TENANT",), 106: ("CREATOR",)}


def users(pilot, db):
    for uid, roles in ROLES.items():
        hashed = bcrypt.hashpw(pilot.secret("login-" + str(uid)).encode(), bcrypt.gensalt()).decode()
        db.execute("INSERT INTO app_user(id,username,password_hash) VALUES(%s,%s,%s)",
                   (uid, "PilotUser" + str(uid), hashed))
        for role in roles:
            db.execute("INSERT INTO user_role(user_id,role) VALUES(%s,%s)", (uid, role))


def members(db):
    for uid in ROLES:
        db.execute("INSERT INTO wallet_member(user_id,enabled,revision) VALUES(%s,true,1)", (uid,))


def seed(pilot):
    if not pilot.from_mysql:
        with pilot.target("user") as target, target.connect("app") as db, db.transaction():
            users(pilot, db)
        with pilot.target("wallet") as target, target.connect("app") as db, db.transaction():
            members(db)
    with pilot.target("property") as target, target.connect("app") as db:
        snapshot = db.execute("""SELECT snapshot_json FROM property_revision
                                 WHERE property_id=1081 AND revision_number=1""").fetchone()[0]
    with pilot.target("promotion") as target, target.connect("app") as db, db.transaction():
        for uid, roles in ROLES.items():
            db.execute("INSERT INTO author_card VALUES(%s,%s,%s,'',NULL,true,%s,%s,now(),1)",
                       (uid,"PilotUser" + str(uid), "演练用户" + str(uid), "OWNER" in roles, "CREATOR" in roles))
        db.execute("""INSERT INTO listing_card VALUES(1081,101,201,1,1,'APPROVED',true,'WHOLE',%s,now())""",
                   (json.dumps(snapshot),))
        db.execute("INSERT INTO unit_card VALUES(81,1081,false)")
        db.execute("""INSERT INTO cooperation(id,unit_id,owner_user_id,creator_user_id,arrival_fen,deal_fen,
                rules_version,expires_at,status,request_id,accepted_at)
                VALUES(5101,81,101,106,2000,5000,'v1',now()+interval '30 days','ACTIVE',%s,now())""",
                   (str(uuid.uuid4()),))
        db.execute("""INSERT INTO community_post(id,author_user_id,title,body,photo_ids_json,cooperation_id)
                VALUES(5101,106,'样例分享','房屋体验','[]',5101)""")
        db.execute("""INSERT INTO promotion_touch(tenant_user_id,post_id,cooperation_id,unit_id)
                      VALUES(104,5101,5101,81)""")


def buckets(pilot):
    """Move populated buckets out and back before any application instance starts."""
    import pg_bucket
    import psycopg

    result = {}
    uid = 100103
    slot = pg_bucket.bucket(uid)
    require(slot == 4, "Unexpected bucket fixture")
    for name, (service, _, _) in pg_bucket.RELATIONS.items():
        with pilot.target(service) as target:
            require(target.env == "exercise" and target.port == 25532, "Exercise database required")
            with target.connect("app") as db, db.transaction():
                original, epoch = pg_bucket.routing(db, name, slot)
                table = f"{name}_{original:02d}"
                if name == "user_post_view":
                    db.execute(f"INSERT INTO {table}(user_id,post_id) VALUES(%s,5101)", (uid,))
                elif name == "user_property_view":
                    db.execute(f"INSERT INTO {table}(user_id,property_id) VALUES(%s,1081)", (uid,))
                elif pilot.from_mysql:
                    require((original, epoch) == (3, 12), "Pre-existing non-default bucket route lost in COPY")
                else:
                    notification = db.execute("""INSERT INTO notification_identity(recipient_user_id,source_event_id)
                                             VALUES(%s,'pilot-moved-bucket') RETURNING id""", (uid,)).fetchone()[0]
                    db.execute(f"""INSERT INTO {table}(id,recipient_user_id,actor_user_id,kind,source_event_id)
                               VALUES(%s,%s,106,'FOLLOW','pilot-moved-bucket')""", (notification, uid))
                require(db.execute("""SELECT partition_id FROM shard_map WHERE relation_name=%s AND bucket=%s
                                       FOR SHARE""", (name, slot)).fetchone() == (original,), "Wrong bucket")
                try:
                    with target.connect() as writer, writer.transaction():
                        writer.execute("SET LOCAL lock_timeout='200ms'")
                        pg_bucket.routing(writer, name, slot, True)
                except psycopg.errors.LockNotAvailable:
                    pass
                else:
                    raise RuntimeError("Bucket move did not wait for an in-flight request")
            first = pg_bucket.move(target, name, slot, (original + 1) % 4, epoch)
            try:
                pg_bucket.move(target, name, slot, original, epoch)
            except RuntimeError as exc:
                require("Stale move" in str(exc), "Unexpected routing failure")
            else:
                raise RuntimeError("Old epoch was accepted")
            second = pg_bucket.move(target, name, slot, original, epoch + 1)
            require(first["digest"] == second["digest"] and first["count"] == second["count"] == 1,
                    "Bucket contents changed on roundtrip")
            with target.connect("app") as db:
                require(pg_bucket.routing(db, name, slot) == (original, epoch + 2), "Incorrect final bucket route")
            result[name] = dict(bucket=slot, rows=1, originalEpoch=epoch, finalEpoch=epoch + 2,
                                digestMatched=True, staleRejected=True, shareLockRespected=True)
    return result


class Business(Audit):
    def __init__(self, pilot):
        self.env = "exercise"
        self.pilot = pilot
        self.origin = "http://127.0.0.1:24600/api/"
        self.drill = pilot.root / "drill"
        self.tokens = {}
        self.report = {}

    def sql(self, domain, query, args=None):
        runner.check()
        require(query.strip().upper().startswith("SELECT"), "Read-only audit expected")
        with self.pilot.target(domain) as target, target.connect("app") as db, db.transaction():
            db.execute("SET TRANSACTION READ ONLY")
            return db.execute(query, args).fetchall()

    def request(self, route, uid=None, body=None, *, post=False, accepted=(200,)):
        headers = {"Authorization": "Bearer " + self.tokens[uid]} if uid else {}
        with requests.Session() as http:
            http.trust_env = False
            reply = http.request("POST" if post or body is not None else "GET", self.origin + route,
                                 headers=headers, json=body, timeout=18, allow_redirects=False)
        require(reply.status_code in accepted, route.split("?")[0] + " HTTP " + str(reply.status_code))
        if reply.status_code >= 400:
            return reply.status_code
        return reply.json().get("data")

    def login(self):
        for uid in (101, 103, 104, 105):
            result = self.request("auth/login", body=dict(
                username="PilotUser" + str(uid), password=self.pilot.secret("login-" + str(uid))))
            self.tokens[uid] = result["accessToken"]

    def funding(self):
        body = dict(requestId=str(uuid.uuid4()), packageCode="LARGE")
        with ThreadPoolExecutor(max_workers=3) as workers:
            topups = list(workers.map(lambda _: self.request("demo/wallet/top-ups", 101, body), range(3)))
        require(len({r["id"] for r in topups}) == 1, "Duplicate wallet credit")
        self.report["topUpReceipts"] = 1
        print("Concurrent wallet replay passed", flush=True)

    def booking(self):
        current = self.request("rent-assistant/units/check", 104, [81])[0]["unit"]
        body = {key: current[key] for key in ("unitId", "propertyId", "revision", "monthlyRentFen")}
        body.update(startsAt=instant(hours=7), requestId=str(uuid.uuid4()))
        booking = self.request("bookings", 104, body)
        bid = booking["id"]
        require(booking["status"] == "REQUESTED" and not booking["address"] and
                booking["source"]["arrivalFen"] == 2000, "Unexpected promoted booking")
        require(self.request("bookings", 104, body)["id"] == bid, "Duplicate booking")
        self.request("bookings", 104, dict(body, unitId=82), accepted=(409,))
        path = "bookings/" + str(bid)
        before = self.request("wallet", 101)
        action = dict(version=booking["version"], reason="隔离预约测试")
        self.request(path + "/accept", 104, action, accepted=(403,))
        signal = self.drill / "lost-reserve-reply"
        signal.touch(exist_ok=False)
        accepted = self.request(path + "/accept", 101, action)
        require(not signal.exists() and signal.with_suffix(".observed").is_file(),
                "Reservation reply-loss drill not observed")
        require(accepted["status"] == "ACCEPTED" and accepted["arrivalReservationId"],
                "Reservation status not recovered")
        require(self.request("wallet",101)["frozenFen"] == before["frozenFen"] + 2000,
                "Incorrect wallet hold")
        paid = self.request("demo/" + path + "/pay", 104, post=True)
        require(paid["paymentStatus"] == "PAID" and paid["address"], "Payment or access control failed")
        require(self.request("demo/" + path + "/pay", 104, post=True)["id"] == bid, "Payment replay failed")
        reverse = dict(version=paid["version"], reason="隔离退回测试")
        for _ in range(2):
            cancelled = self.request(path + "/cancel", 104, reverse)
            require(cancelled["status"] == "CANCELLED" and cancelled["paymentStatus"] == "REFUNDED",
                    "Refund did not converge")
        wait_for(lambda: self.request("wallet",101)["frozenFen"] == before["frozenFen"], "wallet release")
        require(self.request("wallet",101)["availableFen"] == before["availableFen"], "Balance differs")
        rows = self.sql("trade","SELECT kind,amount_fen FROM deposit_transaction WHERE booking_id=%s ORDER BY id",(bid,))
        require(rows == [("PAY",5000),("REFUND",5000)], "Unexpected deposit entries")
        op = self.sql("trade","SELECT operation_id FROM inventory_link WHERE kind='BOOK' AND subject=%s",(bid,))[0][0]
        wait_for(lambda: self.sql("property", "SELECT phase FROM unit_decision WHERE operation_id=%s",
                                  (op,)) == [("RELEASED",)], "inventory release")
        self.report["booking"] = dict(orders=1, paidFen=5000, refundedFen=5000, releasedFen=2000,
                                      lostReserveReply=True, inventoryReleased=True)
        print("Reservation, reply loss, payment and refund passed", flush=True)

    def delivery(self):
        wait_for(lambda: self.sql("trade", """SELECT count(*) FROM booking_outbox
                 WHERE NOT sent OR accept_notice_status='PENDING'""") == [(0,)], "booking MQ delivery")
        def personal_matches():
            try:
                return self.audit()
            except (ValueError, AssertionError):
                return None
        before = wait_for(personal_matches, "ledger and inventory reconciliation")
        rows = self.sql("wallet", """SELECT event_id FROM domain_event_outbox WHERE status='SENT'
                       AND delivery_channel='FACT' ORDER BY id DESC""")
        key = next((k for k, in rows if self.sql("trade",
            "SELECT count(*) FROM event_receipt WHERE source='wallet' AND event_id=%s", (k,)) == [(1,)]), None)
        require(key, "No committed wallet receipt")
        with self.pilot.target("wallet") as target, target.connect("app") as db:
            # The synthetic producer lost the database acknowledgement after successful delivery.
            db.execute("""UPDATE domain_event_outbox SET status='PENDING',sent_at=NULL
                          WHERE event_id=%s AND status='SENT'""", (key,))
        wait_for(lambda: self.sql("wallet","SELECT status FROM domain_event_outbox WHERE event_id=%s",
                                  (key,)) == [("SENT",)], "wallet message replay")
        trade_log = self.pilot.trade_log
        wait_for(lambda: trade_log.read_text("utf8",errors="replace").count("key=" + key + " deliveryAttempt=") >= 2,
                 "second broker delivery")
        require(self.sql("trade","SELECT count(*) FROM event_receipt WHERE source='wallet' AND event_id=%s",
                         (key,)) == [(1,)], "Repeated event receipt")
        after = self.audit()
        require(before["personal"]["sha256"] == after["personal"]["sha256"] and
                not any(after["issues"].values()) and after["personal"]["differences"] == 0,
                "Replaying a committed message changed the ledger")
        self.report["reconciliation"] = dict(checks=len(after["issues"]), entries=after["personal"]["matched"],
                                             differences=0, duplicateReceipts=0, unsentBookingTimers=0)
        print("Booking delivery, broker replay and ledger reconciliation passed", flush=True)

    def run(self):
        self.login()
        self.funding()
        self.booking()
        self.coupons()
        self.delivery()
        return self.report

    def coupons(self):
        schedule = dict(name="演练库存", thresholdFen=10000, discountFen=2500, total=1,
                        claimStart=instant(minutes=-2), claimEnd=instant(hours=1), useUntil=instant(days=1))
        campaign = self.request("owner/coupon-campaigns", 101, schedule)
        cid = campaign["id"]
        self.request(f"owner/coupon-campaigns/{cid}/publish?version=" + str(campaign["version"]), 101, post=True)
        route = f"coupon-campaigns/{cid}/claims"
        (self.drill / "coupon-ack").touch(exist_ok=False)
        users = [104,105] * 4
        with ThreadPoolExecutor(max_workers=8) as pool:
            replies = list(pool.map(lambda uid: self.request(route, uid, post=True), users))
        attempts = {(uid, result["claimId"]) for uid, result in zip(users, replies, strict=True)
                    if result.get("claimId")}
        require(len(attempts) == 1, "Campaign admitted more or fewer than one unique tenant")
        winner, claim = attempts.pop()
        wait_for(lambda: self.request(route + "/" + claim, winner)["status"] == "SUCCESS", "coupon issue")
        wait_for(lambda: (self.drill / "coupon-ack.observed").is_file(), "lost coupon acknowledgement")
        self.request(route + "/" + claim, 105 if winner == 104 else 104, accepted=(404,))
        require(self.request(route, winner, post=True)["claimId"] == claim, "Coupon request ID changed")
        wait_for(lambda: self.pending_coupons(cid) == 0, "coupon queue recovery")
        counts = self.sql("trade", """SELECT c.remaining,COUNT(u.id) FROM coupon_campaign c
              LEFT JOIN user_coupon u ON u.campaign_id=c.id WHERE c.id=%s GROUP BY c.id""", (cid,))
        require(counts == [(0,1)], "Campaign stock and issued coupons disagree")
        self.report["coupons"] = dict(requests=len(users), issued=1, remaining=0, lostAckRecovered=True)
        print("Concurrent last coupon and lost acknowledgement passed", flush=True)

    def pending_coupons(self, cid):
        import redis
        key = "erms:exercise:coupon:v2:{" + str(cid) + "}:stream"
        with redis.Redis(port=self.pilot.redis_port,password=self.pilot.secret("redis"),socket_timeout=3) as cache:
            groups = cache.xinfo_groups(key)
            require(len(groups) == 1, "Missing coupon consumer group")
            return groups[0]["pending"]
