"""Additional local gateway proofs. Writes only synthetic data, does not make cloud requests."""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import re
import secrets
import sys
import time
import uuid

import requests

import deploy
import lab
import runner
from trade_test import TestLab, action, key
from verify_balances import Audit
from verify_housing import upload
from verify_identity import Client, account, issue
from verify_independence import DEST
from verify_projection_latency import preflight, until

if not __debug__:
    raise SystemExit("Enable assertions")


class Probe(Client):
    """Keep method, template, status and response ID. Never persist body, cookies or headers."""
    def __init__(self, env):
        super().__init__(env)
        self.templates = {}
        spec = json.loads((lab.ROOT/"docs/micro/enjoyrent-gateway.openapi.json").read_text("utf8"))
        for path, ops in spec["paths"].items():
            match = re.compile(re.sub(r"\{[^}]+\}",r"[^/?]+",path))
            for verb in ops:
                if verb in ("get","post","delete","put","head","patch"):
                    self.templates.setdefault(verb.upper(),[]).append((path,match))

    def request(self, label, route, status=200, token=None, body=None, headers=None,
                endpoint=None, method=None, **kwargs):
        runner.check()
        assert endpoint is None and route.startswith("/api/") and ".." not in route
        verb = method or ("GET" if body is None else "POST")
        concrete = route.split("?")[0]
        options = [path for path,match in self.templates[verb] if match.fullmatch(concrete)]
        if concrete in options:
            template = concrete
        else:
            assert len(options) == 1
            template = options[0]
        safe_headers = dict(headers or {})
        if token:
            safe_headers["Authorization"] = "Bearer "+token
        with requests.Session() as client:
            client.trust_env = False
            started = time.monotonic()
            r = client.request(verb, self.base+route, json=body, headers=safe_headers,
                               allow_redirects=False, timeout=22, **kwargs)
            elapsed = round(1000*(time.monotonic()-started),2)
        rid = str(uuid.UUID(r.headers["X-Request-ID"]))
        self.out.append(dict(method=verb,path=template,request=rid,status=r.status_code,ms=elapsed))
        if status is not None:
            assert r.status_code in ((status,) if isinstance(status,int) else status)
        return r


class Trial(TestLab):
    def __init__(self, env, mode):
        self.env = env
        self.client = Probe(env)
        self.drill = lab.LOCAL/env/"drill"
        self.people = {}
        self.mode = mode
        self.run = uuid.uuid4().hex
        self.dest = DEST/"additional"/(env+"-"+mode+"-"+self.run)
        self.dest.mkdir(parents=True)
        self.path = self.dest/"summary.json"
        self.report = dict(environment=env, phase=mode, run=self.run, passed=False,
                           calls=self.client.out, facts={})
        self.facts = self.report["facts"]

    def save(self):
        lab.write_json(self.path,self.report)

    def synthetic(self, role):
        assert role not in self.people
        item = account()
        item["password"] = "Pt!8"+secrets.token_hex(13)
        issue(self.client,item)
        uid = self.client.request("signup","/api/auth/register",201,body=item).json()["data"]["id"]
        session = self.client.login(item["username"],item["password"])
        self.people[role] = session
        assert self.user(role) == uid
        return uid

    def run_check(self, test):
        runner.check()
        print("Supplement",self.dest.name,flush=True)
        try:
            ready = self.client.request("ready","/api/agent/v1/health").json()
            assert ready["index"]["environment"] == self.env and ready["vectors"] == "offline"
            for role in ("admin","owner","creator","tenant"):
                self.people[role] = self.client.login("demo_"+role)
            test(self)
        except Exception as exc:
            self.report["errorType"] = type(exc).__name__
            if self.client.out:
                self.report["last"] = self.client.out[-1]
            raise
        finally:
            try:
                runner.check()
                for session in self.people.values():
                    self.client.logout(session["refreshToken"])
                runner.check()
            finally:
                self.save()
        self.report["passed"] = True
        self.save()
        print("PASS",self.env,self.mode,len(self.client.out),"observations",flush=True)

    def call(self,route,role="tenant",body=None,method=None,status=200,label=None):
        token = self.people[role]["accessToken"] if role else None
        resp = self.client.request("scenario","/api/"+route,status=status,token=token,body=body,method=method)
        if resp.status_code >= 400:
            return resp.status_code
        obj = resp.json()
        return obj if route.startswith("agent/") else obj.get("data")

    def independent_audit(self):
        def complete():
            try:
                return Audit(self.env).audit()
            except (AssertionError,ValueError):
                return None
        return until(complete,55)

    def held(self):
        row = self.wallet()
        return row["availableFen"],row["frozenFen"]


