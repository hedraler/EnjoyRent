from trade_test import *
from verify_housing import upload
import sys

def report(kind,subject,**extra):
    body=dict(subjectType=kind,subjectId=subject,reason='页面信息与实际核验记录存在差异，请复核。',evidenceFileIds=[],requestId=key())
    return dict(body,**extra)
def close(t,case):
    cid=case['id']
    path=f'admin/support-cases/{cid}/resolve'
    body=dict(version=case['version'],resolution='已查阅对应材料并完成独立核查，请查看本次处理结果。')
    t.post(path,'owner',body,403)
    t.post(path,'admin',body)
    t.post(path,'admin',body,409)
    assert t.call('me/support-cases/'+str(cid))['status']=='CLOSED'
    wait_for(lambda:t.sql('message',"SELECT count(*) FROM business_notice_entry WHERE subject_type='CASE' AND subject_id=%s AND user_id=%s",
                         cid,t.user('tenant'))==((1,),))
    assert any(r.get('caseId')==cid for r in t.call('me/business-notices')['items'])
    return cid

def test(env):
    t=TestLab(env)
    for path in ['bookings','intents','contracts','rewards','support-cases']:
        t.call('admin/'+path,'admin')
    token=lambda role:t.people[role]['accessToken']
    own=upload(t.client,token('tenant'),'LEASE_EVIDENCE')
    other=upload(t.client,token('owner'),'LEASE_EVIDENCE')
    path='support-cases'
    t.post(path,body=report('PROPERTY',1,unitId=2),status=404)
    t.post(path,body=report('PROPERTY',1,unitId=1,evidenceFileIds=[other]),status=400)
    t.post(path,body=report('PROPERTY',1,unitId=1,evidenceFileIds=[own,own]),status=400)
    t.post(path,body=report('POST',2,unitId=2),status=400)
    t.post(path,body=report('POST',900000000),status=404)
    t.post(path,body=report('BOOKING',900000000),status=404)
    args=report('PROPERTY',1,unitId=1,evidenceFileIds=[own])
    with ThreadPoolExecutor(4) as pool:
        results=list(pool.map(lambda i:t.post(path,body=args),range(4)))
    item=results[0]
    assert all(r['id']==item['id'] for r in results) and item['unitId']==1
    t.post(path,body=dict(args,subjectId=2),status=409)
    receipt='me/support-cases/'+str(item['id'])
    t.call(receipt,'creator',status=404)
    t.call('files/'+str(own)+'/content','owner',status=404)
    assert t.call(receipt)['evidenceFileIds']==[own]
    post=t.post(path,body=report('POST',2))
    assert not t.call('admin/support-cases?id='+str(item['id']),'admin')['items'][0]['reviewBlocked']
    home=8
    anchor='owner/properties/'+str(home)
    row=t.call(anchor,'owner')
    if row['published']:
        row=t.call(anchor+'/publication','owner',dict(version=row['version'],published=False),'PUT')
    try:
        t.post(path,body=report('PROPERTY',home),status=404)
    finally:
        updated=t.call(anchor,'owner')
        t.call(anchor+'/publication','owner',dict(version=updated['version'],published=True),'PUT')
    closed=[close(t,row) for row in (item,post)]
    assert t.post(path,body=args)['id']==item['id']
    assert t.value("SELECT count(*) FROM support_case WHERE request_id=%s",args['requestId'])==1
    t.store('cases',closed=closed,hiddenDenied=True,duplicate=4,crossAccount='denied')

if __name__=='__main__':test(sys.argv[1])
