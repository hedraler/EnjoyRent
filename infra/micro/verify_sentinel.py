"""Exercise only the dedicated er-ms-261218 ensemble. No data removal or node shutdown."""
from concurrent.futures import ThreadPoolExecutor
import secrets
import time
from contextlib import contextmanager

import checkpoint
import lab
from redis import Redis, RedisError
import runner
from coupon_bridge import keys
from trade_test import TestLab
from verify_coupons import campaigns, address, publish

NAME = 'er-ms-primary'
PORTS = (18379, 18380, 18381)
OBSERVERS = (28379, 28380, 28381)
ENV = 'test'


def wait(condition, timeout=85):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        runner.check()
        try:
            value = condition()
            if value:
                return value
        except (RedisError, OSError):
            pass
        time.sleep(.35)
    raise TimeoutError(condition.__name__)


def node(port):
    assert port in (*PORTS, *OBSERVERS)
    return Redis(host='127.0.0.1', port=port, socket_timeout=8, socket_connect_timeout=3,
                 db=14 if port in PORTS else 0, password=lab.config()['REDIS_PASSWORD'], decode_responses=True)


def pairwise(data):
    return dict(zip(data[::2], data[1::2]))


class Ensemble:
    def __init__(self):
        assert lab.PROJECT == 'er-ms-261218'
        assert set(lab.SENTINELS) == {('127.0.0.1', p) for p in OBSERVERS}
        names = ('cache-network', 'cache-a', 'cache-b', 'cache-c', 'observer-a', 'observer-b', 'observer-c')
        containers = lab.compose('ps', '--status', 'running', '-q', *names).split()
        assert len(containers) == len(names)
        labels = lab.docker('inspect', '--format',
            '{{index .Config.Labels "com.docker.compose.project"}}/{{index .Config.Labels "com.docker.compose.service"}}',
            *containers).split()
        assert set(labels) == {lab.PROJECT+'/'+n for n in names}
        for p in (*PORTS, *OBSERVERS):
            assert lab.compose('port', 'cache-network', str(p)).strip() == '127.0.0.1:'+str(p)
        self.observers = [node(p) for p in OBSERVERS]
        self.data = {p:node(p) for p in PORTS}
        self.expected = {p: c.info('server')['run_id'] for p,c in self.data.items()}
        assert len(set(self.expected.values())) == 3
        assert len({c.info('server')['run_id'] for c in self.observers}) == 3
        for c in self.data.values():
            for k, v in [('appendonly','yes'), ('appendfsync','always'), ('maxmemory-policy','noeviction')]:
                assert c.config_get(k)[k] == v
            assert c.info('persistence')['aof_last_write_status'] == 'ok'

    def converged(self, excludes=None):
        reports = []
        for c in self.observers:
            if c.info('sentinel')['sentinel_tilt'] != 0:
                return
            m = pairwise(c.execute_command('SENTINEL', 'master', NAME))
            if m['flags'] != 'master' or m['role-reported'] != 'master':
                return
            assert m['ip'] == '127.0.0.1' and m['quorum'] == '2'
            if m['num-other-sentinels'] != '2' or m['num-slaves'] != '2':
                return
            if not c.execute_command('SENTINEL','ckquorum', NAME).startswith('OK'):
                return
            reports.append((int(m['port']), m['runid'], int(m['config-epoch'])))
        if len(set(reports)) != 1:
            return
        p, run, epoch = reports[0]
        if p == excludes or run != self.expected.get(p):
            return
        for port,c in self.data.items():
            assert c.info('server')['run_id'] == self.expected[port]
            r = c.info('replication')
            if p == port:
                if r['role'] != 'master' or r['connected_slaves'] != 2:
                    return
            elif (r['role'] != 'slave' or r['master_port'] != p or r['master_link_status'] != 'up'
                  or r['master_host'] != '127.0.0.1' or r['master_sync_in_progress']):
                return
        return dict(port=p, epoch=epoch, observers=3, replicas=2)

    def barrier(self, state):
        c = self.data[state['port']]
        marker = 'erms:test:check:' + secrets.token_hex(16)
        with c.pipeline(transaction=False) as pipe:
            pipe.set(marker, 'ok', ex=120)
            pipe.wait(2, 4500)
            pipe.execute_command('WAITAOF', 1, 2, 2000)
            result = pipe.execute()
        assert result == [True,2,[1,2]], result
        assert all(p.get(marker) == 'ok' for p in self.data.values())
        state.update(waitReplicas=2, syncedAof=3)
        print('converged', state, flush=True)

    def verify_grant(self, state):
        manifest=lab.LOCAL/'permit.properties'
        grant=dict(x.split('=',1) for x in manifest.read_text('ascii').splitlines())
        assert grant['runId'] == self.expected[state['port']] and int(grant['configEpoch']) == state['epoch']

    def elect(self, current):
        assert self.converged()['port'] == current['port']
        runner.check()
        start = time.monotonic()
        assert self.observers[0].execute_command('SENTINEL','FAILOVER',NAME) == 'OK'
        new = wait(lambda:self.converged(current['port']))
        new['convergenceMs'] = round(1000*(time.monotonic()-start))
        assert new['epoch'] > current['epoch']
        self.barrier(new)
        return new

    @contextmanager
    def prefer(self, original):
        # Lower replica-priority wins. Restore the original runtime value in all cases.
        c = self.data[original]
        value = c.config_get('replica-priority')['replica-priority']
        assert int(value) > 1

        def ready():
            for observer in self.observers:
                replicas = [pairwise(r) for r in observer.execute_command('SENTINEL','replicas', NAME)]
                matching = [r for r in replicas if int(r['port']) == original]
                if (len(matching)!=1 or int(matching[0]['slave-priority'])!=1
                        or matching[0]['master-link-status'] != 'ok' or matching[0]['flags'] != 'slave'):
                    return False
            return True
        try:
            assert c.config_set('replica-priority', 1)
            wait(ready)
            yield
        finally:
            assert c.config_set('replica-priority', value)
            # Sentinel may have rewritten node.conf while updating the master role.
            assert c.config_rewrite()
            assert c.config_get('replica-priority')['replica-priority'] == value