def details(t):
    app = t.sql("user","SELECT MAX(id) FROM creator_application")[0][0]
    assert t.call(f"admin/creator-applications/{app}", "admin")["id"] == app
    t.call(f"admin/creator-applications/{app}","tenant",status=403)
    prop = t.sql("property","SELECT MAX(aggregate_id) FROM domain_event_outbox WHERE event_type='PropertyCreated'")[0][0]
    assert t.call(f"admin/properties/{prop}/revisions","admin")
    replay = f"admin/property-outbox/{prop}/replay"
    t.post(replay,"owner",status=403)
    prior = t.sql("property","SELECT count(*) FROM domain_event_outbox WHERE event_type='RecheckProperty' AND aggregate_id=%s",prop)[0][0]
    t.post(replay,"admin",status=202)
    until(lambda: t.sql("property","SELECT COUNT(*) FROM domain_event_outbox WHERE event_type='RecheckProperty' AND aggregate_id=%s AND status='SENT'",prop)[0][0] == prior+1)
    t.facts.update(propertyRecheck=True, applicationRoleDenied=True)
    file_id = upload(t.client,t.people["tenant"]["accessToken"],"LEASE_EVIDENCE")
    info = t.call(f"files/{file_id}")
    assert info["id"] == file_id and info["status"] == "READY" and info["purpose"] == "LEASE_EVIDENCE"
    assert not set(info).intersection({"storageKey","sha256","path"})
    t.call(f"files/{file_id}","creator",status=404)
    t.facts["privateMetadata"] = True
    owner = t.user("owner")
    reward = t.value("SELECT MIN(id) FROM reward_claim WHERE owner_user_id=%s",owner)
    contract,bill = t.read("""SELECT c.id,b.id FROM lease_contract c JOIN rent_bill b ON b.contract_id=c.id
                            WHERE c.owner_user_id=%s AND c.tenant_user_id=%s AND b.status='PAID' ORDER BY b.id LIMIT 1""",
                            owner,t.user("tenant"))[0]
    assert t.call(f"owner/workspace/contracts/{contract}","owner")["id"] == contract
    assert t.call(f"owner/workspace/rewards/{reward}","owner")["id"] == reward
    assert t.call(f"me/rent-bills/{bill}/coupons") == []
    t.call(f"me/rent-bills/{bill}/coupons","creator",status=404)
    ident,request_id = t.sql("wallet","""SELECT t.id,t.business_key FROM wallet_transaction t
              JOIN wallet_account a ON t.account_id=a.id WHERE a.owner_user_id=%s AND t.kind='SIMULATED_TOP_UP'
              ORDER BY t.id DESC LIMIT 1""",owner)[0]
    assert t.call("wallet/top-ups/"+str(uuid.UUID(request_id)),"owner")["id"] == ident
    t.call("wallet/top-ups/"+request_id,"creator",status=404)
    t.facts.update(ownedTopUp=True, ownerContract=True, ownerReward=True, paidBillEligible=0)
    # This deployment explicitly has no map key. A configured provider is not a test target.
    assert t.call("discovery/location/status",None)["enabled"] is False
    t.post("discovery/location",None,dict(latitude=30.27,longitude=120.15),503)
    t.post("discovery/location",None,dict(latitude=101.0,longitude=120.15),400)
    t.facts["mapDisabled"] = True


