"""Real ES results, source authorization, alias round trip, consumer pause and persistent volume restart."""
import sys,lab,json,time,uuid,runner,elastic,re,hashlib
from checkpoint import EVIDENCE
from verify_social import wait_for
from verify_identity import Client
from verify_housing import upload
from datetime import datetime,timezone,timedelta

def approved_sample(c,owner,admin):
    # Each rerun uses its own synthetic housing approval. The vector fixtures stay unchanged.
    r=c.request
    ref='check-'+uuid.uuid4().hex[:12]
    proof=upload(c,owner,'PROPERTY_OWNERSHIP')
    housing=dict(certificateFileIds=[proof],certificateNumber=ref,propertyLocation='检索演练住宅 '+ref)
    app=r('housing','/api/owner/housing-applications',201,owner,
          dict(requestId=str(uuid.uuid4()),housing=housing)).json()['data']
    decision=dict(approve=True,reason='本地隔离检索样本')
    r('housingReview','/api/admin/housing-applications/%s/review'%app['id'],200,admin,decision)
    sample=dict(rentalMode='WHOLE',title='合成阳光两居',province='浙江省',city='杭州市',district='西湖区',
        community='演练小区',address=housing['propertyLocation'],description='合成验收专用的独立阳台样本。',
        ownershipFileId=proof,photoFileIds=[upload(c,owner,'PUBLIC_IMAGE')],
        units=[dict(code='WHOLE',name='整套两居',area=82,monthlyRentFen=300000)])
    h=r('create','/api/owner/properties',201,owner,sample).json()['data']
    home,unit=h['id'],h['units'][0]['id']
    v=r('submit','/api/owner/properties/%s/submit'%home,200,owner,dict(version=h['version'])).json()['data']
    r('review','/api/admin/properties/%s/review'%home,200,admin,dict(decision,version=v['version']))
    return unit,home

def restore_sample(c, term, users, label, home, cooperation):
    """Only withdraw an interrupted, verified lab fixture through its business endpoints."""
    runner.check()
    if not re.fullmatch('蓝楹[0-9a-f]{6}',term) or not label or len(label)>5 or len(set(label))!=len(label):
        raise ValueError('Unknown search sample')
    tenant,owner=users[0]['accessToken'],users[1]['accessToken']
    with lab.connect('ms_'+c.env+'_promotion') as db, db.cursor() as cur:
        cur.execute("SELECT id,status,version FROM community_post WHERE id IN %s AND cooperation_id IS NULL "
                    "AND LOCATE(%s,concat(title,body))>0 ORDER BY id",(label,term[2:]))
        rows=cur.fetchall()
        assert [i for i,_,_ in rows]==label
        if cooperation:
            cur.execute("SELECT c.status,c.version,c.unit_id FROM cooperation c JOIN community_post p "
                        "ON p.cooperation_id=c.id WHERE c.id=%s AND p.title=%s",(cooperation,term+' 独立阳台'))
            (status,version,unit),=cur.fetchall()
    if home:
        state=c.request('recheck','/api/owner/properties/'+str(home),200,owner).json()['data']
        assert state['title']=='合成阳光两居' and state['address'].startswith('检索演练住宅 check-')
        if cooperation:
            assert unit in {x['id'] for x in state['units']}
        if state['published']:
            c.request('withdraw','/api/owner/properties/'+str(home)+'/publication',200,owner,
                      dict(published=False,version=state['version']),method='PUT')
    if cooperation and status=='ACTIVE':
        c.request('revoke','/api/cooperations/'+str(cooperation)+'/revoke',200,owner,
                  dict(version=version,reason='验证撤销的搜索可见性'))
    for i,status,version in rows:
        if status=='PUBLIC':
            c.request('removePost','/api/posts/'+str(i)+'/hide',200,tenant,dict(version=version,reason='隐藏样本'))
    wait_for(lambda:c.request('withdrawn','/api/posts',params={'q':term}).json()['data']['total']==0)


def verify(env,fault=False):
    state = dict(label=[],home=None,cooperation=None)
    try:
        return exercise(env,fault,state)
    except Exception as exc:
        runner.check()
        if state['label'] and not state.get('done'):
            c,users,term = state['client'],state['users'],state['term']
            record = dict(passed=False,failed=type(exc).__name__,hidden=state['label'],
                          home=state['home'],cooperation=state['cooperation'],recovered=False,steps=c.out)
            try:
                restore_sample(c,term,users,state['label'],state['home'],state['cooperation'])
                record['recovered']=True
            finally:
                runner.check()
                for user in users:c.logout(user['refreshToken'])
                lab.write_json(EVIDENCE.parent/'06'/('search-'+env+'-'+term[2:]+'-recovery.json'),record)
        raise


