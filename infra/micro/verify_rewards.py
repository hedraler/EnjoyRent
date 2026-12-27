from trade_test import *
from verify_cases import report,close
from verify_rent import all_lines
import sys
def verify(env):
    t=TestLab(env)
    rent=json.loads((t.out/('rent-'+env+'.json')).read_text())
    bid=rent['booking']
    rewards=t.call(f'bookings/{bid}/rewards')
    assert len(rewards) in (1,2)
    deal=next(row for row in rewards if row['kind']=='DEAL_REWARD')
    rid=deal['id']
    def current():return t.call('admin/rewards?id='+str(rid),'admin')['items'][0]
    path='rewards/'+str(rid)
    t.post('admin/'+path+'/review','owner',dict(action(deal),approve=True),403)
    if current()['status']=='WAITING':
        item=current()
        t.post(path+'/dispute','tenant',action(item))
        t.post(path+'/dispute','tenant',action(item))
    item=current()
    assert item['status']=='DISPUTED'
    assert t.alter("UPDATE reward_claim SET eligible_at=NOW(3)-INTERVAL 1 MINUTE WHERE booking_id=%s AND status='DISPUTED'",bid)>=1
    time.sleep(9)
    assert current()['status']=='DISPUTED'
    t.post('admin/'+path+'/review','admin',dict(action(item),approve=True))
    assert t.value("SELECT TIMESTAMPDIFF(HOUR,UTC_TIMESTAMP(3),eligible_at) FROM reward_claim WHERE id=%s",rid)==47
    (t.drill/'lost-post-reply').touch()
    assert t.alter("UPDATE reward_claim SET eligible_at=NOW(3)-INTERVAL 1 MINUTE WHERE booking_id=%s AND status='WAITING'",bid)==len(rewards)
    wait_for(lambda:t.value("SELECT count(*) FROM reward_claim WHERE booking_id=%s AND status='SETTLED'",bid)==len(rewards),45)
    assert not (t.drill/'lost-post-reply').exists()
    assert t.value("SELECT SUM(tries) FROM funds_job WHERE reward_id IN (SELECT id FROM reward_claim WHERE booking_id=%s)",bid)>=1
    assert t.reconcile()
    item=current()
    assert item['grossFen']==100000 and item['feeFen']==600 and item['netFen']==99400
    reverse=dict(action(item),approve=True)
    t.post('admin/'+path+'/reverse','admin',reverse,409)
    request=t.post('support-cases',body=report('REWARD',rid))
    cid=close(t,request)
    t.post('admin/'+path+'/reverse','admin',reverse)
    t.post('admin/'+path+'/reverse','admin',reverse)
    assert current()['reversed']
    assert t.reconcile()
    assert t.sql('wallet',"SELECT COUNT(*) FROM wallet_transaction WHERE operation_key IN (%s,%s,%s,%s)",
         f'REWARD_{rid}_NET',f'REWARD_{rid}_FEE',f'REVERSE_{rid}_NET',f'REVERSE_{rid}_FEE')==((4,),)
    wait_for(lambda:t.value("SELECT COUNT(*) FROM personal_entry WHERE original_key IN (%s,%s)",f'REWARD_{rid}_NET',f'REWARD_{rid}_FEE')==3)
    for role in ['owner','creator']:
        lines=all_lines(t,role,'&origin=WALLET')
        group=[l for l in lines if l['reference'] in (f'REWARD_{rid}_NET',f'REWARD_{rid}_FEE',f'REVERSE_{rid}_NET',f'REVERSE_{rid}_FEE')]
        assert sum(r['amountFen'] for r in group)==0 and any(r['kind']=='REVERSAL' for r in group)
    assert t.value("SELECT count(*) FROM reward_reversal WHERE reward_id=%s",rid)==1
    iid=rent['intent']
    info=t.call('intents/'+str(iid))
    assert info['status']=='ACTIVE'
    t.post('admin/intents/'+str(iid)+'/end','admin',action(info))
    wait_for(lambda:t.select(rent['unit'])!=None)
    t.store('rewards',booking=bid,reward=rid,appeal=cid,arrivalAndDeal=len(rewards),fee=600,net=99400,
            duplicateReversals=0,reversalBalanced=True,unitReleased=True)
if __name__=='__main__':verify(sys.argv[1])