def preflight():
    runner.check()
    group = Ensemble()
    before = wait(group.converged)
    group.verify_grant(before)
    group.barrier(before)
    return group, before


def verify():
    group, before = preflight()
    active = [s for s in runner.JAVA if runner.owned(runner.path(ENV,s))]
    assert len(active) == 8 and not any(runner.owned(runner.path(env,s))
        for env in ('dev','exercise','bench') for s in runner.JAVA)
    for name in active:
        assert runner.ready(ENV,name), name
    t = TestLab(ENV)
    batch = secrets.token_hex(6)
    record = dict(batch=batch, before=before, steps=t.client.out, mode='planned Sentinel failover, mirrored AOF')
    out = checkpoint.EVIDENCE.parent / '06' / ('sentinel-' + batch + '.json')
    opener = t.people['tenant']['accessToken']
    pause = t.drill / 'pause-issuer'
    pause.touch(exist_ok=False)
    initial = before['port']
    try:
        time.sleep(1)
        promo = publish(t, total=2, name='隔离核验 · 租金立减')
        cid = promo['id']
        _, stock, _, stream = keys(ENV,cid)
        record['campaign'] = cid
        route = address(cid)
        public = 'coupon-campaigns?size=1&focus=' + str(cid)
        def visible():
            campaigns = t.call(public, None)
            assert campaigns['items'][0]['id'] == cid
            return campaigns['items'][0]['state']

        receipt = t.post(route)
        assert receipt['status'] == 'PROCESSING'
        ticket = receipt['claimId']
        record['claim'] = ticket
        assert t.value('SELECT COUNT(*) FROM coupon_claim WHERE campaign_id=%s', cid) == 0

        def verify_copies():
            for client in group.data.values():
                assert client.get(stock) == '1'
                rows = client.xrange(stream)
                assert len(rows) == 1 and rows[0][1]['claimId'] == ticket
            return True

        group.barrier(before)
        verify_copies()
        assert visible() == 'AVAILABLE'
        lab.write_json(out,record)
        try:
            promoted = group.elect(before)
            record['promoted'] = promoted
            verify_copies()
            for name in active:
                if name != 'gateway':
                    assert not runner.ready(ENV,name), name
            t.client.request('grantMissing','/api/me',503,opener)
            t.client.request('noAdmission','/api/'+route,503,opener,body={})
            assert visible() == 'PAUSED'
            record['suspended'] = dict(session=True, admission=True, public='PAUSED')
            lab.grant()
            group.verify_grant(promoted)
            wait(lambda:all(runner.ready(ENV,s) for s in active))
            t.client.request('oldSession','/api/me',401,opener)
            t.people['tenant'] = t.client.login()
            new_session = t.people['tenant']['accessToken']
            t.client.request('newSession','/api/me',200,new_session)
            assert visible() == 'AVAILABLE'
            assert t.post(route)['claimId'] == ticket
            pause.unlink()
            def issued():
                item = t.call(route+'/'+ticket)
                return item if item['status'] == 'SUCCESS' else None
            issued_ticket = wait(issued)
            assert issued_ticket['claimId'] == ticket
            record['issued'] = issued_ticket['couponId']
            client = group.data[promoted['port']]
            wait(lambda:not client.xpending(stream,'issuers')['pending'])
            group.barrier(promoted)
            verify_copies()
            lab.write_json(out,record)
        finally:
            runner.check()
            current = wait(group.converged)
            if current['port'] != initial:
                group.barrier(current)
                with group.prefer(initial):
                    final = group.elect(current)
                assert final['port'] == initial
                lab.grant()
                group.verify_grant(final)
                wait(lambda:all(runner.ready(ENV,s) for s in active))
                record['restored'] = final
                lab.write_json(out,record)
        t.client.request('oldPermissionNotReused','/api/me',401,opener)
        t.client.request('secondEpochClosed','/api/me',401,new_session)
        t.people['tenant'] = t.client.login()
        t.people['owner'] = t.client.login('demo_owner')
        with ThreadPoolExecutor(max_workers=12) as pool:
            results = list(pool.map(lambda _:t.post(route),range(12)))
        assert all(x['claimId']==ticket for x in results)
        assert t.call(route+'/'+ticket) == issued_ticket
        stopped = t.post(campaigns+'/'+str(cid)+'/stop','owner')
        assert stopped['status']=='STOPPED'
        assert t.value('SELECT remaining FROM coupon_campaign WHERE id=%s', cid) == 1
        assert t.value('SELECT COUNT(*) FROM user_coupon WHERE campaign_id=%s',cid)==1
        assert t.value('SELECT COUNT(*) FROM coupon_claim WHERE campaign_id=%s AND status="SUCCESS"',cid)==1
        group.barrier(final)
        verify_copies()
        assert all(not c.xpending(stream, 'issuers')['pending'] for c in group.data.values())
        for role in ('tenant','owner'):
            t.client.logout(t.people[role]['refreshToken'])
        record.update(retries=12, unique=1, issuedRows=1, sqlStock=1, streamSize=1,
                      redisStock=1, pending=0, finalState='STOPPED', passed=True)
        lab.write_json(out,record)
        print('PASS',out.name,cid,flush=True)
    finally:
        pause.unlink(missing_ok=True)
        lab.write_json(out,record)


if __name__ == '__main__':
    verify()
