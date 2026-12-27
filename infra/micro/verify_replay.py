"""Loss of authorities, stopped consumer, delayed versions and same-key redelivery on the local broker."""
import lab,runner,uuid,sys,time,broker_progress
from verify_identity import Client
from verify_social import wait_for
from checkpoint import EVIDENCE

def verify(env):
    c=Client(env)
    owner,tenant=c.login('demo_owner'),c.login()
    a,b=owner['accessToken'],tenant['accessToken']
    r=c.request
    def query(service,sql,*args):
        with lab.connect('ms_'+env+'_'+service,autocommit=True) as d,d.cursor() as cur:
            cur.execute(sql,args)
            return cur.fetchall()
    def note(id):
        rows=r('readPage','/api/activity-notifications?category=comments',200,a).json()['data']['items']
        matches=[x for x in rows if x['commentId']==id]
        assert len(matches)<=1
        if matches:return matches[0]
    def stop(name):
        runner.check()
        runner.stop(runner.path(env,name))
    def start(name):
        runner.start(env,name)
    def comment():
        resp=r('write','/api/properties/2/comments',200,b,
            {'body':'测试房间朝向','requestId':str(uuid.uuid4())})
        return resp.json()['data']['id']
    def remove(id):r('delete','/api/properties/2/comments/'+str(id),200,b,method='DELETE')
    def arrived(id):
        activity=note(id)
        if activity and activity['body']:return activity
    cid=comment()
    first=wait_for(lambda:arrived(cid))
    assert first['propertyTitle'] and first['photoFileId']
    r('read','/api/activity-notifications/'+str(first['id'])+'/read',200,a,{})
    stamp=note(cid)['readAt']
    assert stamp
    try:
        stop('promotion')
        partial=note(cid)
        assert not partial['body'] and partial['propertyTitle'] and partial['commentDeleted']
        start('promotion')
        wait_for(lambda:arrived(cid))
        stop('property')
        hidden=note(cid)
        assert not hidden['body'] and not hidden['photoFileId'] and not hidden['propertyTitle']
        start('property')
        wait_for(lambda:arrived(cid))
        stop('message')
        backlogStart=time.perf_counter()
        remove(cid)
        other=comment()
        old=f'CommentChanged_{cid}_1'
        new=f'CommentChanged_{cid}_2'
        wait_for(lambda:query('promotion',"SELECT 1 FROM domain_event_outbox WHERE event_id=%s AND status='SENT'",new))
        assert not query('message',"SELECT 1 FROM event_receipt WHERE source='promotion' AND event_id=%s",new)
        lag=broker_progress.group(env,'message')
        assert lag['pending']>0
        resumed=time.perf_counter()
        start('message')
        ready=time.perf_counter()
        wait_for(lambda:arrived(other))
        wait_for(lambda:query('message',"SELECT 1 FROM event_receipt WHERE source='promotion' AND event_id=%s",new))
        visible=time.perf_counter()
        note1=note(cid)
        assert not note1['body'] and note1['commentDeleted'] and note1['readAt']==stamp
        copy='DelayedVersion_'+uuid.uuid4().hex
        # Replay with the same action key and a new envelope for the old comment state.
        with lab.connect('ms_'+env+'_promotion') as d,d.cursor() as cur:
            cur.execute("""SELECT event_id FROM domain_event_outbox WHERE event_type='PropertyInteraction'
                AND aggregate_id=2 AND payload_json->>'$.commentId'=%s ORDER BY id LIMIT 1""",(str(cid),))
            action=cur.fetchone()[0]
            cur.execute("""UPDATE domain_event_outbox SET status='PENDING',sent_at=NULL
                           WHERE event_id=%s AND schema_version=2 AND status='SENT'""",(action,))
            assert cur.rowcount==1
            cur.execute("""INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,aggregate_id,
                aggregate_version,payload_json,delivery_channel)
                SELECT %s,event_type,schema_version,aggregate_type,aggregate_id,aggregate_version,payload_json,delivery_channel
                FROM domain_event_outbox WHERE event_id=%s AND event_type='CommentChanged' AND aggregate_version=1""",(copy,old))
            assert cur.rowcount==1
            cur.execute('INSERT INTO fact_trace VALUES(%s,%s)',(copy,str(uuid.uuid4())))
            d.commit()
        wait_for(lambda:query('message',"SELECT 1 FROM event_receipt WHERE source='promotion' AND event_id=%s",copy))
        wait_for(lambda:query('promotion',"SELECT 1 FROM domain_event_outbox WHERE event_id=%s AND status='SENT'",action))
        assert query('message','select revision,deleted,body is null from comment_card where comment_id=%s',cid)==((2,1,1),)
        assert query('message','select count(*) from notification_identity where source_event_id=%s','promotion:'+action)==((1,),)
        latest=note(cid)
        assert latest['id']==first['id'] and latest['readAt']==stamp and not latest['body']
        remove(other)
        end=time.perf_counter()+50
        while True:
            runner.check()
            recovery=broker_progress.group(env,'message')
            if not (recovery['pending'] or recovery['inFlight']):break
            if time.perf_counter()>end:raise AssertionError('Consumer lag')
            time.sleep(2)
        cleared=time.perf_counter()
    finally:
        runner.check()
        for name in ('property','promotion','message'):
            if not runner.owned(runner.path(env,name)):start(name)
    for actor in [owner,tenant]:c.logout(actor['refreshToken'])
    lab.write_json(EVIDENCE.parent/'02'/('replay-'+env+'.json'),
        dict(hiddenOnOriginFailure=['property','promotion'],readStable=True,duplicateDeliveries=0,
             versionAfterReplay=2,consumerRestart=True,lateEvent=copy,requests=c.out,
             deleteEvent=new,original=action,backlog=lag,recovered=recovery,
             outageMs=round(1000*(resumed-backlogStart),2),restartMs=round(1000*(ready-resumed),2),
             visibleAfterStartMs=round(1000*(visible-resumed),2),visibleAfterReadyMs=round(1000*(visible-ready),2),
             verifiedDrainedMs=round(1000*(cleared-resumed),2)))
if __name__=='__main__':verify(sys.argv[1])
