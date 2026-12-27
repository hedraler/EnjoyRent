"""Original integration tests on the isolated lab, using temporary test grants, keys and topics.

No application datasource or Redis DB is reused for fixtures. Use only locally cached packages.
"""
from contextlib import contextmanager
import json
from pathlib import Path
import re
import secrets
import sys

import lab
import legacy_persistence
import runner
import suite_results

CACHE = ('BusinessCacheRedisIT', 'VersionedCacheRedisIT', 'PropertyIdBloomIT', 'RedissonPropertyBloomIT',
         'PublicCacheGuardsIT#coldHotReadsCapacityRateAndLease')
AUTH = ('RedisLoginSessionStoreIT', 'CouponIssuanceIT')
TOPOLOGY = ('RedisTopologyIT', 'RedissonBloomHttpIT', 'PropertyEventSentinelHttpIT')


def maven(suite, label, tests, env, options=(), compiled=False):
    runner.check()
    if lab.PROJECT != 'er-ms-261218':
        raise RuntimeError('Expected the local lab')
    args = suite.maven + ['backend/legacy/pom.xml', '-Dtest=' + ','.join(tests),
                          '-DargLine=-Xmx672m -XX:ActiveProcessorCount=4 -Dfile.encoding=UTF-8',
                          *options, 'surefire:test' if compiled else 'test']
    suite.run(label, args, extra=env, kind='fixture')
    log = (suite.local / (label + '.log')).read_text('utf8', errors='replace')
    return re.sub(r'\x1b\[[0-9;]*[mK]', '', log)


@contextmanager
def topology(suite):
    # Redis failure simulation is destructive only inside a new disposable inventory.
    inventory = suite.local / 'sentinel.json'
    variables = dict(ER_MS_SIMULATION='1', REDIS_SIM_PASSWORD=secrets.token_hex(32), ENJOY_PYTHON=sys.executable)

    def command(action, stage='', *extra):
        suite.run('sentinel-' + action + stage, suite.host + [str(lab.SCRIPTS / 'Test-SentinelTopology.py'),
                  action, '--state', str(inventory), *extra], extra=variables)
    try:
        command('start', '', '--docker-image', 'redis:7.4')
        command('replicated', '-initial')
        state = json.loads(inventory.read_text('ascii'))
        ports = state['sentinels']
        all_ports = list(state['data']) + list(ports)
        if (len(ports) != 3 or len(all_ports) != 6 or len(set(all_ports)) != 6 or
                any(not 30000 <= p <= 65535 for p in all_ports)):
            raise RuntimeError('Disposable Sentinel ports not isolated')
        bindings = suite.report['fixtures']['cache']['testBindings']
        if bindings['temporaryRedis'] in all_ports:
            raise RuntimeError('Conflicting temporary Redis addresses')
        bindings['temporaryTopology'] = all_ports
        suite.save()
        peers = ','.join('127.0.0.1:' + str(port) for port in ports)
        permit = Path(state['root']) / 'permit.properties'
        variables.update(SPRING_DATA_REDIS_PASSWORD=variables['REDIS_SIM_PASSWORD'],
                         SPRING_DATA_REDIS_SENTINEL_PASSWORD=variables['REDIS_SIM_PASSWORD'])
        yield variables, peers, permit, inventory, command
    finally:
        if inventory.is_file():
            command('stop')
    assert not inventory.exists()


def cache_assertions(suite, log, sentinel):
    hot = suite_results.single(log, r'^GUARDS_HOT requests=100 responses=\{200=100\} '
        r'content_selects=1 version_selects=1 (.*timeouts=0 acquire_timeouts=0 late_owners=0 fallbacks=0)\s*$')
    if not sentinel:
        assert 'GUARDS_OWNER_EXIT' in log and 'GUARDS_EXPIRED_LEASE' in log
    assert 'GUARDS_CAPACITY' in log and 'GUARDS_RATE' in log
    suite.report['sentinelColdBurst' if sentinel else 'singleColdBurst'] = dict(
        requests=100, successes=100, loads=1, versionReads=1, fallback=0, timeouts=0, capacityChecked=True,
        missRateChecked=True, leaseExpiryAndOwnerExit=not sentinel, observed=hot.strip())
    suite.save()


def run(suite, modes):
    with legacy_persistence.isolated(suite, 'cache') as (env, db):
        if 'cache' in modes:
            log = maven(suite, 'redis-single', CACHE, env, db)
            cache_assertions(suite, log, False)
        if 'redis-auth' in modes:
            log = maven(suite, 'redis-auth', AUTH, env, db)
            assert 'COUPON_RUSH tenants=1000 accepted=100 soldOut=900 distinctIssued=100 pending=0 dbRemaining=0' in log
        if not set(modes).intersection({'cache-lock', 'cache-http', 'cache-payment', 'topology', 'topology-java'}):
            return
        with topology(suite) as (redis_env, peers, permit, inventory, command):
            shared = {**env, **redis_env}
            settings = ['-Dspring.data.redis.sentinel.master=enjoy-cache',
                        '-Dspring.data.redis.sentinel.nodes=' + peers, '-Dapp.business-cache.replica-ack-enabled=false']
            http = [*settings, '-Dapp.cache.topology.manifest=' + str(permit), '-Dspring.data.redis.database=9',
                    '-Dtest.mysql.host=127.0.0.1', '-Dtest.mysql.port=23306']
            if 'cache-lock' in modes:
                log = maven(suite, 'redisson-lock', ['PublicCacheGuardsIT#firstAndSubsequentSentinelLockCalls'],
                            shared, [*settings, '-Dtest.guards.lock-probe=true'])
                samples = re.findall(r'GUARDS_FIRST_USE trial=(\d) acquire_ms=([0-9.]+) release_ms=([0-9.]+)', log)
                assert [i for i, a, b in samples] == list('1234')
                suite.report['lockTimings'] = [dict(trial=int(i), acquireMs=float(a), releaseMs=float(b)) for i,a,b in samples]
                if any(float(a) > 200 for _, a, _ in samples[1:]):
                    print('Warning: warm Sentinel lock exceeded 200ms. Check AOF and cache-http.', flush=True)
            if 'cache-http' in modes:
                log = maven(suite, 'sentinel-http', [CACHE[-1]], shared, [*http, '-Dtest.guards.sentinel=true'])
                cache_assertions(suite, log, True)
            if 'cache-payment' in modes:
                maven(suite, 'sentinel-payment', ['PropertyPaymentLoadIT'], shared, [*http, '-Dtest.payment.publication=true'])
            if 'topology' in modes or 'topology-java' in modes:
                args = ['-Dtest.sentinel.state=' + str(inventory), '-Dproperty.it.sentinels=' + peers,
                        '-Dproperty.it.permit=' + str(permit), '-Dtest.mysql.port=23306']
                if 'topology-java' in modes:
                    # These fixtures set their own Sentinel credentials from REDIS_SIM_PASSWORD.
                    variables = {**env, 'ER_MS_SIMULATION': '1', 'REDIS_SIM_PASSWORD': redis_env['REDIS_SIM_PASSWORD'], 'ENJOY_PYTHON': sys.executable}
                    maven(suite, 'topology-initial', TOPOLOGY, variables, args)
                    maven(suite, 'topology-outage', ['CacheSentinelHttpIT'], variables, args)
                else:
                    command('crash')
                    command('authorize', '-crash')
                command('rejoin')
                command('replicated', '-rejoin')
                command('failover')
                command('authorize', '-failover')
                command('replicated', '-final')
                if 'topology-java' in modes:
                    maven(suite, 'topology-recovered', ['RedisTopologyIT'], variables, args)
