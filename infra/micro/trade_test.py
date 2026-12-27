"""Helpers for local-only exercises. Test reports contain generated IDs and aggregates only."""
import lab,runner,checkpoint,uuid,time,json
from verify_identity import Client
from verify_social import wait_for
from datetime import datetime,timezone,timedelta
from concurrent.futures import ThreadPoolExecutor

def instant(**offset):
    return (datetime.now(timezone.utc)+timedelta(**offset)).isoformat(timespec='milliseconds')
def action(item,reason='隔离样本核验，确认本次操作'):
    return dict(version=item['version'],reason=reason)
def key():return str(uuid.uuid4())

class TestLab:
    def __init__(self,env):
        self.env=env
        self.client=Client(env)
        self.people={role:self.client.login('demo_'+role) for role in ['tenant','owner','admin','creator']}
        self.drill=lab.LOCAL/env/'drill'
        self.out=checkpoint.EVIDENCE.parent/'04'
        self.out.mkdir(exist_ok=True)
    def sql(self,domain,query,*args,write=False):
        runner.check()
        if domain not in lab.SERVICES:raise ValueError()
        with lab.connect('ms_'+self.env+'_'+domain,autocommit=write) as d,d.cursor() as cur:
            cur.execute(query,args)
            return cur.rowcount if write else cur.fetchall()
    def read(self,q,*args):return self.sql('trade',q,*args)
    def value(self,q,*args):return self.read(q,*args)[0][0]
    def alter(self,q,*args):return self.sql('trade',q,*args,write=True)
    def user(self,r):return self.people[r]['user']['id']
    def call(self,route,role='tenant',body=None,method=None,status=200,label=None):
        token=None if role is None else self.people[role]['accessToken']
        answer=self.client.request(label or route.split('?')[0],'/api/'+route,None,token,body,method=method)
        if answer.status_code not in ((status,) if type(status)==int else status):
            msg=''
            if 'json' in answer.headers.get('content-type',''):
                msg=str(answer.json().get('message',''))[:90]
                if not all(x not in msg for x in ['SQL','token','jdbc:','Exception','password','@']):msg='[omitted]'
            raise AssertionError((route,status,answer.status_code,msg))
        if answer.status_code>=400:return answer.status_code
        return answer.json().get('data')
    def store(self,case,**summary):
        lab.write_json(self.out/(case+'-'+self.env+'.json'),dict(steps=self.client.out,**summary))
        for user in self.people.values():self.client.logout(user['refreshToken'])
    def post(self,path,role='tenant',body=None,status=200):
        return self.call(path,role,body,'POST',status)
    def select(self,unit):
        rows=self.call('rent-assistant/units/check',body=[unit])
        return rows[0]['unit']
    def book(self,unit=1,offset=6,attribution=True):
        home=self.select(unit)
        if attribution:
            assert self.post(f'posts/{unit}/touch')
        data={k:home[k] for k in ('propertyId','unitId','revision','monthlyRentFen')}
        data.update(startsAt=instant(hours=offset),requestId=key())
        current=self.post('bookings',body=data)
        assert current['status']=='REQUESTED' and current['address']==None
        if attribution:assert current['source'] and current['source']['postId']==unit
        return data,current
    def accept(self,b):
        return self.post('bookings/%s/accept'%b['id'],'owner',action(b))
    def pay(self,b):
        return self.post('demo/bookings/%s/pay'%b['id'])
    def cancel(self,b,role='tenant'):
        return self.post('bookings/%s/cancel'%b['id'],role,action(b))
    def arrive(self,b):
        assert b['status']=='PAID'
        # Advance the clock of the single generated fixture to the original check-in window.
        assert self.alter("UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=%s AND status='PAID' AND tenant_user_id=%s",b['id'],self.user('tenant'))==1
        code=self.post('bookings/%s/arrival-code'%b['id'])
        result=self.post('bookings/%s/verify'%b['id'],'owner',dict(version=b['version'],code=code['code']))
        assert result['status']=='ARRIVED'
        return result
    def invite(self,b,amount=300000):
        body=dict(version=b['version'],startDate=instant(days=2)[:10],termMonths=3,paymentCycleMonths=1,monthlyRentFen=amount)
        return self.post('bookings/%s/contracts'%b['id'],'owner',body)
    def sign(self,contract):
        return self.post('contracts/%s/sign'%contract['id'],'tenant',dict(version=contract['version'],bodySha256=contract['bodySha256']))
    def topup(self,n=1):
        for _ in range(n):self.post('demo/wallet/top-ups','owner',dict(requestId=key(),packageCode='LARGE'))
    def wallet(self):
        return self.call('wallet','owner')
    def reconcile(self):
        r=self.call('admin/wallet/reconciliation/%s'%self.user('owner'),'admin')
        assert r['consistent'] and r['globalAccountNetFen']==0
        return True