def community(t):
    sys.path.append(str(lab.AGENT/".venv/Lib/site-packages"))
    from websockets.sync.client import connect
    first = t.synthetic("author")
    second = t.synthetic("reader")
    for scope,table in [("message","member_card"),("promotion","author_card")]:
        until(lambda: t.sql(scope,f"SELECT count(*) FROM {table} WHERE id IN (%s,%s)",first,second) == ((2,),))
    assert first != second
    base = runner.url(t.env,"gateway")
    runner.check()
    with connect(base.replace("http:","ws:")+"/ws/conversations", origin=runner.url(t.env,"web"),
                 proxy=None,open_timeout=10,close_timeout=3) as ws:
        assert ws.response.status_code == 101
        ws.send(json.dumps(dict(type="AUTH",accessToken=t.people["author"]["accessToken"],workspace="PERSONAL")))
        assert json.loads(ws.recv(timeout=6))["data"]["type"] == "AUTHENTICATED"
        ws.send(json.dumps({"type":"PING"}))
        assert json.loads(ws.recv(timeout=6))["data"]["type"] == "PONG"
        req = ws.response.headers.get("X-Request-ID")
        t.facts.update(upgrade=101,firstFrame=True,pong=True)
        if req:
            t.client.out.append(dict(method="GET",path="/ws/conversations",status=101,request=str(uuid.UUID(req))))
    cid = t.post("conversations","author",dict(contextType="USER",contextId=second))["id"]
    t.post(f"conversations/{cid}/messages","author",dict(requestId=key(),body="隔离合成记录"))
    assert t.sql("message","SELECT COUNT(*) FROM consultation_message WHERE conversation_id=%s",cid) == ((1,),)
    sample = dict(title="入口复核 "+t.run[:6],body="隔离验收样本。",photoFileIds=[],
                  province="浙江省",city="杭州市",district="西湖区")
    post = t.post("posts","author",sample)
    pid = post["id"]
    t.facts.update(samplePost=pid)
    t.save()
    try:
        route = f"posts/{pid}"
        for method in ["PUT","DELETE"]:
            t.call(route+"/like","reader",method=method)
        for parent in (route,"properties/2"):
            comments = parent+"/comments"
            incoming = dict(requestId=key(),body="查看合成样本")
            item = t.post(comments,"reader",incoming)
            url = comments+"/"+str(item["id"])
            try:
                for method,count in [("PUT",1),("DELETE",0)]:
                    t.call(url+"/like","author",method=method)
                    rows = t.call(comments+"?size=30","reader")["items"]
                    assert next(r for r in rows if r["id"] == item["id"])["likeCount"] == count
            finally:
                runner.check()
                t.call(url,"reader",method="DELETE")
        t.facts["commentLikeCounts"] = [[1,0],[1,0]]
        data = dict(conversationIds=[cid,cid],note="同一会话只分发一次",requestId=key())
        first_share = t.post(route+"/shares","author",data)
        assert t.post(route+"/shares","author",data) == first_share
        t.post(route+"/shares","author",dict(data,note="改变附言"),409)
        delivery, = first_share["recipients"]
        assert delivery["userId"] == second and delivery["conversationId"] == cid
        assert delivery["noteMessageId"] != delivery["postMessageId"]
        assert t.sql("message","SELECT COUNT(*) FROM consultation_message WHERE conversation_id=%s",cid) == ((3,),)
        assert t.sql("message","SELECT COUNT(*) FROM message_post_share WHERE post_id=%s",pid) == ((1,),)
        t.facts.update(uniqueShares=1,messages=3,changedShareDenied=True)
    finally:
        runner.check()
        t.post(f"posts/{pid}/hide","author",action(post))
        t.call(f"posts/{pid}","reader",status=404)
        t.facts["withdrawn"] = True


