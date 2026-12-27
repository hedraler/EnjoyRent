"""Move full Redis gate, tenant map, retained entries and consumer group from the frozen exercise only."""
import sys,socket,hashlib
import lab,runner,checkpoint
from redis.sentinel import Sentinel
def instance(env):
    db={'base':12,'dev':13,'test':14,'exercise':15}[env]
    p=lab.config()['REDIS_PASSWORD']
    return Sentinel(lab.SENTINELS,sentinel_kwargs={'password':p},password=p,socket_timeout=4).master_for('er-ms-primary',db=db)
def keys(env,ident):
    part='erms:base:coupon:' if env=='base' else 'erms:'+env+':coupon:v2:'
    return [part+'{'+str(ident)+'}:'+k for k in ['meta','stock','tenants','stream']]
def migrate(env):
    runner.check()
    if env not in lab.SERVER_ENVS:raise ValueError()
    with socket.socket() as sock:
        if sock.connect_ex(('127.0.0.1',23888))==0:raise RuntimeError('Source writer is still running')
    source=instance('base')
    target=instance(env)
    report=[]
    with lab.connect('ms_base') as old,old.cursor() as c,lab.connect('ms_'+env+'_trade') as db,db.cursor() as d:
        c.execute("SELECT id,version,total,remaining FROM coupon_campaign WHERE status IN ('OPEN','STOPPED') ORDER BY id")
        for ident,version,total,remaining in c.fetchall():
            k=keys('base',ident)
            dest=keys(env,ident)
            m,s,u,x=k
            accepted=source.xrange(x)
            state=source.hgetall(m)
            stock=int(source.get(s))
            assert stock==int(state[b'expectedStock']) and int(state[b'version'])==version
            assert len(accepted)==int(state[b'accepted'])==source.hlen(u)-1
            assert int(source.hget(u,'_version'))==version
            pending=source.xpending(x,'issuers')['pending']
            assert len(source.xinfo_groups(x))==1
            sql="""SELECT claim_id,tenant_user_id,status,campaign_version,ROUND(UNIX_TIMESTAMP(accepted_at)*1000),return_stock,coupon_id
                FROM coupon_claim WHERE campaign_id=%s ORDER BY claim_id"""
            c.execute(sql,(ident,))
            original=c.fetchall()
            known={i[0]:i for i in original}
            unresolved=0
            for mid,fields in accepted:
                claim=fields[b'claimId'].decode()
                tenant=int(fields[b'tenantId'])
                assert int(fields[b'campaignId'])==ident and int(fields[b'version'])==version
                assert source.hget(u,str(tenant))==fields[b'claimId']
                if claim not in known:
                    unresolved+=1
                    continue
                cid,owner,status,ver,at,returned,ticket=known.pop(claim)
                assert (owner,ver,int(at))==(tenant,version,int(fields[b'acceptedAt']))
                assert (status=='SUCCESS')==(ticket is not None)
                if returned:assert state[b'refund:'+cid.encode()]==b'1'
            assert not known and remaining-unresolved==stock
            assert total-remaining==sum(row[2]=='SUCCESS' for row in original)
            snapshots=[source.dump(key) for key in k]
            assert all(snapshots)
            fingerprint=hashlib.sha256(b''.join(snapshots)).hexdigest()
            marker='erms:'+env+':coupon:v2:import:'+str(ident)
            status='kept'
            with target.pipeline() as pipe:
                pipe.watch(*dest,marker)
                prior=pipe.get(marker)
                if prior is None:
                    if pipe.exists(*dest):raise RuntimeError('Destination is not empty; refusing to overwrite')
                    d.execute("SELECT version,total,remaining FROM coupon_campaign WHERE id=%s",(ident,))
                    assert d.fetchone()==(version,total,remaining)
                    d.execute(sql,(ident,));assert d.fetchall()==original
                    assert snapshots==[source.dump(key) for key in k]
                    pipe.multi()
                    for key,dump in zip(dest,snapshots):pipe.restore(key,0,dump)
                    pipe.set(marker,fingerprint)
                    pipe.execute()
                    assert target.xrange(dest[3])==accepted and target.hgetall(dest[2])==source.hgetall(u)
                    assert target.xpending(dest[3],'issuers')['pending']==pending
                    assert target.hgetall(dest[0])==state and int(target.get(dest[1]))==stock
                    status='restored'
                elif prior.decode()!=fingerprint:raise RuntimeError('Source changed; check frozen boundary')
            report.append(dict(id=ident,version=version,accepted=len(accepted),pending=pending,stock=stock,
                               unissued=unresolved,hash=fingerprint,status=status))
            print(env,ident,status,stock,len(accepted),pending)
    root=checkpoint.EVIDENCE.parent/('06' if env=='exercise' else '04')
    root.mkdir(exist_ok=True,parents=True)
    suffix='restore' if any(r['status']=='restored' for r in report) else 'recheck'
    lab.write_json(root/('coupons-'+suffix+'-'+env+'.json'),report)
if __name__=='__main__':
    for env in sys.argv[1:]:migrate(env)
