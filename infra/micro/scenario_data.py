"""Exercise approved synthetic homes and roles exclusively through the test gateway."""
import secrets

from trade_test import action, instant, key, wait_for

REVIEW = dict(approve=True,reason='已核对本次合成材料与测试记录，条件一致')


def grant_owner(t,role,address=None):
    uid=t.user(role)
    proof=t.jpeg(role,'PROPERTY_OWNERSHIP')
    housing=dict(certificateFileIds=[proof],certificateNumber='SYN-'+key()[:12],
                 propertyLocation=address or '本地样本住宅 '+str(uid)+' 号 '+secrets.token_hex(3))
    body=dict(requestId=key(),legalName='合成核验样本',housing=housing,
              identityFileIds=[t.jpeg(role,'OWNER_IDENTITY'),t.jpeg(role,'OWNER_IDENTITY')])
    applied=t.post('owner-applications',role,body,201)
    app=applied['id']
    first=applied['firstHousing']['id']
    t.post(f'admin/owner-applications/{app}/review','admin',dict(REVIEW,identityNumber='000000'+str(uid).zfill(12)))
    assert 'OWNER' not in t.call('me',role)['roles']
    t.post(f'admin/housing-applications/{first}/review','admin',REVIEW)
    assert 'OWNER' in t.call('me',role)['roles']
    wait_for(lambda:t.sql('promotion','SELECT owner_role FROM author_card WHERE id=%s',uid)==((1,),))
    t.report.setdefault('owners',[]).append(dict(account=uid,identity=app,housing=first))
    return housing


def grant_creator(t,role):
    uid=t.user(role)
    data=dict(displayName='本地采光记录',bio='这是合成样稿。',agreeRules=True,sampleType='DRAFT',
        draftTitle='周末的看房记录',draftBody='中午和傍晚的光线不同，靠窗位置可以再留出一些阅读的空间。',requestId=key())
    app=t.post('me/creator-enrollment',role,data)['id']
    assert 'CREATOR' not in t.call('me',role)['roles']
    t.post(f'admin/creator-applications/{app}/review','admin',REVIEW)
    assert 'CREATOR' in t.call('me',role)['roles']
    wait_for(lambda:t.sql('promotion','SELECT creator_role FROM author_card WHERE id=%s',uid)==((1,),))
    t.report.setdefault('creators',[]).append(dict(account=uid,application=app))


class Home:
    def __init__(self,t,role,rooms,community='文溪里',title=None,housing=None,address=None,price=300000):
        self.t=t
        self.role=role
        if not housing:
            cert='SYN-'+secrets.token_hex(6)
            housing=dict(certificateFileIds=[t.jpeg(role,'PROPERTY_OWNERSHIP')],certificateNumber=cert,
                propertyLocation=address or '仅供预约的门牌 '+cert)
            result=t.post('owner/housing-applications',role,dict(requestId=key(),housing=housing),201)
            t.post('admin/housing-applications/%s/review'%result['id'],'admin',REVIEW)
        whole=isinstance(rooms,str)
        if whole:rooms=[rooms]
        units=[dict(code='WHOLE' if whole else chr(65+i),name=room,area=62 if whole else 16+i,
                    monthlyRentFen=price) for i,room in enumerate(rooms)]
        self.data=dict(title=title or community+' · 采光与通勤实测',community=community,
            address=housing['propertyLocation'],description='南北通透，靠近地铁，餐厅和书房均有窗户。合成测试样本。',
            rentalMode='WHOLE' if whole else 'ROOM',province='浙江省',city='杭州市',district='西湖区',
            ownershipFileId=housing['certificateFileIds'][0],photoFileIds=[t.jpeg(role)],units=units)
        self.saved=t.post('owner/properties',role,self.data,201)
        self.id=self.saved['id']
        self.units=[unit['id'] for unit in self.saved['units']]
        self.path=f'owner/properties/{self.id}'
        self.publication(True,review=True)
        t.report.setdefault('properties',[]).append(dict(owner=t.user(role),property=self.id,units=self.units))

    def current(self):return self.t.call(self.path,self.role)

    def publication(self,publish,*,review=False):
        if review:
            pending=self.t.post(self.path+'/submit',self.role,dict(version=self.saved['version']))
            assert pending['status']=='PENDING'
            self.t.post(f'admin/properties/{self.id}/review','admin',dict(REVIEW,version=pending['version']))
        version=self.current()['version']
        self.t.call(self.path+'/publication',self.role,dict(version=version,published=publish),'PUT')
        self.saved=self.current()
        assert self.saved['published']==publish
        self.wait()

    def wait(self):
        wait_for(lambda:self.t.sql('promotion','SELECT version FROM listing_card WHERE id=%s',self.id)==((self.saved['version'],),),18)

    def edit(self,**values):
        self.data.update(values)
        self.saved=self.t.call(self.path,self.role,dict(version=self.current()['version'],content=self.data),'PUT')
        assert not self.saved['published'] and self.saved['status']=='DRAFT'
        self.wait()


