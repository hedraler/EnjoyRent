"""Run community page, cooperation, two collections and sharded history via the gateway."""
import lab,runner,sys,uuid,json,time
from datetime import datetime,timezone,timedelta
from checkpoint import EVIDENCE
from verify_identity import Client
from verify_housing import upload
from verify_social import wait_for

def test(env):
    c=Client(env)
    r=c.request
    people=[c.login('demo_'+s) for s in ('tenant','owner','creator','admin')]
    a,b,d,e=[k['accessToken'] for k in people]
    def get(name,path,token=None):
        return r(name,'/api/'+path,200,token).json()['data']
    def sql(service,query,*args):
        with lab.connect('ms_'+env+'_'+service) as db,db.cursor() as cur:
            cur.execute(query,args)
            return cur.fetchall()
    assert get('anonymous','posts')['items']
    for path,token in [('posts',a),('posts/1',a),('posts/1/comments',a),('posts/1/social',a),
        ('users/3/home',a),('users/3/posts',a),('users/3/home/posts',a),('me/home/posts',a),('me/liked-posts',a),
        ('me/posts',d),('creator/overview',d),('creator/discovery/regions',d),
        ('creator/discovery/properties?includePast=true',d),
        ('creator/content',d),('creator/cooperations',d),('creator/units/1',d),('creator/units/1/entry',d),
        ('cooperations',b),('cooperations',d),('admin/posts',e),('admin/cooperations',e),
        ('properties/1/units/1/posts',a),('me/favorite-properties',a),('favorites',a)]:
        get('page-'+path,path,token)
    r('cannotReapplyActive','/api/creator/discovery/properties/1?includePast=true',404,d)
    def ids(path,token):return [x['id'] for x in get('collection',path,token)['items']]
    r('adminForbidden','/api/admin/posts',403,a)
    r('creatorOnly','/api/creator/overview',403,a)
    for obj in ('posts/1','properties/1'):
        for _ in range(2):r('view','/api/'+obj+'/view',200,a,method='PUT')
    item=next(i for i in get('marked','posts?size=30',a)['items'] if i['id']==1)
    assert item['postViewed'] and item['propertyViewed']
    import layout
    shardTables={}
    for table,col in [('user_post_view','post_id'),('user_property_view','property_id')]:
        hit=[n for n in range(4) if sql('promotion',f"SELECT COUNT(*) FROM {table}_0{n} WHERE user_id=1 AND {col}=1")==((1,),)]
        assert len(hit)==1
        expected=sql('promotion',"SELECT partition_id FROM shard_map WHERE relation_name=%s AND bucket=%s",table,layout.bucket(1))
        assert expected==((hit[0],),)
        shardTables[table]=hit[0]
    def collect(kind,method='PUT'):
        key='properties/2/favorite' if kind=='home' else 'favorites/'+str(pid)
        r('favorite-'+kind,'/api/'+key,200,a,method=method)
    collect('home')
    assert 2 in ids('me/favorite-properties',a)
    collect('home','DELETE')
    assert 2 not in ids('me/favorite-properties',a)
    content={'title':'地铁通勤与衣柜收纳','body':'整理租住空间的心得。推拉门可减少占地，近地铁。',
        'photoFileIds':[],'province':'浙江省','city':'杭州市','district':'西湖区'}
    post=r('normal','/api/posts',200,a,content).json()['data']
    pid=post['id']
    base='/api/posts/'+str(pid)
    assert get('noPicture','posts/'+str(pid))['photoFileIds']==[]
    collect('post')
    collect('post')
    assert ids('favorites',a).count(pid)==1 and pid not in ids('favorites',b)
    r('like',base+'/like',200,b,method='PUT')
    assert pid in ids('me/liked-posts',b)
    payload={'requestId':str(uuid.uuid4()),'body':'地铁晚班几点到？'}
    cid=r('comment',base+'/comments',200,b,payload).json()['data']['id']
    assert r('commentReplay',base+'/comments',200,b,payload).json()['data']['id']==cid
    r('commentLike',base+'/comments/'+str(cid)+'/like',200,a,method='PUT')
    assert get('commentList','posts/'+str(pid)+'/comments',a)['items'][0]['likeCount']==1
    r('removeComment',base+'/comments/'+str(cid),200,b,method='DELETE')
    hide=dict(version=post['version'],reason='验收主动隐藏')
    r('denyHide',base+'/hide',404,b,hide)
    assert get('stillVisible','posts/'+str(pid),a)['id']==pid
    r('hide',base+'/hide',200,a,hide)
    assert pid not in ids('favorites',a) and pid not in ids('me/liked-posts',b)
    r('removedDetail',base,404,a)
    collect('post','DELETE')
    out=EVIDENCE.parent/'03'
    # Use a housing test fixture which belongs solely to this evaluation.
    fixture=json.loads((out/f'housing-{env}.json').read_text('utf8'))
    uid,home=fixture['unitId'],fixture['propertyId']
    own='owner/properties/'+str(home)
    state=get('status',own,b)
    if not state['published']:r('restoreListing','/api/'+own+'/publication',200,b,dict(published=True,version=state['version']),method='PUT')
    wait_for(lambda:sql('promotion','select id from listing_card where id=%s and published=1',home))
    get('availableNewHome','creator/discovery/properties/'+str(home)+'?includePast=true',d)
    expiry=(datetime.now(timezone.utc)+timedelta(days=7)).isoformat(timespec='milliseconds')
    offer=dict(unitId=uid,arrivalFen=10000,dealFen=40000,expiresAt=expiry,requestId=str(uuid.uuid4()))
    deal=r('offer','/api/cooperations',200,d,offer).json()['data']
    assert deal['id']==r('sameOffer','/api/cooperations',200,d,offer).json()['data']['id']
    prefix='/api/cooperations/'+str(deal['id'])
    choice=dict(approve=True,version=deal['version'],reason='验收授权')
    r('notHost',prefix+'/decision',403,a,choice)
    accepted=r('authorize',prefix+'/decision',200,b,choice).json()['data']
    assert accepted['status']=='ACTIVE'
    wait_for(lambda:sql('message',"SELECT id FROM notification WHERE event_source='promotion' AND subject_id=%s AND user_id=3",deal['id']))
    promo=r('promotion','/api/creator/posts',200,d,dict(content,cooperationId=deal['id'],
        title='湖畔两居阳台实测',photoFileIds=[upload(c,d,'PUBLIC_IMAGE')])).json()['data']
    assert promo['cardActive']
    pid=promo['id']
    base='/api/posts/'+str(pid)
    collect('post')
    assert pid in ids('favorites',a)
    assert r('track',base+'/touch',200,a,{}).json()['data']['recorded']
    assert not r('self',base+'/touch',200,d,{}).json()['data']['recorded']
    r('revoke',prefix+'/revoke',200,b,dict(version=accepted['version'],reason='核验撤销后状态'))
    assert pid not in ids('favorites',a)
    r('revoked',base,404,a)
    collect('post','DELETE')
    for p in people:c.logout(p['refreshToken'])
    lab.write_json(out/f'community-{env}.json',dict(shards=shardTables,requests=c.out,hidden=post['id'],revoked=promo['id']))
if __name__=='__main__': test(sys.argv[1])