def exercise(env,fault,cleanup):
    from verify_independence import containers
    import protected_state
    runner.check()
    if env not in lab.ENVS or not __debug__:raise RuntimeError('Requires the dedicated dev/test deployment')
    protected_state.verify(env)
    previous=containers()['elastic']
    assert previous['volumes']==[lab.PROJECT+'_elastic']
    c=Client(env)
    r=c.request
    es=elastic.session(env)
    out=EVIDENCE.parent/'03'
    live=runner.LOCAL/env
    users=[c.login('demo_'+s) for s in ('tenant','owner','creator','admin')]
    a,b,d,e=[u['accessToken'] for u in users]
    prefix=elastic.BASE+'/erms-'+env+'-'
    def get(label,route,params=None,token=None):
        return r(label,'/api/'+route,200,token,params=params).json()['data']
    def active(which):
        result=es.get(prefix+which+'/_alias',timeout=6)
        result.raise_for_status()
        return next(iter(result.json()))
    def doc(index,id):
        result=es.get(prefix+index+'/_doc/'+str(id),timeout=5)
        if result.status_code==404:return {}
        result.raise_for_status()
        return result.json()['_source']
    def page(q,p=1,size=12,token=None):
        return get('search','posts',dict(q=q,page=p,size=size),token)
    def ids(batch):return [v['id'] for v in batch['items']]
    def aliases():
        result={}
        for which in ['posts','units']:
            path='/api/admin/search/'+which
            r('forbidRebuild',path+'/rebuild',403,a,{})
            before=active(which)
            fresh=r('rebuild',path+'/rebuild',200,e,{}).json()['data']
            assert before!=fresh and active(which)==fresh
            old=r('rollback',path+'/rollback',200,e,{}).json()['data']
            assert old==before and active(which)==before
            result[which]=[before,fresh,old]
        return result
    r('symbols','/api/posts?q=%21%2A',400)
    r('tooLong','/api/posts',400,params={'q':'铁'*101})
    r('agentOnly','/api/rent-assistant/candidates',401,a,{'text':'通勤','limit':5})
    assert not page('专用无结果甲乙丙丁')['total']
    initial=page('衣柜')
    assert initial['total']>0
    values=get('allListings','discovery/posts',{'size':50})
    assert values['total']>=7
    assert all(item['cardActive'] and item['photoFileIds'] for item in values['items'])
    first=values['items'][0]
    for sort,reverse in [('rentAsc',False),('rentDesc',True)]:
        seen=get('sort','discovery/posts',dict(sort=sort,size=50))
        amounts=[v['monthlyRentFen'] for v in seen['items']]
        assert amounts==sorted(amounts,reverse=reverse)
    filters={k:first[k] for k in ('province','city','district','rentalMode')}
    filters.update(minRentFen=first['monthlyRentFen'],maxRentFen=first['monthlyRentFen'])
    assert first['id'] in ids(get('filters','discovery/posts',filters))
    r('invalidFilter','/api/discovery/posts?minRentFen=190000&maxRentFen=1',400)
    def post(title,body):
        item=r('sample','/api/posts',200,a,dict(title=title,body=body,photoFileIds=[],
                    province='浙江省',city='杭州市',district='西湖区')).json()['data']
        cleanup['label'].append(item['id'])
        return item
    # Prefix is deliberately separate from the public dictionary.
    term='蓝楹'+uuid.uuid4().hex[:6]
    cleanup.update(client=c,users=users,term=term)
    samples=[post(term+' 地铁通勤','窗台采光好'),post('沿线整理','地铁通勤 '+term),
             post('广场 '+term,'大窗'),post('路口 '+term,'白墙'),post('蓝楹 断开 '+term[2:],'只含分散字符')]
    label=[p['id'] for p in samples]
    start=time.perf_counter()
    wait_for(lambda:doc('posts',label[-1]).get('visible'))
    wait_for(lambda:page(term)['total']==4)
    latency=round(1000*(time.perf_counter()-start),2)
    order=[label[3],label[2],label[0],label[1]]
    pages=[page(term,n,2,a) for n in (1,2,3)]
    assert all(x['total']==4 for x in pages) and ids(pages[0])+ids(pages[1])==order and not ids(pages[2])
    mixed=page(term+' 窗')
    assert set(ids(mixed))==set(order) and ids(mixed)[0]==label[2]
    assert label[4] not in ids(page(term)) and label[0] in ids(page('窗'))
    assert ids(page('地铁通勤'))==ids(page('地铁 通勤'))
    assert ids(page(term.upper()))==order
    alias=aliases()
    assert ids(page(term))==order
    uid,home=approved_sample(c,b,e)
    cleanup['home']=home
    own='owner/properties/'+str(home)
    def state():return get('listing',own,token=b)
    def publish(enabled):
        v=state()
        if enabled!=v['published']:
            r('publish' if enabled else 'withdraw','/api/'+own+'/publication',200,b,dict(published=enabled,version=v['version']),method='PUT')
    publish(True)
    wait_for(lambda:doc('units',uid).get('visible'))
    assert 'address' not in doc('units',uid) and 'ownershipFileId' not in doc('units',uid)
    def promotion():
        offer=dict(unitId=uid,arrivalFen=15000,dealFen=50000,
            expiresAt=(datetime.now(timezone.utc)+timedelta(days=5)).isoformat(timespec='milliseconds'),requestId=str(uuid.uuid4()))
        deal=r('offer','/api/cooperations',200,d,offer).json()['data']
        path='/api/cooperations/'+str(deal['id'])
        accepted=r('authorize',path+'/decision',200,b,dict(approve=True,version=deal['version'],reason='联测授权')).json()['data']
        item=r('promote','/api/creator/posts',200,d,dict(title=term+' 独立阳台',body='朝南两居',
            photoFileIds=[upload(c,d,'PUBLIC_IMAGE')],cooperationId=deal['id'])).json()['data']
        return path,accepted['version'],item['id']
    latest=state()['version']
    def current_projection():
        with lab.connect('ms_'+env+'_promotion') as db,db.cursor() as cur:
            cur.execute("SELECT version,published FROM listing_card WHERE id=%s",(home,))
            return cur.fetchall()==((latest,1),)
    wait_for(current_projection)
    path,v,pid=promotion()
    cleanup['cooperation']=int(path.rsplit('/',1)[1])
    wait_for(lambda:pid in ids(page(term)))
    def catalog(visible):
        view={'after':uid-1}
        unitRows=get('cursorTenant','rent-assistant/inventory',view,a)['items']
        ownerRows=get('cursorOwner','rent-assistant/inventory',view,b)['items']
        changes=get('cursorSnapshot','rent-assistant/public-index',view,e)['items']
        assert all(item['unitId']!=uid for item in ownerRows)
        assert [x['unitId'] for x in changes]==sorted(set(x['unitId'] for x in changes))
        row,=[item for item in changes if item['unitId']==uid]
        current=[item for item in unitRows if item['unitId']==uid]
        assert len(current)==int(visible)
        assert (row.get('unit') is not None)==visible
        if visible:
            assert current[0]==row['unit'] and current[0]['revision']==row['revision']
        return row['revision']
    r('denyPublicIndex','/api/rent-assistant/public-index',403,a)
    published=catalog(True)
    favorites='/api/favorites/'+str(pid)
    r('addFavorite',favorites,200,a,method='PUT')
    assert pid in ids(get('favoriteVisible','favorites',dict(size=50),a))
    wait_for(lambda:pid in ids(page(term)))
    marker=live/'search.paused'
    with marker.open('x') as f:f.write('verify_search')
    def hide(item):
        r('removePost','/api/posts/'+str(item['id'])+'/hide',200,a,dict(version=item['version'],reason='隐藏样本'))
    try:
        def cache_counts():
            response=es.get(prefix+'posts/_stats/request_cache,refresh,merge',allow_redirects=False,timeout=10)
            response.raise_for_status()
            stats=response.json()['_all']['total']
            return dict(hits=stats['request_cache']['hit_count'],misses=stats['request_cache']['miss_count'],
                        refresh=stats['refresh']['total'],merges=stats['merges']['total'])
        # Refresh or a merge can replace a shard reader during the deliberate pause.
        # Require a cached response on both sides, checking visibility even on misses.
        snapshots=[cache_counts()]
        hits=snapshots[0]['hits']
        for _ in range(3):
            result=page(term)
            assert set(ids(result))==set(order)|{pid} and result['total']==5
            snapshots.append(cache_counts())
        hitsBeforeWithdrawal=snapshots[-1]['hits']
        hide(samples[0])
        publish(False)
        time.sleep(1.6)
        assert doc('posts',label[0])['visible'] and doc('units',uid)['visible']
        assert home not in ids(get('removedUnderLag','properties',{'size':50}))
        withdrawn=catalog(False)
        assert withdrawn>published
        assert pid not in ids(get('favoriteHidden','favorites',dict(size=50),a))
        snapshots.append(cache_counts())
        for _ in range(3):
            result=page(term)
            assert set(ids(result))==set(order)-{label[0]} and result['total']==3
            snapshots.append(cache_counts())
        hitsAfterWithdrawal=snapshots[-1]['hits']
        assert pid not in ids(get('noStaleCard','discovery/posts',{'size':50}))
        assert doc('posts',pid)['visible'] and doc('posts',label[0])['visible']
        if not (hitsBeforeWithdrawal>hits and hitsAfterWithdrawal>max(hitsBeforeWithdrawal,snapshots[4]['hits'])):
            lab.write_json(EVIDENCE.parent/'06'/('search-'+env+'-'+term[2:]+'-failed.json'),
                           dict(passed=False,cacheSnapshots=snapshots,samples=label,promotion=pid,steps=c.out))
            raise AssertionError(('Expected cache hits before and after withdrawal',snapshots))
        r('revoke',path+'/revoke',200,b,dict(version=v,reason='验证撤销的搜索可见性'))
    finally:
        if marker.read_text()=='verify_search':marker.unlink()
        r('removeFavorite',favorites,200,a,method='DELETE')
    wait_for(lambda:not doc('posts',label[0]).get('visible',True),90)
    wait_for(lambda:not doc('units',uid).get('visible',True),90)
    wait_for(lambda:not doc('posts',pid).get('visible',True),90)
    assert 'body' not in doc('posts',label[0])
    current=state()
    fields=['rentalMode','title','province','city','district','community','address','description','ownershipFileId','photoFileIds']
    content={k:current[k] for k in fields}
    price=current['units'][0]['monthlyRentFen']+1000
    content['units']=[{'code':'WHOLE','name':'整套两居','area':82,'monthlyRentFen':price}]
    edit=r('price','/api/'+own,200,b,dict(version=current['version'],content=content),method='PUT').json()['data']
    submitted=r('resubmit','/api/'+own+'/submit',200,b,dict(version=edit['version'])).json()['data']
    r('approve','/api/admin/properties/'+str(home)+'/review',200,e,
        dict(approve=True,version=submitted['version'],reason='复核调价'))
    publish(True)
    wait_for(lambda:doc('units',uid).get('rent')==price,40)
    wait_for(lambda:home in ids(get('changed','properties',{'size':50})))
    assert pid not in ids(page(term))
    repriced=catalog(True)
    assert repriced>withdrawn
    restarted=False
    if fault:
        runner.check()
        lab.compose('--profile','search','stop','-t','15','elastic')
        try:
            r('noFallback','/api/posts',503,params={'q':term})
            get('normalHome','posts')
        finally:
            runner.check()
            lab.compose('--profile','search','up','-d','--no-recreate','--pull','never','--wait','--wait-timeout','190','elastic',timeout=230)
        assert previous==containers()['elastic']
        assert active('posts')==alias['posts'][-1] and active('units')==alias['units'][-1]
        assert page(term)['total']==3
        restarted=True
    publish(False)
    wait_for(lambda:not doc('units',uid).get('visible',True),90)
    for item in samples[1:]:hide(item)
    cleanup['done']=True
    for user in users:c.logout(user['refreshToken'])
    entries=[line for line in (live/'logs/search.log').read_text('utf8',errors='ignore').splitlines()
             if c.out and ' hits=' in line and any(row['request'] and row['request'] in line for row in c.out)]
    assert entries
    target=EVIDENCE.parent/'06'/('search-'+env+'-'+term[2:]+'.json')
    runner.check()
    lab.write_json(target,dict(cases=c.out,alias=alias,filterAndTotals=True,order=order,
        cacheHits=[hits,hitsBeforeWithdrawal,hitsAfterWithdrawal],cacheSnapshots=snapshots,noStaleFavorite=True,
        ownerExcluded=True,unitVersions=[published,withdrawn,repriced],
        sample=dict(propertyId=home,unitId=uid,withdrawn=True),
        esQueries=len(entries),visibilityWaitMs=latency,price=price,storageRestarted=restarted,
        removedUnderLag=2,staleExposed=0))
    print('Search OK',target.name,'ES',len(entries),'latency',latency,'restart',restarted)
if __name__=='__main__':
    import deploy
    with deploy.operation_lock():
        verify(sys.argv[1],'--fault' in sys.argv)
