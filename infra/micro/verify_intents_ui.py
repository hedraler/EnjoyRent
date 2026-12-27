"""Real owner filtering with historical authorities partitioned into per-domain synthetic fixtures."""
import json
import lab
from browser_lab import run
from scenario_data import grant_owner, grant_creator, Home, offer
from trade_test import wait_for


def history(t, owner, other, stranger, people, homes, foreign):
    def read(h):
        verified,raw=t.sql('property',"""SELECT p.verified_owner_id,r.snapshot_json FROM rental_property p
            JOIN property_revision r ON p.id=r.property_id AND p.revision_number=r.revision_number
            WHERE p.id=%s AND p.owner_user_id=%s""",h.id,t.user(h.role))[0]
        doc=json.loads(raw)
        for field in ['address','ownershipFileId']:
            doc['input'].pop(field,None)
        return verified,json.dumps(doc,ensure_ascii=False)
    data={h.id:read(h) for h in [*homes,foreign]}
    with lab.connect('ms_test_trade') as db,db.cursor() as c:
        def book(h,renter,unit,at,arrived=True):
            verified,snapshot=data[h.id]
            c.execute("""INSERT INTO booking(unit_id,property_id,owner_user_id,tenant_user_id,verified_owner_id,
                request_id,starts_at,property_snapshot_json,created_at,status,arrived_at)
                VALUES(%s,%s,%s,%s,%s,UUID(),%s,%s,%s,%s,%s)""",
                (unit,h.id,t.user(h.role),renter,verified,at,snapshot,at,'ARRIVED' if arrived else 'REVIEW',at if arrived else None))
            return c.lastrowid
        def intent(h,renter,status,unit=0,at='2025-02-10 10:00:00'):
            unit_id=h.units[unit]
            booking=book(h,renter,unit_id,at)
            confirmed=status in ('ENDED','REVIEW')
            c.execute("""INSERT INTO lease_intent(booking_id,unit_id,tenant_user_id,owner_user_id,status,owner_confirmed,
                  tenant_confirmed,owner_evidence_json,tenant_evidence_json,deadline)
                VALUES(%s,%s,%s,%s,%s,%s,%s,JSON_ARRAY(),JSON_ARRAY(),UTC_TIMESTAMP()+INTERVAL 1 DAY)""",
                (booking,unit_id,renter,t.user(h.role),status,confirmed,confirmed or status=='DRAFT'))
            return c.lastrowid
        assert t.user(homes[0].role)==owner and t.user(foreign.role)==other
        # The pre-column migration and insert/update triggers are tested in verify_status_migration.py.
        old=book(homes[4],people[0],homes[4].units[0],'2025-01-03 08:00:00',False)
        c.execute("UPDATE booking SET status='REVIEW',version=version+1 WHERE id=%s AND owner_user_id=%s",(old,owner))
        c.execute('SELECT status_changed_at FROM booking WHERE id=%s',(old,))
        assert str(c.fetchone()[0])=='2025-01-03 08:00:00'
        for home,guest,state,unit in [(3,5,'ENDED',0),(3,4,'CANCELLED',0),(2,3,'ENDED',0),
            (2,2,'REVIEW',0),(1,0,'ENDED',0),(0,1,'ENDED',1)]:
            intent(homes[home],people[guest],state,unit)
        first=intent(homes[0],people[0],'DRAFT',0,'2025-02-09 10:00:00')
        intent(foreign,stranger,'ENDED')
        db.commit()
    return first


def messages(t,owner,people,visitor,homes,reversed_home,collaboration):
    with lab.connect('ms_test_message') as db,db.cursor() as c:
        def send(peer,sender,home,at,kind=None,context=None):
            assert owner<peer
            landlord=t.user(home.role) if home else 0
            scopes=(owner,'OWNER' if owner==landlord else 'PERSONAL',peer,'OWNER' if peer==landlord else 'PERSONAL')
            c.execute("""INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(%s,%s,%s,%s)
                        ON DUPLICATE KEY UPDATE id=LAST_INSERT_ID(id)""",scopes)
            cid=c.lastrowid
            if home and not kind:kind,context='PROPERTY',home.id
            if kind:c.execute('INSERT IGNORE INTO conversation_context VALUES(%s,%s,%s)',(cid,kind,context))
            c.execute("""INSERT INTO consultation_message(conversation_id,sender_user_id,request_id,body,created_at,
                         context_type,context_id) VALUES(%s,%s,UUID(),'不返回给筛选接口的正文',%s,%s,%s)""",
                         (cid,sender,at,kind,context))
        for peer in people[:4]:send(peer,peer,homes[0],'2025-02-02 09:00:00')
        send(people[0],owner,homes[1],'2025-02-03 09:00:00')
        send(people[0],owner,homes[0],'2025-04-01 08:00:00','COOPERATION',collaboration)
        c.execute("""INSERT INTO consultation_message(conversation_id,sender_user_id,request_id,body,created_at)
            SELECT id,%s,UUID(),'普通闲聊','2025-04-02 08:00:00' FROM conversation WHERE user_low=%s AND user_high=%s
            AND low_scope='OWNER' AND high_scope='PERSONAL'""",(owner,owner,people[0]))
        assert c.rowcount==1
        send(visitor,visitor,homes[1],'2025-03-01 09:00:00')
        send(people[5],people[5],None,'2025-04-01 09:00:00')
        send(people[5],owner,reversed_home,'2025-05-01 09:00:00')
        db.commit()

