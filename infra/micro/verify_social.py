"""Use the live separated services. Only reversible changes on synthetic lab records."""
import uuid,time,json,sys
import lab,runner
from layout import bucket,partition
from verify_identity import Client
from checkpoint import EVIDENCE,read

def wait_for(probe,timeout=30):
    start=time.monotonic()
    while time.monotonic()-start<timeout:
        data=probe()
        if data:return data
        time.sleep(.35)
    raise AssertionError('Projection did not reach expected state')
def history(c,owner,creator):
    src=read()['tables']['social_notification']
    rows=[dict(zip(src['columns'],r)) for r in src['rows']]
    for kind,user in [('reactions',owner),('follows',creator)]:
        role=user['user']['id']
        expected=[r for r in rows if r['recipient_user_id']==role]
        res=c.request('history-'+kind,'/api/activity-notifications?category='+kind,200,user['accessToken']).json()['data']
        origin=[r for r in res['items'] if r['id'] in {x['id'] for x in expected}]
        expected.sort(key=lambda r:(r['created_at'],r['id']),reverse=True)
        assert [r['id'] for r in origin]==[r['id'] for r in expected]
        for a,b in zip(origin,expected,strict=True):
            assert (a['actor']['userId'],a['readAt'] is not None,a['kind'],a['propertyId'])==(b['actor_user_id'],b['read_at'] is not None,b['kind'],b['property_id'])
            if kind=='reactions':assert a['propertyAvailable'] and a['propertyTitle'] and a['photoFileId']
def verify(env):
    c=Client(env)
    r=c.request
    tenant,owner,creator=[c.login('demo_'+s) for s in ('tenant','owner','creator')]
    a,b,d=[s['accessToken'] for s in (tenant,owner,creator)]
    history(c,owner,creator)
    def items(kind,token):
        return r('inbox-'+kind,'/api/activity-notifications?category='+kind,200,token).json()['data']['items']
    def activity(token,cid):
        return next((v for v in items('comments',token) if v['commentId']==cid),None)
    def comment(t,label,parent=None):
        payload={'body':label,'requestId':str(uuid.uuid4()),'replyToCommentId':parent}
        first=r('comment','/api/properties/2/comments',200,t,payload).json()['data']
        assert first['id']==r('repeatComment','/api/properties/2/comments',200,t,payload).json()['data']['id']
        return first['id']
    cid=comment(a,'放得下两张书桌吗')
    wait_for(lambda: activity(b,cid))
    rid=comment(d,'实地看过，可以并排放。',cid)
    to_owner=wait_for(lambda: activity(b,rid))
    to_author=wait_for(lambda: activity(a,rid))
    assert to_author['reply'] and not to_owner['reply']
    assert to_author['id']!=to_owner['id'] and to_author['propertyAvailable']
    assert to_author['body']=='实地看过，可以并排放。'
    assert not activity(d,rid)
    mark='/api/activity-notifications/'+str(to_author['id'])+'/read'
    r('wrongRecipient',mark,404,b,{})
    r('read',mark,200,a,{})
    stamp=activity(a,rid)['readAt']
    assert stamp
    r('reread',mark,200,a,{})
    assert activity(a,rid)['readAt']==stamp
    r('notAuthor','/api/properties/2/comments/'+str(rid),403,b,method='DELETE')
    r('removeReply','/api/properties/2/comments/'+str(rid),200,d,method='DELETE')
    hidden=activity(a,rid)
    assert hidden['body'] is None and hidden['commentDeleted']
    r('removeComment','/api/properties/2/comments/'+str(cid),200,a,method='DELETE')
    creator_id=creator['user']['id']
    path='/api/users/'+str(creator_id)+'/follow'
    r('unfollow',path,200,a,method='DELETE')
    def relationship(state):
        rows=items('follows',d)
        return rows if rows and rows[0]['relationship']['followsMe']==state else None
    old=len(wait_for(lambda:relationship(False)))
    r('refollow',path,200,a,method='PUT')
    r('repeatFollow',path,200,a,method='PUT')
    assert len(wait_for(lambda:relationship(True)))==old+1
    for kind in ['like','favorite']:
        link='/api/properties/2/'+kind
        r('reset'+kind,link,200,a,method='DELETE')
        r(kind,link,200,a,method='PUT')
        r('same'+kind,link,200,a,method='PUT')
        r('undo'+kind,link,200,a,method='DELETE')
    for account in [tenant,owner,creator]:c.logout(account['refreshToken'])
    out=EVIDENCE.parent/'02'
    out.mkdir(exist_ok=True)
    lab.write_json(out/('social-'+env+'.json'),c.out)
if __name__=='__main__':verify(sys.argv[1])