def assistant(t):
    def closed():
        runner.check()
        assert t.client.request("closed","/api/agent/v1/health").json()["vectors"] == "offline"

    closed()
    p = "agent/v1/"
    rule = t.call(p+"rules/ER-BOOKING?version=1")
    assert rule["id"] == "ER-BOOKING" and rule["version"] == 1
    t.call(p+"rules/ER-BOOKING?version=2",status=404)
    t.post(p+"profiles/activate",body={"profile":"甲"},status=403)
    t.facts.update(platformSwitchForbidden=True,ruleVersion=1)
    v = t.post(p+"sessions",body={})
    path = p+"sessions/"+v["sessionId"]
    def ask(prompt,refs):
        nonlocal v
        closed()
        req = dict(text=prompt,version=v["version"],listVersion=v["listVersion"],
                   clientMessageId=key(),cardRefs=refs)
        r = t.client.request("stream","/api/"+path+"/runs",200,t.people["tenant"]["accessToken"],req)
        frames = [json.loads(line[6:]) for line in r.content.decode().splitlines() if line.startswith("data: ")]
        assert [f["seq"] for f in frames] == list(range(1,len(frames)+1))
        assert frames[-1]["type"] == "completed"
        v = frames[-1]["view"]
        assert v["lastRun"]["usage"]["calls"] == 0
        return v["messages"][-1]
    found = ask("杭州整租，月租不超过4200元，想要书桌，按月租从低到高排",[])
    assert v["lastRun"]["status"] == "partial" and "query_embedding" in v["lastRun"]["degraded"]
    unit = found["unitIds"][0]
    choose = ask("预约看房",[dict(unitId=unit,messageId=found["id"])])
    slot = (datetime.now(timezone(timedelta(hours=8)))+timedelta(days=2)).replace(
        hour=14,minute=15,second=0,microsecond=0).isoformat()
    view = t.post(path+"/drafts",body=dict(messageId=choose["id"],unitId=unit,slot=slot,version=v["version"]))
    card = view["draft"]
    check = p+"booking-operations/"+card["operationId"]
    dismiss = p+"booking-drafts/"+card["draftId"]+"/dismiss"
    assert t.call(check)["status"] == "WAITING"
    decision = {k:card[k] for k in ("confirmationToken","draftVersion")}
    t.post(dismiss,"creator",decision,404)
    t.post(dismiss,body=dict(decision,draftVersion=card["draftVersion"]+1),status=409)
    assert t.post(dismiss,body=decision)["draft"] is None
    assert t.call(path)["draft"] is None
    t.post(dismiss,body=decision,status=409)
    assert t.value("SELECT COUNT(*) FROM booking WHERE request_id=%s AND tenant_user_id=%s",card["requestId"],t.user("tenant")) == 0
    t.facts.update(authorized=False,explicitPartial=True,withdrawnDraft=True,createdBookings=0,simulated=False)


def fresh_tenant(t):
    t.people["history"] = t.people.pop("tenant")
    return t.synthetic("tenant")


def close_new_visit(t, bid):
    """Only release data belonging to the authenticated, newly registered test renter."""
    b = t.call("bookings/"+str(bid))
    assert b["tenantUserId"] == t.user("tenant") and b["ownerUserId"] == t.user("owner")
    if b["status"] in ("REQUESTED","ACCEPTED","PAID"):
        t.cancel(b)
    if b["status"] == "ARRIVED":
        for iid, in t.read("""SELECT id FROM lease_intent WHERE booking_id=%s AND tenant_user_id=%s
                               AND status IN ('DRAFT','DISPUTED')""",bid,t.user("tenant")):
            i = t.call("intents/"+str(iid))
            if i["status"] == "DRAFT":
                t.post(f"intents/{iid}/cancel",body=action(i))
            if i["status"] == "DISPUTED":
                t.post(f"admin/intents/{iid}/review","admin",dict(action(i),approve=False))
        if b["paymentStatus"] == "PAID":
            t.post(f"bookings/{bid}/not-renting",body=action(b))


