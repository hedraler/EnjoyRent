"""Pre-traffic equality, revocation at two different boundaries and post-cutover writes."""
import sys
from trade_test import TestLab,wait_for,action,key
from verify_coupons import publish,claim
from verify_social import history
from verify_housing import upload
from cutover import OUTPUT
import checkpoint, lab, runner, time, json


def fixture():
    if not (OUTPUT/'recovery-before.json').exists():raise RuntimeError('Verify recovery point before writes')
    return TestLab('exercise')


def save(t,case,**items):
    lab.write_json(OUTPUT/(case+'.json'),dict(steps=t.client.out,**items))
    for actor in t.people.values():t.client.logout(actor['refreshToken'])


def compare():
    t=fixture()
    src=checkpoint.read()['tables']
    def data(table):
        v=src[table]
        return [dict(zip(v['columns'],row,strict=True)) for row in v['rows']]
    history(t.client,t.people['owner'],t.people['creator'])
    notices=data('business_notice_entry')
    users={}
    for who in t.people:
        uid=t.user(who)
        records=[r for r in notices if r['user_id']==uid]
        records.sort(key=lambda r:(r['created_at'],r['notice_id']),reverse=True)
        inbox=t.call('me/business-notices?size=50',who)
        total=sum(row['read_at'] is None for row in records)
        assert inbox['total']==len(records) and inbox['unreadTotal']==total
        assert [(i['id'],bool(i['readAt'])) for i in inbox['items']]==[(r['notice_id'],bool(r['read_at'])) for r in records]
        unread=t.call('me/unread-counts',who)
        activities=sum(r['recipient_user_id']==uid and r['read_at'] is None for r in data('social_notification'))
        assert total+activities==unread['notifications']
        chat={r['id'] for r in data('conversation') if (r['user_low']==uid and r['low_scope']=='PERSONAL') or (r['user_high']==uid and r['high_scope']=='PERSONAL')}
        unread_chat={r['subject_id'] for r in data('notification') if r['user_id']==uid and
                    r['subject_type']=='CONVERSATION' and r['read_at'] is None}
        assert len(chat & unread_chat)==unread['messages']
        users[who]=dict(business=len(records),businessUnread=total,activityUnread=activities,chatUnread=unread['messages'])
    assert t.call('bookings/1')['status']=='CANCELLED'
    assert t.wallet()['availableFen']==200000 and t.wallet()['frozenFen']==0 and t.reconcile()
    assert t.call('me/coupons')['total']==1
    assert t.call('me/transactions')['total']>=2
    assert t.call('properties/1/units/1/posts')['items']
    assert t.call('admin/operation-events','admin')['total']==len(data('operation_event'))
    old=json.loads((checkpoint.EVIDENCE/'base-http.json').read_text('utf8'))
    comparisons={}
    for path in sorted(OUTPUT.glob('exercise-http*.json')):
        stats=json.loads(path.read_text('utf8'))
        checks={k:stats[k]==old[k] for k in ('roles','auth','searchIds')}
        if not all(checks.values()):raise RuntimeError('HTTP mismatch '+str(checks))
        assert all(c['failures']==0 for c in stats['cases'].values())
        comparisons[path.stem]=checks
    outbox={}
    for v in data('domain_event_outbox'):
        outbox[v['status']]=outbox.get(v['status'],0)+1
    save(t,'migration-parity',users=users,compared=comparisons,originalEvents=outbox,booking='CANCELLED',
         historicalCouponCount=1,availableFen=200000,netFen=0)

