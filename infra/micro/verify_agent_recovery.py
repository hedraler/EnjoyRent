"""A3. Actual outage/withdrawal plus disconnected replay of the approved numeric model responses."""
from verify_cloud import *
from backend.retrieval.platform import PlatformRetriever
from backend.enjoy import EnjoyRent,live
from backend.graph import matches
import vector_lab

class Recordings:
    failure=''
    async def close(self):
        """This replay reader owns no live sockets."""

    def read(self,kind,request):
        if self.failure==kind:raise cloud.CloudError("http_503")
        digest=cloud.fingerprint([kind,request])
        f=Path(os.environ['RENT_REPLAY_CAPTURE'])/(digest+'.json')
        values=json.loads(f.read_text('utf8'))
        assert values['kind']==kind
        return values['values']
    async def embed(self,texts,kind):
        assert kind=='query'
        return self.read('embed_query',cloud.embedding_payload(texts))
    async def rerank(self,query,documents):
        return self.read('rerank',cloud.rerank_payload(query,documents))

class Previous:
    """The previous ES order for controlled lag tests. Always recheck through the live HTTP endpoint."""
    def __init__(self,client,t,archive,docs):
        self.archive=archive
        self.by_uid={d.uid:d.original for d in docs}
        self.real=EnjoyRent(client,'Bearer '+t)
    async def candidates(self,query,hard):
        old=self.archive['retrieval']
        return [dict(unitId=int(uid),propertyId=int(self.by_uid[uid]['propertyId']),version=self.by_uid[uid]['revision'],
                    monthlyRentFen=self.by_uid[uid]['monthlyRentFen'],score=int(uid in old['keywordIds']))
                for uid in old['fusedIds']]
    async def check(self,ids):
        return await self.real.check(ids)

async def exercise(env,outage=True):
    activate(env)
    proj=configured()
    assert proj.active()
    archive=json.loads((OUT/f'05/cloud-{env}.json').read_text('utf8'))
    target=0 if env=='test' else 1
    case=archive['plan']['cases'][target]
    text=CASES[env][target][1]
    f=InventoryFilters(city='杭州',mode=case['mode'],budget=case['cap'],order=case['order'])
    model=Recordings()
    obj=PlatformRetriever(proj,embedder=model,ranker=model)
    report=dict(environment=env,real=['gateway','ES','Milvus Standalone','public snapshot','visibility','publication'],
                replay=['previous ES candidate order for stale test','numeric provider responses'],
                injected=['query_embedding HTTP 503','rerank HTTP 503'],modelSource='numeric-replay')
    async with authenticated(env,('tenant','admin','owner')) as (client,tokens):
        status = (await client.get(BASE+'/health')).json()
        if status.get("vectors") != "offline":
            raise RuntimeError("Use an offline Agent for outage and withdrawal drills")
        page=Snapshot(client,tokens['admin'])
        docs=list(map(proj.decode,(await page(0))['items']))
        assert len(docs)==10 and all(d.text for d in docs)
        origin=next(d for d in docs if d.uid=='10')
        assert origin.original['name']=='湖畔地铁阳光两居'
        path='/api/owner/properties/'+origin.original['propertyId']
        previous=Previous(client,tokens['tenant'],archive['queries'][target],docs)
        async def toggle(enabled):
            response=await client.get(path,headers=auth(tokens['owner']))
            response.raise_for_status()
            home=response.json()['data']
            assert home['title']=='湖畔地铁阳光两居'
            if home['published']!=enabled:
                action=await client.put(path+'/publication',json=dict(version=home['version'],published=enabled),
                                        headers=auth(tokens['owner']))
                action.raise_for_status()
                return action.headers['x-request-id']
        async def replay(name,fail=''):
            model.failure=fail
            handle=live.set(previous.real)
            try:r=await obj.candidates(previous,text,f,set(),None,matches)
            finally:live.reset(handle)
            tr=r['trace']
            report[name]=dict(kind='replay',vector=tr['vectorIds'],valid=r['ids'],removed=tr['removed'],
                              stale=tr['stale'],issues=tr['degraded'],notice=bool(r['note']),ms=tr['timingsMs'])
            if fail:assert r['note'] and tr['degraded']
            return r
        try:
            ok=await replay('before')
            assert '10' in ok['ids'] and not ok['note']
            assert (await replay('embedding','embed_query'))['trace']['degraded']==['query_embedding']
            assert (await replay('ranking','rerank'))['trace']['degraded']==['rerank']
            model.failure=''
            if outage:
                await obj.close()
                try:
                    lab.compose('--profile','vector','stop','-t','25','milvus',timeout=70)
                    _,info=await probe(client,tokens['tenant'],text)
                    assert info['restrictedNotice'] and 'vector_store' in info['issues'] and not info['usage']['calls']
                    report['outage']=info
                finally:
                    vector_lab.up()
                obj=PlatformRetriever(proj,embedder=model,ranker=model)
                for _ in range(12):
                    result=await replay('recovered')
                    if not result['note']:break
                    await asyncio.sleep(1)
                assert not result['note'] and result['ids']==ok['ids']
                assert len(await asyncio.to_thread(obj._backend.keys,'units'))==10
                print('PASS real shutdown, restart, reload',flush=True)
            # First authoritative version change while both saved candidate orders are deliberately stale.
            try:
                report['hide']=await toggle(False)
                assert report['hide']
                hidden=await replay('hiddenWithOldVectors','rerank')
                assert '10' not in hidden['ids'] and hidden['trace']['removed']>=1
                _,public=await probe(client,tokens['tenant'],text)
                assert '10' not in public['retrieval']['fusedIds']
                report['immediate']=public
            finally:
                report['show']=await toggle(True)
            stale=await replay('relistedOldVersion','rerank')
            assert '10' not in stale['ids'] and stale['trace']['stale']>=1
            report['increment']=await proj.sync(page,cloud)
            assert report['increment']['updated']>=1 and report['increment']['embedded']==0
            try:
                report['withdraw']=await toggle(False)
                report['remove']=await proj.sync(page,cloud)
                assert report['remove']['total']==9 and report['remove']['removed']==1
                assert not proj.keys(report['remove']['collection'],['10'])
                assert len(await asyncio.to_thread(obj._backend.keys,'units'))==9
            finally:report['restore']=await toggle(True)
            report['readd']=await proj.sync(page,cloud)
            assert report['readd']['embedded']==0 and report['readd']['total']==10
            assert proj.keys(report['readd']['collection'],['10'])['10']!=origin.key
            fresh=list(map(proj.decode,(await page(0))['items']))
            previous.by_uid={d.uid:d.original for d in fresh}
            resumed=await replay('allCurrent')
            assert '10' in resumed['ids'] and not resumed['note']
            report['recheckRequests']=page.requests
            lab.write_json(OUT/f'05/recovery-{env}.json',report)
            print('PASS',env,'replay, two withdrawals, cached re-add and stale vector rejection')
        finally:await obj.close()

if __name__=='__main__':
    logging.disable(logging.CRITICAL)
    try:asyncio.run(exercise(sys.argv[1],len(sys.argv)==2))
    except Exception as exc:
        print('FAILED',type(exc).__name__,[(Path(x.filename).name,x.lineno) for x in traceback.extract_tb(exc.__traceback__)][-10:])
        sys.exit(1)
