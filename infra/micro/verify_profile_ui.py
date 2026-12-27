"""PersonalProfileHttpIT and browser checks against new test-only users and separated stores."""
from datetime import datetime, timedelta, timezone
import uuid

from browser_lab import run
from verify_social import wait_for
import time

def profile(t):
    mine,other='profile','peer'
    uid,peer=t.add(mine),t.add(other)
    c=t.call
    c('profile',None,status=401)
    home=f'users/{uid}/home'
    author=f'users/{uid}/profile'
    first=c('profile',mine)
    assert first.get('avatarFileId') is None and first['membershipYears']==0
    zone=timezone(timedelta(hours=8))
    today=datetime.now(zone).date()
    try:anniversary=today.replace(year=today.year-2)
    except ValueError:anniversary=today.replace(year=today.year-2,day=28)
    for days in (1,0):
        registration=anniversary+timedelta(days=days)
        assert t.sql('user',"""UPDATE app_user SET created_at=%s WHERE id=%s AND username=%s""",
                     datetime.combine(registration,datetime.min.time())-timedelta(hours=8),uid,t.names[mine],write=True)==1
        me=c('profile',mine)
        assert me['joinedOn']==registration.isoformat() and me['membershipYears']==2-days
        # Changing the fixture clock alone produces no outbox event. Publish the authoritative snapshot.
        started=time.monotonic()
        c('profile',mine,dict(displayName=me['displayName'],bio=''),'PUT')
        wait_for(lambda:c(home,None)['membershipYears']==2-days,15)
        t.report.setdefault('joinProjectionMs',[]).append(round((time.monotonic()-started)*1000,2))
    original=lambda:t.sql('user','SELECT id,username,created_at FROM app_user WHERE id=%s',uid)
    before=original()
    image=t.jpeg(mine)
    foreign=t.jpeg(other)
    private=t.jpeg(mine,'OWNER_IDENTITY')
    body=dict(displayName=' 窗前的小满 ',bio='周末去找有阳台的小屋。',avatarFileId=image,email='room@example.test',
             contact='13800000000',username='changed',userId=peer,joinedOn='2000-01-01',membershipYears=99)
    def put(data,status=200):
        return c('profile',mine,data,'PUT',status)
    saved=put(body)
    assert saved['displayName']=='窗前的小满' and saved['avatarFileId']==image and saved['membershipYears']==2
    assert original()==before
    t.relogin(mine)
    assert c('profile',mine)==saved
    untrusted=c('profile?userId='+str(uid),other)
    assert untrusted['userId']==peer and untrusted['displayName']==t.names[other]
    assert not untrusted.get('contact') and not untrusted.get('email')
    def public(item):
        assert item['avatarFileId']==image and item['displayName']=='窗前的小满'
        assert not set(item).intersection(('email','contact','joinedOn','createdAt'))
        assert body['contact'] not in str(item) and body['email'] not in str(item)
    wait_for(lambda:c(home,None).get('avatarFileId')==image,15)
    for path in (home,author):
        for role in (None,other):public(c(path,role))
    sample=t.post('posts',mine,dict(title='周末的小屋整理笔记',body='把书桌挪到窗前，早上打开窗就能听见鸟鸣。',
        photoFileIds=[image],province='浙江省',city='杭州市',district='西湖区'))
    pid=sample['id']
    t.report['post']=pid
    path=f'posts/{pid}/comments'
    t.post(path,mine,dict(body='也喜欢这里的自然光。',requestId=str(uuid.uuid4())))
    for route in (path,home+'/posts'):public(c(route,None)['items'][0]['author'])
    file=t.client.request('public-image',f'/api/files/{image}/content')
    assert file.headers['content-type']=='image/jpeg' and len(file.content)>0
    for fid in (foreign,private,2**63-1):
        put(dict(body,avatarFileId=fid,displayName='不应写入'),400)
    for invalid in (dict(displayName=' '),dict(displayName='木'*41),dict(bio='好'*501),dict(email='invalid@'),dict(contact='x'*101)):
        put(dict({'displayName':'名字'},**invalid),400)
    assert c('profile',mine)==saved
    compatible=put(dict(displayName='🌿'*40,bio='好'*500))
    assert all(compatible[k]==body[k] for k in ('email','contact','avatarFileId'))
    cleared=put(dict(displayName='窗前的小满',bio='',email='',contact=''))
    assert not cleared.get('email') and not cleared.get('contact')
    t.browser('personal-profile-live',(t.client.base,24231,uid),dict(PROFILE_USERNAME=t.names[mine],
        PROFILE_GUEST=t.names[other],PROFILE_TEST_PASSWORD=t.secret))
    assert original()==before
    changed=c('profile',mine)
    assert changed['avatarFileId']!=image and changed.get('contact') and changed.get('email')
    for role in (None,other):
        view=c(home,role)
        assert changed['avatarFileId']==view['avatarFileId']
        assert not set(view).intersection(('email','contact','createdAt','joinedOn'))
        assert all(changed[k] not in str(view) for k in ('contact','email'))
    assert t.sql('user',"""SELECT COUNT(*) FROM user_profile p JOIN file_object f ON f.id=p.avatar_file_id
        WHERE p.user_id=%s AND f.uploader_user_id=p.user_id AND f.visibility='PUBLIC' AND p.avatar_file_id<>%s""",uid,image)==((1,),)
    t.report.update(years=[0,1,2],deniedAvatarChanges=3,invalidFields=5,storedAvatarReplaced=True,
                    privateFieldsExposed=False,unchangedAccount=True)

if __name__=='__main__':run('profile',profile)
