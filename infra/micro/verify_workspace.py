"""Reconcile owner workspace and creator balances using local ledgers and the normal gateway."""
from trade_test import *
import sys

def verify(env):
    t=TestLab(env)
    base='owner/workspace/'
    def owner(path):return t.call(base+path,'owner')
    for endpoint in ['overview','offers','notices','requests','intents/tenant-options','intents/property-options']:
        t.call(base+endpoint,status=403)
    t.call('creator/rewards',status=403)
    t.call(base+'overview?day=2','owner',status=400)
    overview=owner('overview')
    assert overview['budget']==t.wallet()
    owner_id=t.user('owner')
    count=t.value("SELECT COUNT(*) FROM booking WHERE status='REQUESTED' AND owner_user_id=%s",owner_id)
    assert count==overview['pendingVisits']==owner('requests')['total']
    bills=t.read("""SELECT COUNT(*),COALESCE(SUM(amount_fen),0) FROM rent_bill b JOIN lease_contract c ON c.id=b.contract_id
            WHERE b.status='PENDING' AND c.status IN ('ACTIVE','ENDED') AND c.owner_user_id=%s""",owner_id)[0]
    assert (overview['bills']['pendingCount'],overview['bills']['pendingFen'])==bills
    assert len(overview['homes'])==min(3,t.sql('property',"SELECT COUNT(*) FROM rental_property WHERE owner_user_id=%s",owner_id)[0][0])
    offers=owner('offers')
    assert offers['items'] and overview['pendingOffers']==owner('offers?status=PENDING')['total']
    quote=offers['items'][0]
    assert owner('offers/'+str(quote['quote']['id']))==quote
    assert quote['quote']['ownerUserId']==owner_id
    notices=owner('notices')
    scopes={}
    for kind in ['property','tenant']:
        path='intents/'+kind+'-options?size=2'
        first=owner(path)
        again=owner(path+'&snapshotToken='+first['snapshotToken'])
        assert first==again
        t.call(base+path+'&snapshotToken='+key(),'owner',status=410)
        if kind=='tenant':
            expected=t.value('SELECT COUNT(DISTINCT tenant_user_id) FROM lease_intent WHERE owner_user_id=%s',owner_id)
        else:
            expected=t.sql('property',"SELECT COUNT(*) FROM rental_property WHERE owner_user_id=%s",owner_id)[0][0]
        assert first['scopeTotal']==expected
        scopes[kind]=expected
    rewards=t.call('creator/rewards','creator')
    for item in rewards['rewards']['items'][:2]:
        assert t.call('creator/rewards/'+str(item['id']),'creator')==item
    wait_for(lambda:t.call('creator/overview','creator')['stats']['settledNetFen']==rewards['summary']['settledNetFen'])
    creator=t.user('creator')
    assert rewards['summary']['settledNetFen']==t.value("""SELECT COALESCE(SUM(net_fen),0) FROM reward_claim r
             WHERE creator_user_id=%s AND status='SETTLED' AND NOT EXISTS(SELECT 1 FROM reward_reversal WHERE reward_id=r.id)""",creator)
    _,visit=t.book(unit=1,offset=18,attribution=False)
    try:
        assert owner('overview')['pendingVisits']==count+1
        assert owner('visits/'+str(visit['id']))['id']==visit['id']
        assert owner('bookings/'+str(visit['id']))['id']==visit['id']
    finally:t.cancel(visit)
    assert owner('overview')['pendingVisits']==count
    assert t.value("SELECT COUNT(*) FROM booking b LEFT JOIN owner_booking_summary s ON b.id=s.booking_id WHERE s.status IS NULL OR s.version<>b.version OR s.status<>b.status")==0
    t.store('workspace',ownerPending=count,offerCount=offers['total'],bills=[int(x) for x in bills],scopes=scopes,
            creatorTotals=rewards['summary'],bookingVersionsMatched=True)
    print('PASS',env,'workspace',scopes,offers['total'],rewards['summary'])
if __name__=='__main__':verify(sys.argv[1])