def revocation():
    t=fixture()
    def balance():
        wallet=t.wallet()
        return [wallet['availableFen'],wallet['frozenFen']]
    starting=balance()
    live=t.sql('promotion',"SELECT id,unit_id,version FROM cooperation WHERE status='ACTIVE' AND id<=7 ORDER BY id DESC")
    if len(live)<2:raise RuntimeError('No synthetic offers left for this rehearsal')
    evidence=[]
    for index,(cid,unit,version) in enumerate(live[:2]):
        payload,b=t.book(unit,9+index)
        bid=b['id']
        saved=t.value('SELECT source_json FROM booking WHERE id=%s',bid)
        assert b['source']['postId']==unit
        amount=b['source']['arrivalFen']
        if index:
            b=t.accept(b)
            assert b['status']=='ACCEPTED' and b['arrivalReservationId']
            assert balance()==[starting[0]-amount,starting[1]+amount]
        t.post('cooperations/'+str(cid)+'/revoke','owner',dict(version=version,reason='演练授权撤销'))
        t.call('posts/'+str(unit),status=404)
        if not index:
            t.post(f'bookings/{bid}/accept','owner',action(b),409)
            assert t.call(f'bookings/{bid}')['status']=='REQUESTED'
            wait_for(lambda:t.value("SELECT count(*) FROM trade_attempt WHERE scope_key=%s AND state='VOID'",'ACCEPT:'+str(bid)))
        else:
            assert t.call(f'bookings/{bid}')['status']=='ACCEPTED'
            assert balance()==[starting[0]-amount,starting[1]+amount]
            b=t.pay(b)
            assert b['paymentStatus']=='PAID'
        assert t.value('SELECT source_json FROM booking WHERE id=%s',bid)==saved
        result=t.cancel(b)
        assert result['status']=='CANCELLED'
        wait_for(lambda:balance()==starting)
        assert t.reconcile()
        entries=t.read('SELECT kind,amount_fen FROM deposit_transaction WHERE booking_id=%s ORDER BY id',bid)
        assert entries==(() if not index else (('PAY',5000),('REFUND',5000)))
        assert t.post('bookings',body=payload)['id']==bid
        _,ordinary=t.book(unit,12+index,False)
        assert not ordinary.get('source')
        t.cancel(ordinary)
        evidence.append(dict(booking=bid,unit=unit,cooperation=cid,point='accepted' if index else 'requested',
                             newBooking=ordinary['id'],newAttribution=False,sourceUnchanged=True,entries=entries,
                             frozenFen=amount if index else 0,finalBalance=balance(),action=200 if index else 409))
    save(t,'attribution',before=starting,after=balance(),cases=evidence)

def writes():
    t=fixture()
    before=t.wallet()
    t.topup()
    after=t.wallet()
    assert after['availableFen']>before['availableFen'] and after['frozenFen']==before['frozenFen']
    pic=upload(t.client,t.people['tenant']['accessToken'],'PUBLIC_IMAGE')
    card=t.post('posts',body=dict(title='回退演练 采光与绿植',body='合成样本，朝南窗台适合种植薄荷。',
             photoFileIds=[pic],province='浙江省',city='杭州市',district='西湖区'))
    pid=card['id']
    t.call('favorites/'+str(pid),method='PUT')
    assert pid in [r['id'] for r in t.call('favorites')['items']]
    t.call('favorites/'+str(pid),method='DELETE')
    assert pid not in [r['id'] for r in t.call('favorites')['items']]
    # Remove one pre-cutover relationship and ensure a real DELETE is included in the difference.
    creator=t.user('creator')
    assert t.sql('promotion','SELECT count(*) FROM user_follow WHERE follower_user_id=%s AND followed_user_id=%s',t.user('tenant'),creator)==((1,),)
    t.call(f'users/{creator}/follow',method='DELETE')
    assert not t.sql('promotion','SELECT 1 FROM user_follow WHERE follower_user_id=%s AND followed_user_id=%s',t.user('tenant'),creator)
    start=time.perf_counter()
    wait_for(lambda:any(i['id']==pid for i in t.call('posts?q=绿植')['items']))
    search_ms=round((time.perf_counter()-start)*1000,2)
    conversation=t.post('conversations',body=dict(contextType='USER',contextId=creator))
    path='conversations/'+str(conversation['id'])+'/messages'
    msg=dict(requestId=key(),body='演练 消息记录 通过网关发送')
    assert t.post(path,body=msg) is None
    check_writes(t,search_ms,after['availableFen']-before['availableFen'])

