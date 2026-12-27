"""Reconcile the three isolated data sets independently. No legacy DB, writes or cross-schema SQL."""
from collections import Counter
from datetime import datetime, timezone
import hashlib
import json
import sys

import checkpoint
import lab
import runner
from verify_restore import conservation


class Audit:
    def __init__(self, env):
        if env not in ('dev','test','exercise_after'):
            raise ValueError('Expected a local deployment')
        self.env = env

    def sql(self, domain, query):
        runner.check()
        assert domain in lab.SERVICES and query.lstrip().upper().startswith('SELECT')
        with lab.audit_connection(self.env,domain) as db, db.cursor() as cur:
            cur.execute('START TRANSACTION READ ONLY')
            cur.execute(query)
            return cur.fetchall()

    def trade(self, query):
        return self.sql('trade',query)

    def personal(self):
        # Independent reconstruction from source facts, including neutral changes of purpose.
        expected = []
        escrow = 0
        for i, kind, amount, booking, tenant, owner, key, at in self.trade("""
            SELECT d.id,d.kind,d.amount_fen,d.booking_id,b.tenant_user_id,b.owner_user_id,d.operation_key,d.created_at
            FROM deposit_transaction d JOIN booking b ON b.id=d.booking_id"""):
            delta = -amount if kind == 'PAY' else amount if kind == 'REFUND' else 0
            expected.append(('DEPOSIT',i,tenant,kind,delta,0,0,booking,None,amount,0,0,None,key,None,at))
            escrow += amount if kind == 'PAY' else -amount
            if kind in ('COMPENSATE','RENT_CREDIT'):
                expected.append(('DEPOSIT',i,owner,kind,amount,0,0,booking,None,amount,0,0,None,key,None,at))
        for i, bill, tenant, owner, amount, credit, discount, paid, coupon, booking, at in self.trade("""
            SELECT p.id,p.bill_id,p.tenant_user_id,p.owner_user_id,p.amount_fen,p.credit_fen,
                   p.coupon_discount_fen,p.paid_fen,p.coupon_id,i.booking_id,p.created_at
            FROM rent_payment p JOIN rent_bill b ON b.id=p.bill_id JOIN lease_contract c ON c.id=b.contract_id
            JOIN lease_intent i ON i.id=c.intent_id"""):
            assert paid+credit+discount == amount
            for uid,delta in ((tenant,-paid),(owner,paid)):
                expected.append(('RENT',i,uid,'RENT_PAYMENT',delta,0,0,booking,bill,amount,credit,discount,
                                 coupon if uid==tenant else None,'RENT_'+str(i),None,at))
        grouped = {}
        for i, uid, kind, key, bucket, delta, at in self.sql('wallet',"""
            SELECT t.id,a.owner_user_id,t.kind,t.business_key,e.bucket,e.delta_fen,t.created_at
            FROM wallet_entry e JOIN wallet_account a ON a.id=e.account_id
            JOIN wallet_transaction t ON t.id=e.transaction_id WHERE a.account_type='USER'"""):
            grouped.setdefault((i,uid,kind,key,at), Counter())[bucket] += delta
        for (i,uid,kind,key,at), entries in grouped.items():
            av, fr = entries['AVAILABLE'],entries['FROZEN']
            original = 'REWARD_'+key[len('REVERSE_'):] if kind=='REVERSAL' and key.startswith('REVERSE_') else None
            expected.append(('WALLET',i,uid,kind,av+fr,av,fr,None,None,None,0,0,None,key,original,at))
        actual = self.trade("""
            SELECT origin,ref_id,user_id,kind,amount_fen,available_delta,frozen_delta,booking_id,bill_id,
                   gross_fen,credit_fen,discount_fen,coupon_id,ref_key,original_key,happened_at FROM personal_entry""")
        missing = Counter(expected) - Counter(actual)
        extra = Counter(actual) - Counter(expected)
        if missing or extra:
            raise ValueError((self.env,'personal differences',len(missing),len(extra),
                              [(row[0],row[1],row[3]) for row in list(missing)[:5]]))
        held = self.trade("""SELECT p.booking_id,b.status,p.amount_fen FROM booking_payment p
                    JOIN booking b ON p.booking_id=b.id WHERE p.status='PAID' ORDER BY p.booking_id""")
        assert escrow == sum(v[2] for v in held)
        assert sum(v[4] for v in actual if v[0]=='DEPOSIT') + escrow == 0
        assert sum(v[4] for v in actual if v[0]=='RENT') == 0
        assert all(r[4]==0 for r in actual if r[0]=='WALLET' and r[3] in ('RESERVE','RELEASE'))
        checksum = hashlib.sha256(json.dumps(sorted(actual), default=str).encode()).hexdigest()
        return dict(entries=len(actual),sha256=checksum, escrowFen=escrow, escrow=held,
                    byOrigin=Counter(v[0] for v in actual),matched=len(expected),differences=0)

    def audit(self):
        counts = conservation(self)
        detail = self.personal()
        pending = {
            'funds': "SELECT COUNT(*) FROM funds_job WHERE state<>'DONE'",
            'inventory': 'SELECT COUNT(*) FROM inventory_link WHERE applied<>revision',
            'attempts': "SELECT COUNT(*) FROM trade_attempt WHERE state NOT IN ('DONE','VOID')",
            'coupons': "SELECT COUNT(*) FROM coupon_claim WHERE status='PROCESSING'",
            'control': 'SELECT COUNT(*) FROM coupon_control',
            'invalidClaim': """SELECT COUNT(*) FROM coupon_claim q LEFT JOIN user_coupon u ON u.claim_id=q.claim_id
                WHERE CASE WHEN q.status='SUCCESS' THEN u.id IS NULL OR q.coupon_id<>u.id OR u.tenant_user_id<>q.tenant_user_id
                         OR u.campaign_id<>q.campaign_id ELSE u.id IS NOT NULL END""",
            'redemption': """SELECT COUNT(*) FROM user_coupon u LEFT JOIN rent_payment p ON p.coupon_id=u.id
                WHERE (u.used_at IS NULL)<>(p.id IS NULL) OR u.tenant_user_id<>p.tenant_user_id
                OR u.owner_user_id<>p.owner_user_id OR p.coupon_discount_fen>u.discount_fen""",
        }
        counts.update({name:self.trade(sql)[0][0] for name,sql in pending.items()})
        assert not any(counts.values()), counts
        return dict(time=datetime.now(timezone.utc).isoformat(), issues=counts, personal=detail)


if __name__=='__main__':
    for env in sys.argv[1:] or ('dev','test','exercise_after'):
        result=Audit(env).audit()
        lab.write_json(checkpoint.EVIDENCE.parent / '06' / ('balance-'+env+'.json'),result)
        print(env, result['personal'], 'checks', len(result['issues']))
