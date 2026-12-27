"""Exercise the original isolated MQ fixtures and the actual microservice outbox on one local broker."""
from contextlib import contextmanager
import json
import re
import secrets
import time

import lab
import runner
import fixture_suite
import legacy_persistence
import suite_results
from verify_independence import containers

TABLES = {'consumerOffset': 'offsetTable', 'topics': 'topicConfigTable', 'subscriptionGroup': 'subscriptionGroupTable'}


def checkpoint(name):
    runner.check()
    if name not in TABLES:
        raise ValueError('Unknown broker checkpoint')
    for attempt in range(6):
        try:
            raw = lab.compose('exec', '-T', 'broker', 'cat', '/home/rocketmq/store/config/' + name + '.json')
            # RocketMQ 5.3.4 Fastjson serializes queue IDs as unquoted decimal object keys.
            if name == 'consumerOffset':
                raw = re.sub(r'([,{]\s*)([0-9]+)\s*:', r'\1"\2":', raw)
            state = json.loads(raw)
            values = state[TABLES[name]]
            if not isinstance(state['dataVersion'], dict) or not isinstance(values, dict):
                raise ValueError('Incomplete checkpoint')
            return values
        except (RuntimeError, KeyError, ValueError):
            runner.check()
            if attempt == 5:
                raise RuntimeError('Could not read a full broker checkpoint: ' + name) from None
            time.sleep(.3)


def until(probe, message, timeout=80):
    end = time.monotonic() + timeout
    while True:
        runner.check()
        result = probe()
        if result:
            return result
        if time.monotonic() >= end:
            raise RuntimeError(message)
        time.sleep(.65)


def status(topic):
    runner.check()
    if not re.fullmatch(r'erms-(dev|test|bench|exercise)-(facts|due)|enjoy-rent-accept-[a-f0-9]{16}(-notice)?', topic):
        raise ValueError('Invalid Topic')
    text = lab.compose('exec', '-T', 'broker', 'sh', 'mqadmin', 'topicStatus', '-n', 'namesrv:9876', '-t', topic)
    result = {}
    for line in text.splitlines():
        if not line.startswith(lab.PROJECT + ' '):
            continue
        key, low, high = map(int, line.split()[1:4])
        assert 0 <= low <= high and key not in result
        result[key] = [low, high]
    return result


def resources(prefix):
    if not re.fullmatch(r'enjoy-rent-accept-[a-f0-9]{16}', prefix):
        raise ValueError('Invalid test prefix')
    return {name: sum(prefix in key for key in checkpoint(name)) for name in TABLES}


def identify(service):
    if service not in ('broker', 'namesrv') or lab.PROJECT != 'er-ms-261218':
        raise RuntimeError('Unexpected broker project or service')
    cid = lab.compose('ps', '-q', service).strip()
    if not re.fullmatch(r'[a-f0-9]{64}', cid):
        raise RuntimeError('Missing dedicated service')
    fmt = ('{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}'
           '|{{.State.StartedAt}}|{{.State.Health.Status}}|{{range .Mounts}}{{if eq .Destination "/home/rocketmq/store"}}{{.Name}}{{end}}{{end}}')
    project, unit, started, health, store = lab.docker('inspect', '--format', fmt, cid).strip().split('|')
    if (project != lab.PROJECT or service != unit or health != 'healthy' or
            (service == 'broker' and store != lab.PROJECT + '_mq')):
        raise RuntimeError('Unverified local broker or nameserver')
    return dict(id=cid, started=started, volume=store)


def topics():
    data = checkpoint('topics')
    types = {}
    for env in lab.SERVER_ENVS:
        for purpose, kind in [('facts', 'NORMAL'), ('due', 'DELAY')]:
            name = 'erms-' + env + '-' + purpose
            cfg = data[name]
            assert cfg['readQueueNums'] == cfg['writeQueueNums'] == 4
            assert cfg['attributes']['message.type'] == kind
            types[name] = kind
    return types


