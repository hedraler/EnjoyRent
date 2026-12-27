"""Exercise the real Standalone index with public synthetic input and a no-network vector provider."""
import asyncio,logging,sys,time
import vector_lab as labvec
import runner,lab
sys.path.insert(0,str(lab.AGENT))
from backend.retrieval.projection import Projection
from backend.retrieval.standalone import Connection
from backend.retrieval.documents import sha

class Fake:
    def __init__(self):self.calls=0
    async def embed(self,texts,kind):
        assert kind=='document'
        self.calls+=len(texts)
        result=[]
        for text in texts:
            assert '合成' in text
            vec=[0.]*1024;vec[int(sha(text)[:6],16)%1024]=1.
            result.append(vec)
        return result
def change(uid,version=1,price=150000,hide=False):
    u=dict(unitId=uid,propertyId=uid,revision=version,title='合成公寓'+str(uid),
        unitName='一居室',community='合成小区',city='杭州市',district='西湖区',rentalMode='WHOLE',
        monthlyRentFen=price,area=36.5,description='公开合成，独立阳台')
    return dict(unitId=uid,revision=version,unit=None if hide else u)
async def verify(env):
    runner.check()
    cfg=labvec.service(env)
    ix=Projection(lab.LOCAL/env/'synthetic-projection',Connection(labvec.URI,cfg['db_name'],cfg['user'],cfg['password'],env),
        model='synthetic-projection')
    model=Fake()
    start=int(time.time()*1000)
    data=[change(i,start) for i in range(1,15)]
    def names(result):
        return {k:result[k] for k in ['collection','pages','updated','removed','embedded','total','stale','resumedAt','elapsedMs']}
    async def page(after):
        items=data[after:after+8]
        return {'items':items,'next':items[-1]['unitId'] if len(items)==8 else None}
    class Interrupted(Exception):pass
    def stop(after):
        assert after==8
        raise Interrupted
    previous=ix.active()
    try:await ix.sync(page,model,'canary',resume=False,checkpoint=stop)
    except Interrupted:pass
    else:raise AssertionError()
    assert ix.active()==previous
    resumed=await ix.sync(page,model,'canary')
    assert resumed['resumedAt']==8 and resumed['total']==14 and ix.active()=='canary'
    duplicate=await ix.sync(page,model,'canary')
    assert duplicate['embedded']==duplicate['updated']==0
    data[1]=change(2,start+1,price=160000+start%10000)
    data[2]=change(3,start+1,hide=True)
    data[3]=change(4,start+1)
    delta=await ix.sync(page,model,'canary')
    assert delta['updated']==2 and delta['embedded']==1 and delta['removed']==1 and delta['total']==13
    data[2]=change(3,start)
    stale=await ix.sync(page,model,'canary')
    assert stale['stale']==1 and stale['total']==13
    assert not ix.keys(delta['collection'],[3])
    data[2]=change(3,start+1,hide=True)
    try:await ix.sync(page,model,'replacement',resume=False,checkpoint=stop)
    except Interrupted:pass
    assert ix.active()=='canary'
    switched=await ix.sync(page,model,'replacement')
    assert switched['total']==13 and ix.active()=='replacement' and switched['embedded']==0
    backend=ix.backend(ix.active())
    assert list(ix.regions().values())==[dict(city="杭州市",district="西湖区")]
    try:
        backend.ensure('units')
        missing=next(iter(ix.keys(switched["collection"],["1"]).values()))
        backend.mutate("units",[],[missing])
        assert missing not in backend.keys("units")
        repaired=await ix.sync(page,model,"replacement")
        assert repaired["repaired"]==1 and repaired["embedded"]==0
        assert missing in backend.keys("units")
        hits=backend.recall([1.]+[0.]*1023,{'city':'杭州','maxRentFen':150000,'rentalMode':'WHOLE'},skip={'4'})
        assert len(hits)==11 and not {'2','3','4'}&{x[1] for x in hits}
    finally:backend.close()
    report={'provider':'synthetic-local','providerCalls':0,'hardFilterHits':len(hits),
        'stopAt':8,'resume':names(resumed),'repeat':names(duplicate),'delta':names(delta),
        'stale':names(stale),'repair':repaired,'cutover':names(switched),'preservedOnFailure':True}
    lab.write_json(labvec.OUT/f'projection-{env}.json',report)
    print('PASS',env,report,flush=True)
if __name__=='__main__':
    logging.disable(logging.CRITICAL)
    for env in sys.argv[1:]:asyncio.run(verify(env))