def offer(unit,arrival=2000,deal=0):
    return dict(unitId=unit,arrivalFen=arrival,dealFen=deal,expiresAt=instant(days=7),requestId=key())


def promote(t,author,owner,unit,title,arrival=2000,deal=0,*,terms=None):
    proposal=t.post('cooperations',author,terms or offer(unit,arrival,deal))
    agreement=t.post('cooperations/%s/decision'%proposal['id'],owner,dict(REVIEW,version=proposal['version']))
    assert agreement['status']=='ACTIVE'
    post=t.post('creator/posts',author,dict(title=title,body='记录这次实地看房的光线和动线。',
            photoFileIds=[t.jpeg(author)],cooperationId=proposal['id']))
    assert post['cardActive']
    return post


def normal(t,role,title):
    return t.post('posts',role,dict(title=title,body='普通社区内容。街角的花园每天早晨都有人散步。',
        photoFileIds=[],province='浙江省',city='杭州市',district='西湖区'))


def schedule(t,tenant,unit,starts,**extra):
    selected=t.select(unit)
    assert selected and selected['unitId']==unit
    fields={k:selected[k] for k in ('propertyId','unitId','revision','monthlyRentFen')}
    return t.post('bookings',tenant,dict(fields,startsAt=starts,requestId=key(),**extra))


def accepted(t,owner,tenant,unit,starts):
    request=schedule(t,tenant,unit,starts)
    return t.post('bookings/%s/accept'%request['id'],owner,action(request))


def pay(t,tenant,booking):
    return t.post('demo/bookings/%s/pay'%booking['id'],tenant)


def arrive(t,owner,tenant,paid):
    assert tenant in t.names and paid['status']=='PAID' and paid['tenantUserId']==t.user(tenant)
    bid=paid['id']
    assert t.alter("UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=%s AND status='PAID' AND tenant_user_id=%s",bid,t.user(tenant))==1
    code=t.post('bookings/%s/arrival-code'%bid,tenant)
    return t.post('bookings/%s/verify'%bid,owner,dict(version=paid['version'],code=code['code']))


def contract(t,owner,tenant,arrived,price=300000,payable=None):
    terms=dict(version=arrived['version'],startDate=instant(days=2)[:10],termMonths=3,paymentCycleMonths=1,monthlyRentFen=price)
    invited=t.post('bookings/%s/contracts'%arrived['id'],owner,terms)
    if payable is None:return invited
    signed=t.post('contracts/%s/sign'%invited['id'],tenant,dict(version=invited['version'],bodySha256=invited['bodySha256']))
    paid=t.post('demo/rent-bills/%s/pay'%signed['bills'][0]['id'],tenant,
                dict(requestId=key(),expectedPaidFen=payable,expectedDepositCredit=True))
    assert paid['status']=='ACTIVE'
    return paid