def contracts(t):
    fresh_tenant(t)
    initial = t.independent_audit()["personal"]
    fixtures = []
    t.facts.update(visits=fixtures,advancedArrivalClock=True,initialEntries=initial["entries"])
    for unit,case in [(2,"cancel"),(3,"dispute"),(4,"contract")]:
        _, visit = t.book(unit=unit,offset=8+unit,attribution=False)
        bid = visit["id"]
        row = dict(case=case,booking=bid)
        fixtures.append(row)
        t.save()
        try:
            assert not visit["source"] and visit["ownerUserId"] == t.user("owner")
            arrived = t.arrive(t.pay(t.accept(visit)))
            assert arrived["paymentStatus"] == "PAID"
            if case != "contract":
                i = t.post(f"bookings/{bid}/intent","owner",action(arrived))
                iid = row["intent"] = i["id"]
                assert i["status"] == "DRAFT"
                t.post(f"intents/{iid}/cancel","creator",action(i),404)
                if case == "cancel":
                    closed = t.post(f"intents/{iid}/cancel",body=action(i))
                    assert closed["status"] == "CANCELLED"
                else:
                    contested = t.post(f"intents/{iid}/dispute",body=action(i))
                    assert contested["status"] == "DISPUTED"
                    t.post(f"intents/{iid}/cancel",body=action(contested),status=409)
                    closed = t.post(f"admin/intents/{iid}/review","admin",dict(action(contested),approve=False))
                    assert closed["status"] == "REJECTED"
                    row.update(dispute=True,cancelBlocked=True)
            else:
                contract = t.invite(arrived)
                cid = row["contract"] = contract["id"]
                iid = row["intent"] = contract["intentId"]
                t.post(f"contracts/{cid}/cancel","creator",action(contract),404)
                for _ in range(2):
                    cancelled = t.post(f"contracts/{cid}/cancel",body=action(contract))
                    assert cancelled["status"] == "CANCELLED"
                bills = t.read("SELECT status FROM rent_bill WHERE contract_id=%s",cid)
                assert len(bills) == 3 and all(r[0] == "CANCELLED" for r in bills)
                closed = t.call(f"intents/{iid}")
                assert closed["status"] == "CANCELLED"
                row.update(cancelledBills=len(bills),cancelIdempotent=True)
            row["intentStatus"] = closed["status"]
            b = t.call("bookings/"+str(bid))
            for _ in range(2):
                b = t.post(f"bookings/{bid}/not-renting",body=action(b))
                assert b["paymentStatus"] == "REFUNDED"
            movements = t.read("SELECT kind,amount_fen FROM deposit_transaction WHERE booking_id=%s ORDER BY id",bid)
            assert list(movements) == [("PAY",5000),("REFUND",5000)]
            assert not t.value("SELECT COUNT(*) FROM reward_claim WHERE booking_id=%s",bid)
            row.update(movements=movements,refundIdempotent=True,rewards=0)
            t.save()
        except Exception:
            runner.check()
            close_new_visit(t,bid)
            raise
    final = t.independent_audit()
    assert final["personal"]["entries"] == initial["entries"]+6
    assert final["personal"]["escrowFen"] == initial["escrowFen"]
    t.facts.update(entriesAdded=6,escrowDeltaFen=0,audit=final)

def arm(t, marker):
    assert marker in ("after-reserve","lost-post-reply")
    folder = t.drill.resolve(strict=True)
    assert folder == lab.LOCAL.resolve(strict=True)/t.env/"drill"
    signal = folder/marker
    seen = folder/(marker+".observed")
    assert not signal.exists()
    if seen.exists():
        assert seen.is_file() and seen.resolve(strict=True).parent == folder
        seen.rename(folder/(marker+"-previous-"+key()))
    with signal.open("x",encoding="ascii") as out:
        out.write(t.run)
    return signal,seen