@contextmanager
def namespace(suite, label):
    runner.check()
    identify('broker')
    identify('namesrv')
    prefix = 'enjoy-rent-accept-' + secrets.token_hex(8)
    before = resources(prefix)
    assert not any(before.values())
    env = {'WORKFLOW_TEST_TOPIC': prefix}
    record = dict(prefix=prefix, initial=before, types=topics(), passed=False)
    suite.report[label] = record
    suite.save()

    def command(operation, suffix=''):
        return fixture_suite.maven(suite, label + '-' + operation + suffix, ['BookingMqNamespaceIT'], env,
                                   ['-Dbooking.test.namespace=' + operation], compiled=operation == 'clean')

    command('prepare')
    try:
        for suffix in ('', '-notice'):
            assert status(prefix + suffix) == {0: [0, 0]}
        yield env, record
    finally:
        # Never send cleanup to a different broker and never retry outside this exact random namespace.
        runner.check()
        identify('broker')
        for retry in range(4):
            clean = command('clean', '-' + str(retry))
            assert 'BOOKING_MQ_TOPIC_ROUTES_AND_GROUP_OFFSETS_REMAINING=0' in clean
            first = time.monotonic()
            while True:
                runner.check()
                observed = resources(prefix)
                if any(observed.values()):
                    break
                if time.monotonic() - first >= 20:
                    break
                time.sleep(2)
            if not any(observed.values()):
                break
        record['remaining'] = observed
        suite.save()
        if any(observed.values()):
            raise RuntimeError('Disposable Broker namespace remains')
        routes = lab.compose('exec','-T','broker','sh','mqadmin','topicList','-n','namesrv:9876')
        if prefix in routes or record['types'] != topics():
            raise RuntimeError('Verify business topics before continuing')
    record['passed'] = True
    suite.save()


def booking(suite, http):
    label = 'booking-http' if http else 'booking-mq'
    with namespace(suite, label) as (env, record):
        with legacy_persistence.isolated(suite, label) as (db_env, options):
            selected = 'WorkflowLiveIT' if http else 'BookingBrokerRecoveryIT'
            log = fixture_suite.maven(suite, label + '-scenario', [selected], {**env, **db_env}, options, compiled=True)
            if http:
                assert 'WORKFLOW_LIVE_HTTP_AND_REAL_MQ_VERIFIED=true' in log
                assert 'WORKFLOW_TEMP_FILES_REMOVED=true' in log
                record.update(http=True, temporaryFilesRemoved=True)
            else:
                bound, accepted = suite_results.single(log, r'^BOOKING_OFFLINE_LISTENER bound=(\d+) accepted=(\d+) loopback=true\s*$')
                assert bound == accepted and 30000 <= int(bound) <= 65535
                bindings = suite.report['fixtures'][label]['testBindings']
                assert int(bound) != bindings['temporaryRedis']
                bindings['offlineListener'] = int(bound)
                pending, elapsed = suite_results.single(log, r'^BOOKING_NOTICE_BACKLOG=(\d+) AFTER_RECOVERY=0 INBOX_RECOVERY_MS=(\d+) ')
                retries = int(suite_results.single(log, r'^BOOKING_MANUAL_REPLAY=\S+ BROKER_RETRIES=(\d+) NOTICES=1'))
                assert int(pending) > 0 and retries > 0
                record.update(pendingBefore=int(pending), pendingAfter=0, recoveryMs=int(elapsed),
                              brokerRetries=retries, matchingNotices=1, crashAfterSendExitCode=73)


def run(suite, env, modes):
    containers()
    if 'booking-mq' in modes:
        booking(suite, False)
    if 'booking-http' in modes:
        booking(suite, True)
    if 'broker' in modes:
        with namespace(suite, 'broker') as (variables, record):
            restart(suite, env, variables, record)