def review_late(t,owner,tenant,unit):
    rows=t.read("""SELECT b.id,b.status,p.status,b.version FROM booking b JOIN booking_payment p ON p.booking_id=b.id
             WHERE b.owner_user_id=%s AND b.tenant_user_id=%s AND b.unit_id=%s""",owner,tenant,unit)
    assert len(rows)==1
    bid,state,paid,version=rows[0]
    assert (state,paid)==('REVIEW','PAID')
    assert t.value("""SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=%s
        AND action='LATE_CANCEL_REVIEW' AND actor_user_id=%s""",bid,tenant)==1
    checked=t.post('admin/bookings/%s/review'%bid,'admin',dict(version=version,reason='已核对测试预约，双方同意取消并原路退回',
                       outcome='REFUND',evidenceFileIds=[]))
    assert (checked['status'],checked['paymentStatus'])==('CANCELLED','REFUNDED')
    assert t.read('SELECT kind,amount_fen FROM deposit_transaction WHERE booking_id=%s ORDER BY id',bid)==(('PAY',5000),('REFUND',5000))
    assert t.reconcile()
    t.report.update(late=bid,after='REFUNDED',prior=state,paidFen=5000,netFen=0)

def test(t):
    def person(k,display):
        uid=t.add(k)
        t.call('profile',k,dict(displayName=display,bio=''),'PUT')
        return dict(id=uid,username=t.names[k])
    owner=person('host','林青')
    other=person('second','另一位房东')
    labels=['沈女士','林女士','陈女士','周先生','许女士','何先生']
    tenants=[person('guest_'+chr(97+i),name) for i,name in enumerate(labels)]
    stranger=person('outside','仅在其他账号有意向')
    visitor=person('contact','仅咨询')
    grant_creator(t,'guest_a')
    def make(role,name,units,first=True):
        address='文新街道'+name+' 3 幢 201 室'
        title=name+' · '+(units if isinstance(units,str) else units[0])
        housing=grant_owner(t,role,address) if first else None
        return Home(t,role,units,name,title,housing,address)
    homes=[make('host','梧桐里',['东向次卧','东向主卧'])]
    homes.extend(make('host',label,'南向一居',False) for label in ['云栖公寓','青禾里','听雨西庭','河畔里','南园新里','桂雨里'])
    foreign=make('second','外部房源','朝南主卧')
    reverse=make('guest_f','另一身份的房源','仅测试会话上下文')
    homes[5].edit(description='本次草稿样本，房东本人可筛选。')
    homes[4].publication(False)
    proposal=t.post('cooperations','guest_a',offer(homes[0].units[0],100,100))
    people=[p['id'] for p in tenants]
    for pid,label in zip(people,labels,strict=True):
        wait_for(lambda:t.sql('trade','SELECT display_name FROM trade_party WHERE id=%s',pid)==((label,),))
    first=history(t,owner['id'],other['id'],stranger['id'],people,homes,foreign)
    messages(t,owner['id'],people,visitor['id'],homes,reverse,proposal['id'])
    def ref(h):return dict(propertyId=h.id,unitId=h.units[0],community=h.data['community'],name=h.data['units'][0]['name'])
    f=dict(owner=owner,other=other,tenants=tenants,homes=list(map(ref,homes)),foreign=ref(foreign),stranger=stranger,
           first=first,proof=homes[4].data['ownershipFileId'])
    t.report.update(first=first,homeCount=7,tenantCount=6,historical=True)
    try:
        t.browser('owner-intent-filters-live',(24200,),dict(INTENT_FIXTURE=json.dumps(f,ensure_ascii=False),
                                                        INTENT_TEST_PASSWORD=t.secret))
        proto=json.loads((t.proof/'protocol.json').read_text('utf8'))
        net=json.loads((t.proof/'network.json').read_text('utf8'))
        assert all(x['expected']==x['status'] for x in proto)
        assert not any(x['status']>=400 for x in net['records'])
        assert len(t.report['browser']['captures'])==10
        review_late(t,owner['id'],people[1],homes[6].units[0])
        t.report.update(http=len(proto),browserResponses=len(net['records']),both=1,empty=0,byProperty=2,byTenant=2)
    finally:
        for h in [*homes,foreign,reverse]:
            if h.current()['published']:h.publication(False)

if __name__=='__main__':run('owner-intents',test)
