"""Browser checkpoints for the four-party journey, confined to ms_test_*.
Only new run-specific user IDs are accepted. Database checks use one service at
a time. No access tokens, addresses or identity documents enter evidence.
"""
import json
import re
import subprocess
import sys
import time
import traceback
import uuid
from collections import Counter
from pathlib import Path

import lab, runner
from checkpoint import EVIDENCE
from verify_social import wait_for
from PIL import Image

ORDER = ('admin','identity','published','accepted','paid','arrived','draft','review',
         'disputed','settle','complete','reversed')
OUT = EVIDENCE.parent / '06' / 'roles'


def rows(service, sql, *args, change=False):
    runner.check()
    assert service in lab.SERVICES
    with lab.connect('ms_test_'+service, autocommit=change) as conn, conn.cursor() as cur:
        cur.execute(sql, args)
        return cur.rowcount if change else cur.fetchall()


def one(service, sql, *args):
    found=rows(service,sql,*args)
    assert len(found)==1,(service,sql.split()[1],len(found))
    return found[0]


def value(service, sql, *args):
    return one(service,sql,*args)[0]


class Checkpoints:
    def __init__(self,name):
        self.run=str(uuid.UUID(name))
        self.unique=self.run.replace('-','')[:12]
        self.report=dict(run=self.run, environment='test', checks=[], passed=False)
        self.now={}
        self.facts={}
        self.grant=None
        self.path=OUT/self.run/'database.json'
        self.fees=value('wallet',"SELECT available_fen FROM wallet_account WHERE account_type='PLATFORM_FEE'")
        self.min_id=value('user','SELECT MAX(id) FROM app_user')

    def verify(self,stage,facts):
        assert ORDER[len(self.report['checks'])]==stage
        assert all(type(x)==int and x>0 for x in facts.values())
        assert not any(self.facts[k]!=facts.get(k) for k in self.facts)
        self.facts=facts
        self.report['facts']=facts
        for role in ('admin','owner','creator','tenant'):
            if role not in facts:continue
            who=facts[role]
            assert who>self.min_id
            assert value('user','SELECT COUNT(*) FROM app_user WHERE id=%s AND username=%s AND enabled',
                         who,role+'_'+self.unique)==1
        self.now=dict(stage=stage)
        getattr(self,'at_'+stage)()
        self.report['checks'].append(self.now)
        lab.write_json(self.path,self.report)
        print('COMMITTED',stage,flush=True)

    def at_admin(self):
        uid=self.facts['admin']
        assert rows('user','SELECT role FROM user_role WHERE user_id=%s',uid)==(('TENANT',),)
        assert rows('user',"""INSERT INTO user_role(user_id,role)
                  SELECT id,'ADMIN' FROM app_user WHERE id=%s AND username=%s""",
                  uid,'admin_'+self.unique,change=True)==1
        self.grant=uid
        self.now.update(isolatedGrant=True)

    def close(self):
        if self.grant:
            runner.check()
            assert rows('user',"""DELETE FROM user_role WHERE user_id=%s AND role='ADMIN'
                      AND EXISTS(SELECT 1 FROM app_user WHERE id=%s AND username=%s)""",
                      self.grant,self.grant,'admin_'+self.unique,change=True)==1
            self.report['temporaryGrantRemoved']=True
        lab.write_json(self.path,self.report)

    def at_identity(self):
        f=self.facts
        assert value('user',"""SELECT COUNT(*) FROM owner_application a JOIN owner_housing_application h
            ON h.identity_application_id=a.id AND h.applicant_user_id=a.applicant_user_id
            WHERE a.id=%s AND h.id=%s AND a.applicant_user_id=%s AND a.reviewer_user_id=%s
            AND a.status='APPROVED' AND h.status='PENDING'""",f['identity'],f['housing'],f['owner'],f['admin'])==1
        assert not value('user',"SELECT COUNT(*) FROM user_role WHERE user_id=%s AND role='OWNER'",f['owner'])
        self.now.update(identity='APPROVED',housing='PENDING',ownerPrivilege=False)

    def at_published(self):
        f=self.facts
        assert value('user',"""SELECT COUNT(*) FROM owner_housing_application h JOIN user_role u
            ON u.user_id=h.applicant_user_id AND u.role='OWNER'
            WHERE h.id=%s AND h.applicant_user_id=%s AND h.reviewer_user_id=%s
            AND h.status='APPROVED' AND h.rental_property_id=%s""",f['housing'],f['owner'],f['admin'],f['property'])==1
        assert value('property',"""SELECT COUNT(*) FROM rental_property p JOIN housing_link h
            ON h.property_id=p.id AND h.confirmed JOIN review_event e ON e.subject_type='PROPERTY'
            AND e.subject_id=p.id AND e.revision_number=p.revision_number
            WHERE p.id=%s AND h.housing_id=%s AND p.owner_user_id=%s AND p.status='APPROVED'
            AND p.published AND e.reviewer_user_id=%s AND e.decision='APPROVED'""",
            f['property'],f['housing'],f['owner'],f['admin'])==1
        self.now.update(housing='APPROVED',property='APPROVED',sameOwner=True,published=True)

    def balances(self,available,frozen):
        f=self.facts
        assert one('wallet',"SELECT available_fen,frozen_fen FROM wallet_account WHERE owner_user_id=%s",
                   f['owner'])==(available,frozen)
        self.now['owner']={'available':available,'frozen':frozen}

    def count(self,table):
        assert table in ('deposit_transaction','reward_claim')
        return value('trade',f'SELECT COUNT(*) FROM {table} WHERE booking_id=%s',self.facts['booking'])

    def at_accepted(self):
        f=self.facts
        people=tuple(f[k] for k in ('tenant','owner','creator','admin'))
        assert len(set(people))==4
        assert value('user',"SELECT COUNT(*) FROM user_role WHERE role='ADMIN' AND user_id IN (%s,%s,%s,%s)",*people)==1
        assert value('user',"""SELECT COUNT(*) FROM creator_application WHERE applicant_user_id=%s
               AND status='APPROVED' AND reviewer_user_id=%s""",f['creator'],f['admin'])==1
        assert value('trade',"""SELECT COUNT(*) FROM booking WHERE id=%s AND status='ACCEPTED'
               AND unit_id=%s AND owner_user_id=%s AND tenant_user_id=%s AND property_id=%s
               AND source_json->>'$.postId'=%s AND source_json->>'$.cooperationId'=%s""",
               f['booking'],f['unit'],f['owner'],f['tenant'],f['property'],f['post'],f['cooperation'])==1
        assert value('promotion',"""SELECT COUNT(*) FROM cooperation c JOIN community_post p ON p.cooperation_id=c.id
            AND p.author_user_id=c.creator_user_id JOIN promotion_touch t ON t.cooperation_id=c.id
            AND t.post_id=p.id AND t.unit_id=c.unit_id WHERE c.id=%s AND p.id=%s AND t.tenant_user_id=%s
            AND c.unit_id=%s AND c.owner_user_id=%s AND c.creator_user_id=%s AND c.status='ACTIVE'
            AND p.status='PUBLIC' AND c.arrival_fen=2000 AND c.deal_fen=100000""",
            f['cooperation'],f['post'],f['tenant'],f['unit'],f['owner'],f['creator'])==1
        assert self.count('deposit_transaction')==self.count('reward_claim')==0
        self.balances(148000,2000)
        self.now.update(verifiedTouch=True,parties=4,rewards=0,deposits=0)

    def at_paid(self):
        f=self.facts
        assert value('trade',"""SELECT COUNT(*) FROM booking_payment p JOIN deposit_transaction t ON t.booking_id=p.booking_id
            WHERE p.booking_id=%s AND p.status='PAID' AND p.amount_fen=5000 AND t.kind='PAY' AND t.amount_fen=5000""",f['booking'])==1
        assert self.count('reward_claim')==0
        assert rows('trade',"""UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=%s
            AND tenant_user_id=%s AND status='PAID' AND starts_at>UTC_TIMESTAMP(3)""",f['booking'],f['tenant'],change=True)==1
        self.now.update(paid=5000,simulatedArrivalWindow=True,rewards=0)

    def at_arrived(self):
        assert value('trade',"""SELECT COUNT(*) FROM booking b JOIN reward_claim r ON r.booking_id=b.id
            WHERE b.id=%s AND b.status='ARRIVED' AND b.arrived_at IS NOT NULL AND r.kind='ARRIVAL_REWARD'
            AND r.status='WAITING' AND r.gross_fen=2000 AND r.fee_fen=12 AND r.net_fen=1988""",self.facts['booking'])==1
        assert self.count('reward_claim')==1
        self.balances(148000,2000)
        self.now.update(arrival=[2000,12,1988],rewards=1)

    def at_draft(self):
        f=self.facts
        rid=value('trade',"""SELECT i.deal_reservation_id FROM lease_intent i JOIN booking b ON i.booking_id=b.id
            WHERE i.id=%s AND b.id=%s AND i.status='DRAFT' AND i.unit_id=b.unit_id AND i.owner_user_id=b.owner_user_id
            AND i.tenant_user_id=b.tenant_user_id AND i.source_json=b.source_json AND NOT i.owner_confirmed
            AND NOT i.tenant_confirmed AND i.deadline BETWEEN UTC_TIMESTAMP(3)+INTERVAL 1435 MINUTE
            AND UTC_TIMESTAMP(3)+INTERVAL 1445 MINUTE""",f['intent'],f['booking'])
        assert one('wallet',"SELECT purpose,amount_fen,status FROM wallet_reservation WHERE id=%s",rid)==('DEAL_REWARD',100000,'RESERVED')
        self.balances(48000,102000)
        self.now.update(dealReservation=rid,sourcePreserved=True,hours=24)

    def at_review(self):
        f=self.facts
        owner,tenant=one('trade',"""SELECT owner_evidence_json->>'$[0]',tenant_evidence_json->>'$[0]'
            FROM lease_intent WHERE id=%s AND booking_id=%s AND owner_confirmed AND tenant_confirmed AND status='REVIEW'""",
            f['intent'],f['booking'])
        assert int(owner)!=int(tenant)
        def proof(fid,who):
            return value('user',"""SELECT sha256 FROM file_object WHERE id=%s AND uploader_user_id=%s
                AND visibility='PRIVATE' AND purpose='LEASE_EVIDENCE'""",int(fid),f[who])
        assert proof(owner,'owner')!=proof(tenant,'tenant')
        assert value('trade',"SELECT COUNT(*) FROM reward_claim WHERE booking_id=%s AND kind='DEAL_REWARD'",f['booking'])==0
        assert value('trade',"SELECT status FROM booking_payment WHERE booking_id=%s",f['booking'])=='PAID'
        self.balances(48000,102000)
        self.now.update(distinctPrivateProofs=2,paid=True,dealRewards=0)

    def at_disputed(self):
        bid=self.facts['booking']
        assert value('trade',"""SELECT COUNT(*) FROM reward_claim r JOIN booking b ON r.booking_id=b.id
            JOIN operation_event e ON e.subject_type='REWARD' AND e.subject_id=r.id
            WHERE b.id=%s AND r.kind='ARRIVAL_REWARD' AND r.status='DISPUTED' AND b.status='ARRIVED'
            AND e.action='DISPUTE' AND e.actor_user_id=b.tenant_user_id""",bid)==1
        assert value('trade',"SELECT status FROM reward_claim WHERE booking_id=%s AND kind='DEAL_REWARD'",bid)=='WAITING'
        assert one('trade',"SELECT status,amount_fen FROM booking_payment WHERE booking_id=%s",bid)==('RENT_CREDIT',5000)
        self.balances(48000,102000)
        self.now.update(disputed='ARRIVAL_REWARD',unaffected='DEAL_REWARD',rentCredit=5000)

    def deadline(self,rid,*,due):
        """An earlier message clock must not release money. Then advance just this test row."""
        runner.check()
        bid=self.facts['booking']
        with lab.connect('ms_test_trade') as conn,conn.cursor() as cur:
            cur.execute("""SELECT CAST(UNIX_TIMESTAMP(UTC_TIMESTAMP(3))*1000 AS SIGNED) FROM reward_claim
                WHERE id=%s AND booking_id=%s AND status='WAITING' FOR UPDATE""",(rid,bid))
            stamp=cur.fetchone()[0]-(1000 if due else 180000)
            event=f'REWARD_DUE:{rid}:{stamp}'
            trace=str(uuid.uuid4())
            if due:
                cur.execute("UPDATE reward_claim SET eligible_at=FROM_UNIXTIME(%s/1000) WHERE id=%s AND booking_id=%s AND status='WAITING'",(stamp,rid,bid))
                assert cur.rowcount==1
            cur.execute("""INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,
                aggregate_id,payload_json,delivery_channel,deliver_at)
                VALUES(%s,'REWARD_DUE',2,'REWARD_CLAIM',%s,JSON_OBJECT('expectedAtMillis',%s),'WORKFLOW',FROM_UNIXTIME(%s/1000))""",
                (event,rid,stamp,stamp))
            cur.execute('INSERT INTO fact_trace VALUES(%s,%s)',(event,trace))
            conn.commit()
        answer=dict(id=rid,request=trace,event=event,advanceTestClock=due)
        wait_for(lambda:value('trade',"SELECT COUNT(*) FROM event_receipt WHERE event_id=%s AND source='trade'",event)==1,35)
        if due:
            wait_for(lambda:value('trade',"SELECT status FROM reward_claim WHERE id=%s",rid)=='SETTLED',45)
            assert rows('trade',"""UPDATE domain_event_outbox SET status='PENDING',sent_at=NULL
                WHERE event_id=%s AND aggregate_id=%s AND status='SENT'""",event,rid,change=True)==1
            wait_for(lambda:value('trade',"SELECT status FROM domain_event_outbox WHERE event_id=%s",event)=='SENT',35)
            answer['republished']=True
        else:
            assert value('trade',"SELECT COUNT(*) FROM funds_job WHERE reward_id=%s",rid)==0
            assert value('trade',"SELECT status FROM reward_claim WHERE id=%s",rid)=='WAITING'
        self.now.setdefault('messages',[]).append(answer)

    def at_settle(self):
        f=self.facts
        bid=f['booking']
        assert value('trade',"""SELECT COUNT(*) FROM operation_event e JOIN reward_claim r ON e.subject_id=r.id
            WHERE e.subject_type='REWARD' AND e.action='APPROVE' AND r.kind='ARRIVAL_REWARD'
            AND r.booking_id=%s AND e.actor_user_id=%s""",bid,f['admin'])==1
        assert value('trade',"""SELECT COUNT(*) FROM lease_intent i JOIN reward_claim r ON r.intent_id=i.id AND r.booking_id=i.booking_id
            WHERE i.id=%s AND i.status='ACTIVE' AND r.kind='DEAL_REWARD' AND r.gross_fen=100000
            AND r.fee_fen=600 AND r.net_fen=99400""",f['intent'])==1
        assert one('trade',"SELECT status,amount_fen FROM booking_payment WHERE booking_id=%s",bid)==('RENT_CREDIT',5000)
        ids=[row[0] for row in rows('trade',"""SELECT id FROM reward_claim WHERE booking_id=%s AND status='WAITING'
                 AND eligible_at BETWEEN UTC_TIMESTAMP(3)+INTERVAL 2875 MINUTE AND UTC_TIMESTAMP(3)+INTERVAL 2885 MINUTE
                 ORDER BY id""",bid)]
        assert len(ids)==2
        for rid in ids:self.deadline(rid,due=False)
        self.balances(48000,102000)
        self.now['before']=self.now['owner']
        self.now['graceHours']=48
        for rid in ids:self.deadline(rid,due=True)
        self.at_complete()

    def at_complete(self):
        f=self.facts
        self.balances(48000,0)
        bid=f['booking']
        rewards=rows('trade',"""SELECT id,reservation_id,gross_fen FROM reward_claim
            WHERE booking_id=%s AND creator_user_id=%s AND status='SETTLED'""",bid,f['creator'])
        assert len(rewards)==2
        for rid,res,gross in rewards:
            assert one('wallet',"SELECT status,amount_fen FROM wallet_reservation WHERE id=%s",res)==('SETTLED',gross)
            assert value('trade',"""SELECT COUNT(*) FROM operation_event WHERE subject_type='REWARD'
                AND subject_id=%s AND action='SETTLE' AND actor_kind='SYSTEM'""",rid)==1
        assert one('wallet',"SELECT available_fen,frozen_fen FROM wallet_account WHERE owner_user_id=%s",f['creator'])==(101388,0)
        fees=value('wallet',"SELECT available_fen FROM wallet_account WHERE account_type='PLATFORM_FEE'")-self.fees
        assert fees==612
        assert value('wallet',"SELECT SUM(available_fen+frozen_fen) FROM wallet_account")==0
        deposits=rows('trade',"""SELECT t.kind FROM deposit_transaction t JOIN deposit_entry e ON t.id=e.transaction_id
            WHERE t.booking_id=%s AND t.amount_fen=5000 AND t.amount_fen=e.amount_fen AND t.kind=e.kind ORDER BY t.id""",bid)
        assert deposits==(('PAY',),('RENT_CREDIT',))
        entries=rows('wallet',"""SELECT DISTINCT t.id,t.kind FROM wallet_transaction t JOIN wallet_entry e ON t.id=e.transaction_id
            JOIN wallet_account a ON a.id=e.account_id WHERE a.owner_user_id IN (%s,%s)""",f['owner'],f['creator'])
        kinds=Counter(kind for _,kind in entries)
        assert kinds==Counter(SIMULATED_TOP_UP=2,RESERVE=2,REWARD_NET=2,REWARD_FEE=2)
        assert value('wallet',"""SELECT COUNT(*) FROM (SELECT t.id FROM wallet_transaction t
            LEFT JOIN wallet_entry e ON t.id=e.transaction_id GROUP BY t.id
            HAVING COUNT(e.id)<2 OR SUM(e.delta_fen)<>0) unbalanced""")==0
        self.now.update(rewards=[r[0] for r in rewards],creatorNet=101388,fees=fees,deposit=deposits,
            kinds=kinds,unbalanced=0,walletTotal=0,transactions=[e[0] for e in entries])

    def at_reversed(self):
        f=self.facts
        self.balances(148000,0)
        assert one('wallet',"SELECT available_fen,frozen_fen FROM wallet_account WHERE owner_user_id=%s",f['creator'])==(1988,0)
        fees=value('wallet',"SELECT available_fen FROM wallet_account WHERE account_type='PLATFORM_FEE'")-self.fees
        assert fees==12
        rid=f['reward']
        assert value('trade',"""SELECT COUNT(*) FROM support_case c JOIN reward_reversal v ON v.reward_id=c.subject_id
            JOIN reward_claim r ON r.id=v.reward_id AND r.status='SETTLED' AND r.kind='DEAL_REWARD'
            WHERE c.id=%s AND c.subject_type='REWARD' AND c.subject_id=%s AND c.reporter_user_id=%s AND c.status='CLOSED'
            AND c.reviewer_user_id=%s AND v.reviewer_user_id=c.reviewer_user_id AND r.booking_id=%s""",
            f['appeal'],rid,f['tenant'],f['admin'],f['booking'])==1
        assert value('trade',"""SELECT COUNT(*) FROM reward_claim r LEFT JOIN reward_reversal v ON r.id=v.reward_id
            WHERE r.booking_id=%s AND kind='ARRIVAL_REWARD' AND r.status='SETTLED' AND v.reward_id IS NULL""",f['booking'])==1
        keys=[f'{prefix}_{rid}_{part}' for prefix in ('REWARD','REVERSE') for part in ('NET','FEE')]
        tx=rows('wallet',"""SELECT t.id,t.operation_key,t.kind,COUNT(e.id),SUM(e.delta_fen),MAX(e.delta_fen)
              FROM wallet_transaction t JOIN wallet_entry e ON e.transaction_id=t.id
              WHERE t.operation_key IN (%s,%s,%s,%s) GROUP BY t.id ORDER BY t.id""",*keys)
        assert len(tx)==4 and {r[1] for r in tx}==set(keys)
        assert all(n==2 and net==0 and gross==(99400 if k.endswith('_NET') else 600)
                   and kind==('REVERSAL' if k.startswith('REVERSE_') else 'REWARD_'+k.split('_')[-1])
                   for _,k,kind,n,net,gross in tx)
        before=self.report['checks'][-1]['transactions']
        assert all((rid in before)==(kind!='REVERSAL') for rid,_,kind,*_ in tx)
        lines=rows('trade',"""SELECT p.user_id,p.ref_key,p.original_key,p.amount_fen,o.amount_fen
            FROM personal_entry p JOIN personal_entry o ON p.user_id=o.user_id AND o.ref_key=p.original_key
            WHERE p.origin='WALLET' AND p.kind='REVERSAL' AND o.origin='WALLET' AND p.original_key IN (%s,%s)""",*keys[:2])
        assert len(lines)==3 and all(r[1] in keys[2:] and r[3]==-r[4] for r in lines)
        assert sum(l[3] for l in lines if l[0]==f['owner'])==100000
        assert sum(l[3] for l in lines if l[0]==f['creator'])==-99400
        assert value('wallet',"SELECT SUM(available_fen+frozen_fen) FROM wallet_account")==0
        assert value('trade',"SELECT status FROM lease_intent WHERE id=%s",f['intent'])=='ACTIVE'
        assert value('trade',"SELECT status FROM booking_payment WHERE booking_id=%s",f['booking'])=='RENT_CREDIT'
        self.now.update(creatorNet=1988,fees=fees,unbalanced=0,walletTotal=0,pairedLines=len(lines),
            originalAndReversal=[r[0] for r in tx],arrivalUnchanged=True,leaseAndCreditUnchanged=True)

