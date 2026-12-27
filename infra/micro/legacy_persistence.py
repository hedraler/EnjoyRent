"""Run the original persistence fixtures with only a scoped MySQL grant and a short-lived loopback cache."""
from contextlib import contextmanager
import re
import secrets
import time

import lab
import runner
from redis import Redis, RedisError

TESTS = ('FilePersistenceIT','OwnerCatalogPersistenceIT','PropertyPostPersistenceIT','WalletPersistenceIT',
         'WorkflowPersistenceIT','CreatorRoleMigrationIT','DepositEntryMigrationIT','ContractPersistenceIT',
         'PostCommentPersistenceIT','BookingDeliveryPersistenceIT','PostSharePersistenceIT','UserHomePersistenceIT',
         'CreatorDiscoveryPersistenceIT','CouponMigrationIT','ConversationMigrationIT','CaseNoticeBackfillIT',
         'PromotionEligibilityIT','BookingJobsPersistenceIT')


def empty_prefix():
    count=lab.admin("SELECT COUNT(*) FROM information_schema.schemata "
                    "WHERE LEFT(schema_name,23)='enjoy_rent_wallet_test_';")
    if count!='0':
        raise RuntimeError('Unexpected pre-existing temporary schema. No cleanup attempted.')


def temporary_port(binding):
    if not re.fullmatch(r'127\.0\.0\.1:[0-9]{5}', binding):
        raise ValueError('Missing dedicated loopback high port')
    port=int(binding.split(':')[1])
    if not 30000 <= port <= 65535:
        raise RuntimeError('Expected a disposable high Redis port')
    return port


def validate_fixture(env, options):
    """Reject divergent direct and Spring settings before starting any JVM."""
    if lab.MYSQL_PORT != 23306 or lab.PROJECT != 'er-ms-261218':
        raise RuntimeError('Unexpected fixture project')
    port=temporary_port(env.get('SPRING_DATA_REDIS_HOST', '') + ':' + env.get('REDIS_TEST_PORT', ''))
    required={'-Dtest.mysql.host': '127.0.0.1', '-Dtest.mysql.port': '23306',
              '-Dtest.redis.host': '127.0.0.1', '-Dtest.redis.port':str(port)}
    if (env.get('SPRING_DATA_REDIS_PORT')!=str(port) or
            not re.fullmatch(r'enjoy_rent_test_[0-9a-f]{16}', env.get('MYSQL_TEST_USER', '')) or
            not env.get('MYSQL_TEST_PASSWORD')):
        raise RuntimeError('Missing or divergent temporary credentials or ports')
    for k, expected in required.items():
        if [v.partition('=')[2] for v in options if v.partition('=')[0]==k]!=[expected]:
            raise RuntimeError('Inconsistent local test argument: '+k)


SCOPES = ('database', 'cache', 'booking-mq', 'booking-http')


def begin(suite, scope):
    records = suite.report.setdefault('fixtures', {})
    if scope not in SCOPES or scope in records:
        raise ValueError('Unknown or duplicate fixture scope')
    record = records[scope] = {'steps': []}
    suite.save()
    return record