def check_writes(t,elapsed=None,added=None):
    posts=t.sql('promotion',"SELECT id,photo_ids_json FROM community_post WHERE author_user_id=%s AND title='回退演练 采光与绿植'",t.user('tenant'))
    assert len(posts)==1
    pid,photos=posts[0]
    assert pid in [item['id'] for item in t.call('posts?q=绿植')['items']]
    assert not t.sql('promotion','SELECT 1 FROM post_favorite WHERE user_id=%s AND post_id=%s',t.user('tenant'),pid)
    assert not t.sql('promotion','SELECT 1 FROM user_follow WHERE follower_user_id=%s AND followed_user_id=%s',t.user('tenant'),t.user('creator'))
    entries=t.sql('message',"SELECT id,conversation_id,request_id,body FROM consultation_message WHERE sender_user_id=%s AND body='演练 消息记录 通过网关发送'",t.user('tenant'))
    assert len(entries)==1
    mid,cid,request,body=entries[0]
    path=f'conversations/{cid}/messages'
    assert t.post(path,body=dict(requestId=request,body=body)) is None
    for role in ('tenant','creator'):
        assert [m['id'] for m in t.call(path,role)['items'] if m['id']==mid]==[mid]
    assert t.sql('message','SELECT id FROM consultation_message WHERE sender_user_id=%s AND request_id=%s',t.user('tenant'),request)==((mid,),)
    credit=t.sql('wallet',"SELECT amount_fen FROM wallet_transaction WHERE id>4 AND kind='SIMULATED_TOP_UP'")
    assert len(credit)==1 and (added is None or added==credit[0][0]) and t.reconcile()
    save(t,'write-set',post=pid,photo=json.loads(photos)[0],searchMs=elapsed,conversation=cid,message=mid,
         resumed=elapsed is None,deletedRelationship=[t.user('tenant'),t.user('creator')],addedFen=credit[0][0])

def drain():
    t=fixture()
    def pending():
        return {service:t.sql(service,"SELECT count(*) FROM domain_event_outbox WHERE status='PENDING' AND (deliver_at IS NULL OR deliver_at<=UTC_TIMESTAMP(3)) AND schema_version=2")[0][0]
                for service in lab.SERVICES}
    wait_for(lambda:not sum(pending().values()))
    wait_for(lambda:t.value("SELECT count(*) FROM funds_job WHERE state!='DONE'")==0)
    wait_for(lambda:t.value("SELECT count(*) FROM trade_attempt WHERE state NOT IN ('VOID','DONE')")==0)
    wait_for(lambda:t.value("SELECT count(*) FROM inventory_link WHERE revision<>applied")==0)
    wait_for(lambda:t.value("SELECT count(*) FROM booking_outbox WHERE sent=0")==0)
    assert t.reconcile()
    events={}
    for name in lab.SERVICES:
        rows=t.sql(name,"SELECT schema_version,status,count(*) FROM domain_event_outbox GROUP BY schema_version,status")
        events[name]=dict(status=rows,receipts=t.sql(name,"SELECT count(*) FROM event_receipt")[0][0])
    rows=t.read("SELECT id,status,arrival_reservation_id FROM booking ORDER BY id")
    coupons=t.read("SELECT id,total,remaining FROM coupon_campaign ORDER BY id")
    wait_for(lambda:t.value('SELECT count(*) FROM coupon_claim WHERE status NOT IN ("SUCCESS","FAILED")')==0)
    for cid,total,remaining in coupons:
        assert total-remaining==t.value("SELECT count(*) FROM user_coupon WHERE campaign_id=%s",cid)
    assert t.value('SELECT COUNT(*) FROM rent_payment WHERE amount_fen<>paid_fen+credit_fen+coupon_discount_fen')==0
    balance=t.wallet()
    save(t,'quiescent',outbox=events,bookings=rows,coupons=coupons,frozenFen=balance['frozenFen'],
         availableFen=balance['availableFen'],netFen=0,pending=pending())

if __name__=='__main__':
    {'compare':compare,'revoke':revocation,'writes':writes,'resume':lambda:check_writes(fixture()),'drain':drain}[sys.argv[1]]()
