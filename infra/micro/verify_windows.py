"""Reconcile isolated page evidence without reading message texts, codes or profile values."""
import json
import re
import sys
from collections import Counter
from pathlib import Path

import lab
import runner
from checkpoint import EVIDENCE
from verify_roles import rows, one, value

ROOT = EVIDENCE.parent / '06' / 'windows'


def check_case(test, user, kind, subject):
    state = value('trade', """SELECT status FROM support_case WHERE id=%s AND reporter_user_id=%s
        AND subject_type=%s AND subject_id=%s""", test['caseId'], user, kind, subject)
    assert state in ('OPEN','CLOSED')
    return {'id':test['caseId'], 'kind':kind, 'status':state, 'subject':subject, 'reporter':user}


def community(test):
    _, reader, author = test['identities']
    pid, cid, thread = test['postId'], test['commentId'], test['conversationId']
    assert one('promotion', "SELECT author_user_id,status FROM community_post WHERE id=%s",pid)==(author,'HIDDEN')
    assert one('promotion', """SELECT author_user_id,deleted FROM community_post_comment
        WHERE id=%s AND post_id=%s""",cid,pid)==(reader,1)
    for table in ('community_post_like','post_favorite'):
        assert not value('promotion',f"SELECT COUNT(*) FROM {table} WHERE user_id=%s AND post_id=%s",reader,pid)
    assert not value('promotion',"SELECT COUNT(*) FROM community_comment_like WHERE comment_id=%s AND user_id=%s",cid,author)
    assert not value('promotion',"SELECT COUNT(*) FROM user_follow WHERE follower_user_id=%s AND followed_user_id=%s",reader,author)
    assert one('message',"""SELECT user_low,user_high,low_scope,high_scope FROM conversation
        WHERE id=%s""",thread)==(min(reader,author),max(reader,author),'PERSONAL','PERSONAL')
    messages = rows('message',"""SELECT m.id,m.sender_user_id,s.post_id FROM consultation_message m
        LEFT JOIN message_post_share s ON m.id=s.message_id WHERE m.conversation_id=%s ORDER BY m.id""",thread)
    assert [(who,card) for _,who,card in messages]==[(reader,None),(author,None),(reader,pid),(reader,None)]
    cursors = dict(rows('message','SELECT user_id,message_id FROM chat_read_cursor WHERE conversation_id=%s',thread))
    assert cursors[reader]==messages[1][0] and cursors[author]==messages[3][0]
    return dict(post=pid, hidden=True, removedComment=cid, activeReactions=0, followed=False,
                conversation=thread, messages=[m[0] for m in messages], sharedCards=1, readOffsets=cursors,
                socket=test['socketEvents'], case=check_case(test,reader,'POST',pid))


def booking(test):
    owner,tenant = test['identities'][:2]
    record = test['statuses'][-1]
    bid = record['id']
    expired = 'expiry' in test
    assert record['status']==('EXPIRED' if expired else 'CANCELLED')
    status,version,rid = one('trade',"""SELECT status,version,arrival_reservation_id FROM booking WHERE id=%s
          AND owner_user_id=%s AND tenant_user_id=%s AND source_json IS NOT NULL""",bid,owner,tenant)
    assert (status,version)==(record['status'],record['version'])
    assert value('trade',"SELECT status FROM booking_reschedule WHERE booking_id=%s",bid)=='ACCEPTED'
    ops = Counter(dict(rows('trade',"""SELECT action,COUNT(*) FROM operation_event WHERE subject_type='BOOKING'
                                AND subject_id=%s GROUP BY action""",bid)))
    expected = Counter(CREATE=1,RESCHEDULE=1,ACCEPT=1,RESCHEDULE_REQUEST=3,RESCHEDULE_WITHDRAWN=1,
                       RESCHEDULE_REJECTED=1,RESCHEDULE_ACCEPTED=1)
    expected.update({'PAYMENT_TIMEOUT':1} if expired else {'SIMULATED_PAY':1,'CANCEL':1})
    assert {k:v for k,v in ops.items() if k!='MQ_TIMEOUT_CHECK'}==expected
    assert value('trade',"SELECT state FROM funds_job WHERE operation_id=%s",'RELEASE_'+str(rid))=='DONE'
    amount,hold,release = one('wallet',"""SELECT w.amount_fen,w.reserve_transaction_id,w.release_transaction_id
            FROM wallet_reservation w JOIN wallet_account a ON a.id=w.account_id WHERE w.id=%s
            AND w.status='RELEASED' AND w.purpose='ARRIVAL_REWARD' AND a.owner_user_id=%s""",rid,owner)
    assert amount==test['wallets']['before']['availableFen']-test['wallets']['afterAccept']['availableFen']
    movements = rows('wallet',"""SELECT t.id,t.kind,COUNT(*),SUM(e.delta_fen) FROM wallet_transaction t
        JOIN wallet_entry e ON e.transaction_id=t.id WHERE t.id IN (%s,%s) GROUP BY t.id ORDER BY t.id""",hold,release)
    assert movements==((hold,'RESERVE',2,0),(release,'RELEASE',2,0))
    deposits = rows('trade',"""SELECT kind,amount_fen FROM deposit_transaction WHERE booking_id=%s ORDER BY id""",bid)
    entries = rows('trade',"""SELECT kind,amount_fen,gross_fen FROM personal_entry
        WHERE user_id=%s AND booking_id=%s AND origin='DEPOSIT' ORDER BY id""",tenant,bid)
    if expired:
        assert deposits==entries==()
        assert value('trade',"""SELECT COUNT(*) FROM booking WHERE id=%s AND status_changed_at>=payment_deadline""",bid)==1
    else:
        assert deposits==( ('PAY',5000), ('REFUND',5000) )
        assert entries==( ('PAY',-5000,5000), ('REFUND',5000,5000) )
    notices,seen=one('message',"""SELECT COUNT(*),COUNT(read_at) FROM business_notice_entry
        WHERE booking_id=%s AND user_id=%s""",bid,tenant)
    assert notices>0
    result=dict(booking=bid, status=status, version=version, events=ops, notices=notices, read=seen,
                reservation=rid, amountFen=amount, hold=hold, released=release, balanced=True,
                deposits=deposits, personalEntries=entries, releaseObservedMs=test.get('releaseObservedMs'))
    if test.get('caseId'):
        assert seen>=1
        result['case']=check_case(test,tenant,'BOOKING',bid)
    if ops['MQ_TIMEOUT_CHECK'] or expired:
        log=(lab.LOCAL/'test'/'logs'/'trade.log').read_text('utf8',errors='ignore')
        result['broker']=re.findall(r'BOOKING_TIMEOUT_RECEIVED id=([A-Za-z0-9_-]+) key=BOOKING_'+str(bid)+r'\s',log)
        assert result['broker'] and ops['MQ_TIMEOUT_CHECK']>=1
    return result


def audit(folder):
    runner.check()
    assert re.fullmatch('web_[0-9a-f]{14}',folder)
    source=ROOT/folder/'summary.json'
    data=json.loads(source.read_text('utf8'))
    proof=community(data) if 'postId' in data else booking(data)
    proof.update(source=folder,uiPassed=bool(data.get('passed')),apiResponses=data['apiResponses'],
                 checks=len(data['checks']),databaseChecked=True)
    lab.write_json(source.with_name('database.json'),proof)
    print(folder,'db OK',proof.get('booking',proof.get('post')),proof.get('status','hidden'),proof['uiPassed'])


if __name__=='__main__':
    if not __debug__:raise RuntimeError('Enable checks')
    for item in sys.argv[1:]:audit(item)