def disarm(t, files):
    for path in files:
        if path.exists() and path.is_file() and path.resolve(strict=True).parent == t.drill.resolve(strict=True):
            assert path.read_text("ascii") == t.run
            path.rename(path.with_name(path.name+"-"+t.run))


def verify_retries(t, visit, before):
    bid = visit["id"]
    path = "admin/settlement-jobs"
    def outstanding(operation,state):
        items = t.call(path,"admin")
        assert sum(row["operation_id"] == operation and row["state"] == state for row in items) == 1
    def retry(operation,status,actor="admin"):
        return t.post(f"{path}/{operation}/retry",actor,status=status)

    op = t.value("SELECT operation_id FROM inventory_link WHERE kind='BOOK' AND subject=%s",bid)
    def synced():
        return t.value("""SELECT count(*) FROM inventory_link l JOIN trade_attempt a ON a.operation_id=l.operation_id
                   WHERE a.state='DONE' AND l.operation_id=%s AND l.subject=%s AND l.revision=l.applied""",op,bid)
    until(synced)
    t.facts.update(inventoryOperation=op,receiptSimulation=True)
    t.save()
    # Simulate lost local receipts only on this visit. The property decision is never rewritten.
    for state in ("INVENTORY","CONFIRM"):
        changed = t.alter("""UPDATE inventory_link l JOIN trade_attempt a ON l.operation_id=a.operation_id
            SET l.applied=l.revision-1,l.retry_at=NOW(3)+INTERVAL 1 MINUTE,a.state=%s
            WHERE l.operation_id=%s AND l.subject=%s AND l.kind='BOOK' AND l.revision=l.applied
            AND l.revision>0 AND a.state='DONE' AND a.target_id=%s""",
            "DONE" if state == "INVENTORY" else state,op,bid,bid)
        assert changed in (1,2)
        try:
            outstanding(op,state)
            retry(op,403,"tenant")
            assert not synced()
            retry(op,200)
            assert synced()
            retry(op,404)
            t.facts[state] = "DONE"
        finally:
            runner.check()
            if not synced():
                t.alter("UPDATE inventory_link SET retry_at=NOW(3) WHERE operation_id=%s AND subject=%s",op,bid)
    t.save()
    fee = visit["source"]["arrivalFen"]
    assert fee > 0
    files = arm(t,"after-reserve")
    with ThreadPoolExecutor(1) as pool:
        pending = pool.submit(t.post,f"bookings/{bid}/accept","owner",action(visit),(500,502,503,504))
        try:
            until(files[1].exists,12)
            prep = t.value("SELECT operation_id FROM trade_attempt WHERE scope_key=%s AND state='PREPARE'","ACCEPT:"+str(bid))
            t.facts.update(acceptOperation=prep,holdFen=fee)
            t.save()
            assert t.held() == (before[0]-fee,before[1]+fee)
            assert t.sql("property","SELECT phase FROM unit_decision WHERE operation_id=%s",prep) == (("HELD",),)
            outstanding(prep,"PREPARE")
            retry(prep,409)
            assert t.value("SELECT state FROM trade_attempt WHERE operation_id=%s",prep) == "PREPARE"
            t.facts["liveRejected"] = True
            # Advance this test attempt only. The original writer is waiting in the demo fault hook.
            assert t.alter("""UPDATE trade_attempt SET next_at=NOW(3)-INTERVAL 1 SECOND WHERE operation_id=%s
                           AND scope_key=%s AND state='PREPARE'""",prep,"ACCEPT:"+str(bid)) == 1
            outcome = retry(prep,(200,404))
            t.facts.update(advancedAttemptClock=True,expiredRetryStatus=outcome or 200)
            until(lambda:t.value("SELECT state FROM trade_attempt WHERE operation_id=%s",prep) == "VOID",8)
            retry(prep,404)
        finally:
            runner.check()
            disarm(t,files)
        t.facts["interruptedAccept"] = pending.result()
    assert t.sql("property","SELECT phase FROM unit_decision WHERE operation_id=%s",prep) == (("RELEASED",),)
    assert t.held() == before and t.call(f"bookings/{bid}")["status"] == "REQUESTED"
    t.facts.update(voided=True,propertyReleased=True,compensated=True)
    accepted = t.accept(visit)
    rid = accepted["arrivalReservationId"]
    assert rid and t.held() == (before[0]-fee,before[1]+fee)
    job = "RELEASE_"+str(rid)
    t.facts.update(releaseJob=job)
    t.save()
    files = arm(t,"lost-post-reply")
    try:
        assert t.cancel(accepted)["status"] == "CANCELLED"
        until(files[1].exists,10)
        until(lambda:t.alter("""UPDATE funds_job SET next_at=NOW(3)+INTERVAL 30 SECOND
               WHERE operation_id=%s AND state='PENDING' AND tries>=1""",job) == 1,5)
        assert t.held() == before
        outstanding(job,"PENDING")
        retry(job,200)
        retry(job,404)
        assert t.value("SELECT state FROM funds_job WHERE operation_id=%s",job) == "DONE"
    finally:
        runner.check()
        disarm(t,files)
        t.alter("UPDATE funds_job SET next_at=NOW(3) WHERE operation_id=%s AND state='PENDING'",job)
    assert t.held() == before
    amount,hold,release = t.sql("wallet","""SELECT w.amount_fen,w.reserve_transaction_id,w.release_transaction_id
        FROM wallet_reservation w JOIN wallet_account a ON a.id=w.account_id
        WHERE w.id=%s AND w.status='RELEASED' AND a.owner_user_id=%s""",rid,t.user("owner"))[0]
    assert amount == fee
    lines = t.sql("wallet","""SELECT t.id,t.kind,COUNT(*),SUM(e.delta_fen) FROM wallet_transaction t
        JOIN wallet_entry e ON t.id=e.transaction_id WHERE t.id IN (%s,%s) GROUP BY t.id ORDER BY t.id""",hold,release)
    assert lines == ((hold,"RESERVE",2,0),(release,"RELEASE",2,0))
    assert t.value("""SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=%s
                         AND action='ACCEPT'""",bid) == 1
    assert t.reconcile()
    t.facts.update(lostReplyRecovered=True,acceptEvents=1,releasePairs=1,postingNetFen=0,
                   ownerDeltaFen=[0,0],audit=t.independent_audit())
    assert not t.call(path,"admin")


def retries(t):
    fresh_tenant(t)
    t.independent_audit()
    before = t.held()
    _,visit = t.book(unit=1,offset=12,attribution=True)
    t.facts["booking"] = visit["id"]
    t.save()
    try:
        verify_retries(t,visit,before)
    except Exception:
        runner.check()
        close_new_visit(t,visit["id"])
        raise

def main():
    options = {k:globals()[k] for k in ("details","community","assistant","contracts","retries")
               if k in globals()}
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("env",choices=["dev","test"])
    parser.add_argument("mode",choices=sorted(options))
    args = parser.parse_args()
    with deploy.operation_lock():
        preflight(args.env)
        trial = Trial(args.env,args.mode)
        try:
            trial.run_check(options[args.mode])
        except Exception as exc:
            tb = exc.__traceback__
            lines = []
            while tb:
                if Path(tb.tb_frame.f_code.co_filename).name in {Path(__file__).name,"trade_test.py"}:
                    lines.append(tb.tb_lineno)
                tb = tb.tb_next
            print("FAIL",type(exc).__name__,"lines",lines,trial.report.get("last",{}))
            sys.exit(1)


if __name__ == "__main__":
    main()