@contextmanager
def isolated(suite, scope):
    runner.check()
    record = begin(suite, scope)
    assert lab.MYSQL_PORT==23306 and lab.PROJECT=='er-ms-261218'
    empty_prefix()
    name='er-ms-fixture-'+secrets.token_hex(8)
    label='enjoyrent.fixture='+name
    user='enjoy_rent_test_'+secrets.token_hex(8)
    password=secrets.token_hex(28)
    # Docker Desktop does not publish loopback ports on --internal networks.
    # This bridge has only our empty, disposable cache and rejects inter-container traffic.
    network=lab.docker('network','create','--driver','bridge','--opt',
                       'com.docker.network.bridge.enable_icc=false','--label',label,name).strip()
    assert re.fullmatch('[0-9a-f]{64}',network)
    cache=None
    created=False
    try:
        cache=lab.docker('run','--rm','-d','--pull=never','--label',label,'--network',name,
            '--user','redis','--read-only','--cap-drop','ALL','--security-opt','no-new-privileges',
            '--tmpfs','/data:rw,noexec,nosuid,nodev,size=16m,mode=1777','--memory','72m','--cpus','1',
            '-p','127.0.0.1::6379','redis:7.4','redis-server','--appendonly','no','--save','',
            '--maxmemory','36mb','--maxmemory-policy','noeviction').strip()
        assert re.fullmatch('[0-9a-f]{64}',cache)
        binding=lab.docker('port',cache,'6379/tcp').strip()
        port=temporary_port(binding)
        client=Redis(host='127.0.0.1',port=port,socket_timeout=2)
        for _ in range(20):
            runner.check()
            try:
                if client.ping():break
            except RedisError:time.sleep(.3)
        else:raise RuntimeError('Isolated fixture Redis not available')
        assert not client.dbsize()
        client.close()
        lab.admin(f"CREATE USER '{user}'@'%' IDENTIFIED BY '{password}';")
        created=True
        lab.admin("GRANT SELECT,INSERT,UPDATE,DELETE,CREATE,DROP,ALTER,INDEX,REFERENCES,"
                  "TRIGGER,CREATE VIEW,SHOW VIEW,CREATE TEMPORARY TABLES,CREATE ROUTINE,ALTER ROUTINE,EXECUTE "
                  f"ON \x60enjoy\\_rent\\_wallet\\_test\\_%\x60.* TO '{user}'@'%';")
        import pymysql
        with pymysql.connect(host='127.0.0.1', port=lab.MYSQL_PORT, user=user, password=password,
                             connect_timeout=4) as scoped, scoped.cursor() as cur:
            cur.execute("SELECT schema_name FROM information_schema.schemata WHERE schema_name NOT IN ('information_schema','performance_schema')")
            assert not cur.fetchall()
            for prefix in ('dev','test'):
                try:
                    cur.execute(f'SELECT 1 FROM ms_{prefix}_user.app_user LIMIT 1')
                except pymysql.MySQLError as exc:
                    assert exc.args[0] in (1044,1142)
                else:raise AssertionError('Temporary account has access to a service schema')
        env=dict(MYSQL_TEST_USER=user,MYSQL_TEST_PASSWORD=password,MYSQL_USER='no_business_access',
                 REDIS_TEST_PORT=str(port),SPRING_DATA_REDIS_PORT=str(port),SPRING_DATA_REDIS_HOST='127.0.0.1')
        options=['-Dtest.mysql.host=127.0.0.1','-Dtest.mysql.port=23306',
                 '-Dtest.redis.host=127.0.0.1',f'-Dtest.redis.port={port}']
        validate_fixture(env, options)
        record['testBindings'] = dict(dedicatedMySQL=lab.MYSQL_PORT, temporaryRedis=port,
                                      springAndDirectAgree=True)
        first = len(suite.report['steps'])
        suite.save()
        try:
            yield env, options
            empty_prefix()
        finally:
            record['steps'] = [s['name'] for s in suite.report['steps'][first:]]
            suite.save()
    finally:
        if created:
            lab.admin(f"DROP USER '{user}'@'%';")
        if cache:
            assert re.fullmatch('[0-9a-f]{64}',cache)
            owned=lab.docker('inspect','--format','{{index .Config.Labels "enjoyrent.fixture"}}',cache).strip()
            assert owned==name
            lab.docker('stop','-t','4',cache)
        if lab.docker('network','inspect','--format','{{index .Labels "enjoyrent.fixture"}}',network).strip()==name:
            lab.docker('network','rm',network)
    assert lab.admin(f"SELECT COUNT(*) FROM mysql.user WHERE user='{user}';")=='0'
    assert not lab.docker('ps','-a','--filter','label='+label,'-q').strip()
    assert not lab.docker('network','ls','--filter','label='+label,'-q').strip()
    record['fixture']={'userSchemasDenied':2, 'grantRemoved':True,'transientCacheRemoved':True,
                             'transientNetworkRemoved':True,'noTemporarySchemasLeft':True}
    suite.save()
    print('Removed private test grant, transient cache and isolated test network',flush=True)


def run(suite):
    with isolated(suite, 'database') as (env, options):
        args=suite.maven+['backend/legacy/pom.xml','-Dtest='+','.join(TESTS),*options,'test']
        suite.run('legacy-persistence',args,extra=env,kind='maven')