def route(topic, queues):
    runner.check()
    assert re.fullmatch(r'erms-(dev|test|bench|exercise)-(facts|due)|enjoy-rent-accept-[a-f0-9]{16}(-notice)?', topic)
    raw = lab.compose('exec', '-T', 'broker', 'sh', 'mqadmin', 'topicRoute', '-n', 'namesrv:9876', '-t', topic)
    data = json.loads(re.sub(r'([,{]\s*)([0-9]+)\s*:', r'\1"\2":', raw))
    item, = data['brokerDatas']
    config, = data['queueDatas']
    assert item['brokerName'] == config['brokerName'] == lab.PROJECT
    assert item['cluster'] == 'ErMs261218' and item['brokerAddrs'] == {'0': '127.0.0.1:20911'}
    assert config['readQueueNums'] == config['writeQueueNums'] == queues
    return dict(topic=topic, broker=lab.PROJECT, address='127.0.0.1:20911', queues=queues)


def consumers(env):
    runner.check()
    assert env in lab.ENVS
    text = lab.compose('exec', '-T', 'broker', 'sh', 'mqadmin', 'consumerProgress', '-n', 'namesrv:9876')
    groups = ['erms-' + env + '-' + s + '-v2' for s in lab.SERVICES] + ['erms-' + env + '-trade-consumer']
    online = {}
    for row in text.splitlines():
        fields = row.split()
        if fields and fields[0] in groups:
            online[fields[0]] = dict(connected=int(fields[1]), pending=int(fields[-1]))
    if len(online) == len(groups) and all(x['connected'] > 0 and x['pending'] == 0 for x in online.values()):
        return online


