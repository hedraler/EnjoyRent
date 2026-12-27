"""Kill only an owned demo process after the wallet commit, before the trade transaction."""
import sys,requests
from trade_test import *

def verify(env):
    t=TestLab(env)
    before=t.wallet()
    _,visit=t.book(offset=12)
    bid=visit['id']
    marker=t.drill/'after-reserve'
    observed=t.drill/'after-reserve.observed'
    if observed.exists():observed.rename(t.drill/('observed-'+key()))
    marker.touch(exist_ok=False)
    record=runner.path(env,'trade')
    old=runner.owned(record).pid
    start=time.monotonic()
    with ThreadPoolExecutor(1) as pool:
        submitted=pool.submit(t.post,'bookings/%s/accept'%bid,'owner',action(visit),(500,502,503,504))
        wait_for(observed.exists,15)
        op=t.value("SELECT operation_id FROM trade_attempt WHERE state='PREPARE' AND scope_key=%s",'ACCEPT:'+str(bid))
        assert t.wallet()['frozenFen']==before['frozenFen']+visit['source']['arrivalFen']
        assert t.sql('property','SELECT phase FROM unit_decision WHERE operation_id=%s',op)==(('HELD',),)
        runner.check()
        runner.stop(record)
        try:
            try:submitted.result()
            except requests.RequestException:pass
            assert t.value("SELECT status FROM booking WHERE id=%s",bid)=='REQUESTED'
            assert t.wallet()['frozenFen']==before['frozenFen']+visit['source']['arrivalFen']
        finally:runner.start(env,'trade')
    new=runner.owned(record).pid
    assert new!=old
    wait_for(lambda:t.value("SELECT state FROM trade_attempt WHERE operation_id=%s",op)=='VOID',75)
    elapsed=time.monotonic()-start
    assert t.sql('property','SELECT phase FROM unit_decision WHERE operation_id=%s',op)==(('RELEASED',),)
    assert t.wallet()['frozenFen']==before['frozenFen'] and t.wallet()['availableFen']==before['availableFen']
    assert t.value("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=%s AND action='ACCEPT'",bid)==0
    result=t.accept(visit)
    assert result['status']=='ACCEPTED'
    assert t.value("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=%s AND action='ACCEPT'",bid)==1
    t.cancel(result)
    wait_for(lambda:t.wallet()['frozenFen']==before['frozenFen'])
    assert t.reconcile()
    t.store('crash',tradePids=[old,new],booking=bid,operation=op,amount=visit['source']['arrivalFen'],
            compensationSeconds=round(elapsed,3),aborted='VOID',inventory='RELEASED',acceptedOnce=True,balanced=True)
    print('PASS',env,'crash',bid,elapsed)
if __name__=='__main__':verify(sys.argv[1])
