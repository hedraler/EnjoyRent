"""Isolated simulated ledger drill. Never issues live payments or writes credentials."""
import sys,uuid,time,json,base64
from concurrent.futures import ThreadPoolExecutor
from cryptography.hazmat.primitives import hashes,serialization
from cryptography.hazmat.primitives.asymmetric import padding
import lab,runner
from verify_identity import Client

def b64(value):
    if not isinstance(value,bytes):value=json.dumps(value,separators=(',',':')).encode('ascii')
    return base64.urlsafe_b64encode(value).rstrip(b'=')
def internal(c,target,route,body,status=200,source='trade'):
    if c.env not in ('dev','test') or source not in lab.SERVICES or target not in lab.SERVICES:raise ValueError()
    if not route.startswith('/internal/'):raise ValueError()
    base='erms/'+c.env+'/'
    key=serialization.load_pem_private_key((lab.LOCAL/c.env/'delegation'/source/'jwt-private.pem').read_bytes(),None)
    now=int(time.time())
    content=b64(dict(alg='RS256',kid=source))+b'.'+b64(dict(sub='0',iss=base+source,aud=base+target,jti=str(uuid.uuid4()),
        iat=now,exp=now+15,token_use='delegate',scope='POST '+route,requestId=uuid.uuid4().hex,sid='',roles=[],username='',ip='local'))
    proof=content+b'.'+b64(key.sign(content,padding.PKCS1v15(),hashes.SHA256()))
    return c.request(target+route,route,status,headers={'X-Er-Delegation':proof.decode()},body=body,endpoint=runner.url(c.env,target))
def verify(env):
    c=Client(env)
    owner,creator,admin,tenant=[c.login('demo_'+n) for n in ('owner','creator','admin','tenant')]
    o,cr=owner['user']['id'],creator['user']['id']
    token=owner['accessToken']
    up={'packageCode':'SMALL','requestId':str(uuid.uuid4())}
    url='/api/demo/wallet/top-ups'
    def balance():
        row=c.request('summary','/api/wallet',token=token).json()['data']
        return (row['availableFen'],row['frozenFen'])
    start=balance()
    c.request('forbiddenTopUp',url,403,tenant['accessToken'],up)
    with ThreadPoolExecutor(5) as pool:
        results=list(pool.map(lambda i:c.request('topUp',url,200,token,up).json()['data']['id'],range(5)))
    assert len(set(results))==1
    c.request('conflictingTopUp',url,409,token,dict(up,packageCode='LARGE'))
    assert balance()==(start[0]+10000,start[1])
    cmd=dict(key='DRILL_'+uuid.uuid4().hex,action='RESERVE',owner=o,creator=0,reservation=0,purpose='ARRIVAL_REWARD',amount=3000,fee=0)
    def rpc(what='execute',req=cmd,status=200):
        return internal(c,'wallet','/internal/wallet/'+what,req,status).json()
    internal(c,'wallet','/internal/wallet/status',cmd,403,'promotion')
    early=dict(cmd,key='EARLY_'+uuid.uuid4().hex)
    assert rpc('cancel',early)['state']=='CANCELLED'
    assert rpc('execute',early)['state']=='CANCELLED'
    assert rpc('status')['state']=='UNKNOWN'
    with ThreadPoolExecutor(5) as pool:
        results=list(pool.map(lambda i:rpc(),range(5)))
    assert all(r==results[0] for r in results)
    assert rpc('status')==results[0]
    rpc('execute',dict(cmd,amount=3010),409)
    assert balance()==(start[0]+7000,start[1]+3000)
    assert rpc('cancel')['state']=='CANCELLED'
    assert rpc('execute')['state']=='CANCELLED'
    assert balance()==(start[0]+10000,start[1])
    other=rpc('execute',dict(cmd,key='V_'+uuid.uuid4().hex))['reservation']
    rid=str(1_000_000_000+uuid.uuid4().int%1_000_000_000)
    pay=dict(cmd,action='SETTLE',key='REWARD_'+rid,creator=cr,purpose=None,reservation=other,fee=18)
    assert rpc('execute',pay)==rpc('execute',pay)
    assert balance()==(start[0]+7000,start[1])
    rev=dict(pay,key='REVERSE_'+rid,action='REVERSE')
    assert rpc('execute',rev)==rpc('execute',rev)
    assert balance()==(start[0]+10000,start[1])
    rows=rpc('postings',dict(after=0,limit=250))
    assert len([r for r in rows if r['businessKey']=='REVERSE_'+rid+'_NET'])==2
    chk='/api/admin/wallet/reconciliation/'+str(o)
    c.request('tenantReconcile',chk,403,tenant['accessToken'])
    result=c.request('adminReconcile',chk,200,admin['accessToken']).json()['data']
    assert result['consistent'] and result['globalAccountNetFen']==0
    out=lab.ROOT.parent/'EnjoyRent微服务改造/证据/04'
    out.mkdir(parents=True,exist_ok=True)
    lab.write_json(out/('wallet-'+env+'.json'),dict(steps=c.out,topUp=10000,deltaFrozen=0,net=result['globalAccountNetFen'],
        consistent=result['consistent'],unbalanced=result['unbalancedTransactions'],mismatch=result['mismatchedAccounts']))
    for user in (owner,creator,tenant,admin):c.logout(user['refreshToken'])
if __name__=='__main__':verify(sys.argv[1])