def restart(suite, env, variables, record):
    import deploy
    import verify_release
    import verify_restart
    from trade_test import TestLab, action

    assert env in lab.ENVS
    verify_restart.ensure_idle(env)
    if set(deploy.running(env)) != set(runner.PORTS):
        raise RuntimeError('Start the selected deployment alone before exercising the broker')
    prefix = variables['WORKFLOW_TEST_TOPIC']
    probe = prefix + '-notice'
    offset_key = probe + '@' + prefix + '-inbox'
    before = verify_restart.processes(env)
    record['environment'] = env
    record['onlineBefore'] = until(lambda: consumers(env), 'Managed consumers not online')
    record['routes'] = [route(t, 4) for t in record['types']]
    record['preProbe'] = route(probe, 1)
    broker = record['brokerBefore'] = identify('broker')
    nameserver = record['nameserver'] = identify('namesrv')
    ack_log = fixture_suite.maven(suite, 'broker-before', ['RocketMqBrokerRestartIT#beforeRestart'],
                                  variables, compiled=True)
    receipt = suite_results.single(ack_log, r'^BROKER_RESTART_PROBE_ACK=([0-9a-fA-F]{32,64})\s*$')
    assert 'BROKER_RESTART_COMMITTED_OFFSET=1' in ack_log
    assert status(probe) == {0: [0, 2]}
    until(lambda: checkpoint('consumerOffset').get(offset_key) == {'0': 1}, 'Probe offset not persisted', 40)
    record['first'] = dict(acknowledgedSecond=receipt, committedOffset=1, pending=1, maxOffset=2)
    client = TestLab(env)
    record['http'] = client.client.out
    suite.save()
    word = '蓝窗' + secrets.token_hex(5)
    post = None
    hidden = False
    try:
        runner.check()
        if identify('broker') != broker:
            raise RuntimeError('Target changed')
        try:
            lab.compose('stop', '-t', '40', 'broker', timeout=70)
            assert not lab.compose('ps', '--status', 'running', '-q', 'broker').strip()
            off = time.monotonic()
            post = client.post('posts', body=dict(title=word, body='隔离消息恢复样本', photoFileIds=[],
                province='浙江省', city='杭州市', district='西湖区'))
            pid = post['id']
            event = f'POST_CREATED_{pid}_1'
            request = client.client.out[-1]['request']

            def outbox(key):
                rows = client.sql('promotion', """SELECT o.status,t.request_id FROM domain_event_outbox o
                         JOIN fact_trace t ON t.event_id=o.event_id
                         WHERE o.event_id=%s AND o.aggregate_id=%s""", key, pid)
                assert len(rows) == 1
                return rows[0]

            def entries(key):
                return client.sql('search', """SELECT COUNT(*) FROM event_receipt
                     WHERE source='promotion' AND event_id=%s""", key)[0][0]

            def visible():
                data = client.call('posts?q=' + word)
                assert data['total'] == len(data['items'])
                return [item['id'] for item in data['items']]

            def failed_publish():
                data = (lab.LOCAL / env / 'logs/promotion.log').read_text('utf8', errors='replace')
                return 'publish_pending event=' + event + ' cause=' in data

            until(failed_publish, 'Broker failure not observed by publisher', 45)
            assert outbox(event) == ('PENDING', request) and entries(event) == 0 and visible() == []
            record['outage'] = dict(event=event, request=request, post=pid, local='PENDING', receipts=0,
                searchHits=0, publisherSawFailure=True, localWriteAccepted=True,
                downBeforeRestartMs=round(1000 * (time.monotonic() - off)))
            suite.save()
        finally:
            runner.check()
            start = time.monotonic()
            lab.compose('up', '-d', '--no-deps', '--no-recreate', '--pull', 'never', '--wait',
                        '--wait-timeout', '150', 'broker', timeout=175)
        restored = record['restored'] = identify('broker')
        assert broker['id'] == restored['id'] and broker['started'] != restored['started']
        assert nameserver == identify('namesrv') and broker['volume'] == restored['volume']
        ready = time.monotonic()
        until(lambda: outbox(event) == ('SENT', request) and entries(event) == 1, 'Outbox failed to recover', 135)
        until(lambda: visible() == [pid], 'Search did not receive pending event')
        record['outage'].update(readyMs=round(1000 * (ready - start)), visibleMs=round(1000 * (time.monotonic() - start)),
                                after='SENT', afterReceipts=1, afterHits=1)
        assert checkpoint('consumerOffset').get(offset_key) == {'0': 1}
        assert status(probe) == {0: [0, 2]} and route(probe, 1) == record['preProbe']
        recovered = fixture_suite.maven(suite, 'broker-after', ['RocketMqBrokerRestartIT#afterRestart'], variables,
                                         ['-Dtest.mq.receipt=' + receipt], compiled=True)
        assert 'BROKER_RESTART_COMMITTED_OFFSET=2' in recovered
        assert 'BROKER_RESTART_PROBE_RECOVERED=' + receipt + ' OFFSET=2 BACKLOG=0' in recovered
        until(lambda: checkpoint('consumerOffset').get(offset_key) == {'0': 2}, 'Recovered offset not persisted')
        record['second'] = dict(verified=receipt, committedOffset=2, pending=0, maxOffset=2)
        client.post('posts/%s/hide' % pid, body=action(post))
        hidden = True
        withdrawn = f'POST_RANK_CHANGED_{pid}_2'
        until(lambda: entries(withdrawn) == 1 and visible() == [], 'Delayed withdrawal after broker recovery')
        assert entries(event) == 1 and outbox(withdrawn)[0] == 'SENT'
        record['outage'].update(withdrawn=withdrawn, withdrawalReceipts=1, withdrawnHits=0)
        record['onlineAfter'] = until(lambda: consumers(env), 'Reconnect and drain failure', 95)
        assert record['onlineBefore'] == record['onlineAfter']
        assert record['routes'] == [route(t, 4) for t in topics()]
        assert verify_restart.processes(env) == before
        record['unchangedPids'] = len(before)
        verify_release.verify(env, live=True, output=suite.out / 'after-broker')
    finally:
        runner.check()
        if post and not hidden:
            client.post('posts/%s/hide' % post['id'], body=action(post))
        for person in client.people.values():
            client.client.logout(person['refreshToken'])
        suite.save()
