"""Synthetic ownership, authorization, immutable versions and live availability."""
from verify_identity import Client
from verify_social import wait_for
from checkpoint import EVIDENCE
from concurrent.futures import ThreadPoolExecutor
import lab,runner,io,time,secrets,uuid,sys
from PIL import Image

def upload(c,token,purpose):
    buf=io.BytesIO()
    Image.new('RGB',(120,120),(87,secrets.randbelow(194),145)).save(buf,format='PNG')
    return c.request('upload','/api/files',201,token,method='POST',
        files={'file':('sample.png',buf.getvalue(),'image/png')},data={'purpose':purpose}).json()['data']['id']
def verify(env):
    c=Client(env)
    admin,owner,tenant=[c.login('demo_'+s) for s in ('admin','owner','tenant')]
    a,b,d=[k['accessToken'] for k in (admin,owner,tenant)]
    r=c.request
    home='/api/owner/properties'
    public='/api/properties/'
    legacy=r('original',public+'2').json()['data']
    assert legacy['published'] and not legacy.get('address') and not legacy.get('ownershipFileId')
    assert r('originalOwner',home+'/2',200,b).json()['data']['housingApplicationId']==2
    serial='ER-'+secrets.token_hex(5)
    proof=upload(c,b,'PROPERTY_OWNERSHIP')
    photo=upload(c,b,'PUBLIC_IMAGE')
    address='本地演示园区 '+serial
    housing=r('newHousing','/api/owner/housing-applications',201,b,
        {'requestId':str(uuid.uuid4()),'housing':{'certificateFileIds':[proof],
            'certificateNumber':serial,'propertyLocation':address}}).json()['data']
    hid=housing['id']
    data=dict(rentalMode='WHOLE',title='湖畔地铁阳光两居',province='浙江省',city='杭州市',district='西湖区',
        community='演示小区',address=address,description='合成验收样本，独立阳台，地铁步行十分钟。',
        ownershipFileId=proof,photoFileIds=[photo],units=[dict(code='WHOLE',name='整套两居',area=82,monthlyRentFen=320000)])
    r('withoutGrant',home,409,b,data)
    decision={'approve':True,'reason':'合成资料验收'}
    r('approveHousing','/api/admin/housing-applications/'+str(hid)+'/review',200,a,decision)
    r('foreignFile',home,[400,403,404],b,dict(data,photoFileIds=[upload(c,d,'PUBLIC_IMAGE')]))
    r('wrongActor',home,403,d,data)
    def create(i):return r('register',home,201,b,data).json()['data']
    with ThreadPoolExecutor(max_workers=3) as p:result=list(p.map(create,range(3)))
    assert len({x['id'] for x in result})==1
    item=result[0]
    assert item['housingApplicationId']==hid and item['version']==0
    pid=str(item['id'])
    uid=str(item['units'][0]['id'])
    url=home+'/'+pid
    review='/api/admin/properties/'+pid+'/review'
    r('changedRetry',home,409,b,dict(data,title='不同内容的重试'))
    r('draftHidden',public+pid,404)
    def submit(version):
        item=r('submit',url+'/submit',200,b,dict(version=version)).json()['data']
        assert item['status']=='PENDING'
        result=r('queue','/api/admin/properties',200,a).json()['data']
        assert next(x for x in result['items'] if x['id']==int(pid))['reviewBlocked']==False
        r('ownReview',review,403,b,dict(decision,version=version+1))
        r('approve',review,200,a,dict(decision,version=version+1))
        r('stale',review,409,a,dict(decision,version=version+1))
        r('notAutoPublic',public+pid,404)
    def publish(state,version):
        r('publish' if state else 'withdraw',url+'/publication',200,b,dict(version=version,published=state),method='PUT')
    submit(0)
    publish(True,2)
    r('badVersion',url+'/publication',409,b,dict(version=2,published=False),method='PUT')
    unit=public+pid+'/units/'+uid
    assert r('unit',unit).json()['data']['unit']['monthlyRentFen']==320000
    payload={'version':3,'content':dict(data,units=[dict(data['units'][0],monthlyRentFen=300000)])}
    edit=r('priceChange',url,200,b,payload,method='PUT').json()['data']
    assert not edit['published'] and edit['status']=='DRAFT' and edit['units'][0]['id']==int(uid)
    r('pendingHidden',unit,404)
    submit(4)
    publish(True,6)
    assert r('newPrice',unit).json()['data']['unit']['monthlyRentFen']==300000
    assert r('revisions',url+'/revisions',200,b).json()['data']['total']==2
    r('reaction',public+pid+'/like',200,d,method='PUT')
    def note():
        return next((x for x in r('activity','/api/activity-notifications?category=reactions',200,b).json()['data']['items']
                     if x['propertyId']==int(pid)),None)
    wait_for(lambda:(note() or {}).get('propertyAvailable'))
    publish(False,7)
    hidden=note()
    assert not hidden['propertyAvailable'] and not hidden['propertyTitle'] and not hidden['photoFileId']
    r('withdrawn',public+pid,404)
    r('cannotLike',public+pid+'/like',[404,409],d,method='PUT')
    with lab.connect('ms_'+env+'_property') as db,db.cursor() as cur:
        cur.execute('select property_id,confirmed from housing_link where housing_id=%s',(hid,))
        assert cur.fetchall()==((int(pid),1),)
        cur.execute("select count(*),count(distinct aggregate_version) from domain_event_outbox where aggregate_id=%s and event_type='HomeChanged'",(pid,))
        assert cur.fetchone()==(9,9)
    with lab.connect('ms_'+env+'_user') as db,db.cursor() as cur:
        cur.execute('select rental_property_id from owner_housing_application where id=%s',(hid,))
        assert cur.fetchone()==(int(pid),)
    for actor in (admin,owner,tenant):c.logout(actor['refreshToken'])
    out=EVIDENCE.parent/'03'
    out.mkdir(exist_ok=True)
    lab.write_json(out/f'housing-{env}.json',dict(propertyId=int(pid),unitId=int(uid),housing=hid,changes=9,requests=c.out))
if __name__=='__main__':verify(sys.argv[1])