def run():
    runner.check()
    if not __debug__:raise RuntimeError('Enable safety checks')
    for name in (*runner.JAVA,'mailbox','agent','web','admin'):
        assert runner.owned(runner.path('test',name)) and runner.ready('test',name), name
    env=runner.clean_env()
    env['ENJOY_CROSS_ROLE_MODE']='micro'
    fixtures=lab.LOCAL/'test'/'browser'/str(uuid.uuid4())
    fixtures.mkdir(parents=True)
    for i,name in enumerate(('portrait','emblem','deed','home','owner-proof','tenant-proof')):
        Image.new('RGB',(128+i,96),(76,120+9*i,168)).save(fixtures/(name+'.png'))
    actor=None
    with subprocess.Popen(['node','frontend-user/e2e/cross-role-browser-live.mjs','24200'],cwd=lab.ROOT,
            env=env,encoding='utf8',stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
            creationflags=subprocess.CREATE_NO_WINDOW) as proc:
        try:
            print(json.dumps(dict(fixtures=str(fixtures))),file=proc.stdin,flush=True)
            facts={}
            for line in proc.stdout:
                runner.check()
                line=line.strip()
                if not line.startswith('CROSS_ROLE '):continue
                if line.startswith('CROSS_ROLE IDS '):
                    facts=json.loads(line.removeprefix('CROSS_ROLE IDS '))
                    continue
                print(line[:400],flush=True)
                if line.startswith('CROSS_ROLE RUN '):
                    assert not actor
                    actor=Checkpoints(line.removeprefix('CROSS_ROLE RUN '))
                if line.startswith('CROSS_ROLE CHECK '):
                    step=line.removeprefix('CROSS_ROLE CHECK ')
                    actor.verify(step,facts)
                    print(step,file=proc.stdin,flush=True)
            assert proc.wait(timeout=12)==0
            assert [item['stage'] for item in actor.report['checks']]==list(ORDER)
            actor.report['passed']=True
        finally:
            if proc.poll() is None:
                proc.stdin.close()
                try:proc.wait(timeout=8)
                except subprocess.TimeoutExpired:proc.terminate()
            if actor:actor.close()


if __name__=='__main__':
    try:run()
    except Exception as exc:
        print('FAILED',type(exc).__name__,[(Path(x.filename).name,x.lineno) for x in traceback.extract_tb(exc.__traceback__)][-9:])
        sys.exit(1)
