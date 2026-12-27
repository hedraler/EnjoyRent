"""Reproduce CreatorEnrollmentLiveIT with two new applicants and one synthetic historical post."""
import lab
from browser_lab import run
from scenario_data import grant_owner, normal, Home
from trade_test import action, key, wait_for


def old_promotion(t, uid, other):
    # A historical author need not have a current creator role. Only this new test home's unit is used.
    housing=grant_owner(t,'other')
    home=Home(t,'other','整套住房',housing=housing)
    home.publication(False)
    with lab.connect('ms_test_promotion') as db,db.cursor() as c:
        assert t.report['users']=={'applicant':uid,'other':other}
        c.execute("""INSERT INTO cooperation(unit_id,owner_user_id,creator_user_id,arrival_fen,deal_fen,
                        rules_version,expires_at,request_id)
                     VALUES(%s,%s,%s,1000,0,'v1',UTC_TIMESTAMP()+INTERVAL 7 DAY,UUID())""",
                     (home.units[0],other,uid))
        c.execute("""INSERT INTO community_post(author_user_id,title,body,photo_ids_json,cooperation_id)
                     VALUES(%s,'历史推广帖','仅用于权限核验',JSON_ARRAY(),%s)""",(uid,c.lastrowid))
        pid=c.lastrowid
        db.commit()
        return pid


def test(t):
    mine='me/creator-enrollment'
    queue='admin/creator-applications'
    user='applicant'
    uid=t.add(user)
    other=t.add('other')
    grant_owner(t,user)
    def roles():
        return t.sql('user',"SELECT COUNT(*) FROM user_role WHERE user_id=%s AND role='CREATOR'",uid)[0][0]
    def draft(**changes):
        return dict(dict(displayName='真实接口测试署名',agreeRules=True,sampleType='DRAFT',draftTitle='',
                         draftBody='第一次看房时，我会记录卧室窗户的朝向。',requestId=key()),**changes)
    t.call(mine,None,status=401)
    t.call(queue,user,status=403)
    assert t.call(mine,user) is None
    for invalid in [dict(displayName=' '),dict(draftBody=' \t　\n'),dict(agreeRules=False)]:
        t.post(mine,user,draft(**invalid),400)
    own=normal(t,user,'窗边书桌的观察')
    hidden=normal(t,user,'已隐藏的观察')
    foreign=normal(t,'other','另一人的笔记')
    t.post('posts/%s/hide'%hidden['id'],user,action(hidden))
    old=old_promotion(t,uid,other)
    samples=t.call(mine+'/posts?page=1&size=10',user)
    assert samples['total']==1 and samples['items'][0]['id']==own['id']
    assert not t.call(mine+'/posts?q=nonmatching',user)['total']
    invalid=[]
    for pid in [hidden['id'],foreign['id'],old]:
        invalid.append(t.post(mine,user,draft(sampleType='POST',postId=pid),[400,403,404,409]))
    valid=draft()
    first=t.post(mine,user,valid)
    assert first['status']=='PENDING' and first['sampleTitle']==''
    fid=first['id']
    assert t.post(mine,user,valid)['id']==fid and roles()==0
    t.post(mine,user,dict(valid,draftBody='同号改稿不允许'),409)
    assert t.sql('promotion','SELECT COUNT(*) FROM community_post WHERE author_user_id=%s',uid)==((3,),)
    t.call('creator/overview',user,status=403)
    review=f'{queue}/{fid}/review'
    t.post(review,'other',dict(approve=True),403)
    t.post(review,'admin',dict(approve=False,reason='  '),400)
    t.post(review,'admin',dict(approve=False,reason='请补充具体观察'))
    assert t.call(mine,user)['reviewReason']=='请补充具体观察' and roles()==0
    retry=draft(sampleType='POST',postId=own['id'],draftBody='保留手写稿仅用于本人回填')
    second=t.post(mine,user,retry)
    sid=second['id']
    assert sid!=fid
    t.post('posts/%s/hide'%own['id'],user,action(own))
    assert t.post(mine,user,retry)['id']==sid
    examiner=t.call(f'{queue}/{sid}','admin')
    assert examiner['sampleTitle']=='窗边书桌的观察' and retry['draftBody'] not in str(examiner)
    assert t.call(mine,user)['draftBody']==retry['draftBody']
    assert t.post(f'{queue}/{sid}/review','admin',dict(approve=True))['status']=='APPROVED'
    assert set(t.call('me',user)['roles'])=={'TENANT','OWNER','CREATOR'} and roles()==1
    assert t.sql('promotion',"SELECT COUNT(*) FROM cooperation WHERE creator_user_id=%s AND status='ACTIVE'",uid)==((0,),)
    wait_for(lambda:t.sql('promotion','SELECT creator_role,owner_role FROM author_card WHERE id=%s',uid)==((1,1),))
    t.report.update(ineligible=invalid,old=old,eligible=own['id'],applications=[fid,sid],roleCount=roles(),
                    activeCooperations=0,privateDraftVisibleToReviewer=False,withdrawnSamplePreserved=True)

if __name__=='__main__':run('enrollment-http',test)
