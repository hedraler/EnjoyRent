"""Preserve both installations through a full stop/start of their isolated Compose project.

Compare all rows while writers are stopped, before running any HTTP probes that could write.
Only save hashes and counts. A mismatch leaves the writers stopped for inspection.
"""
from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import secrets
import time

import broker_progress
import checkpoint
import coupon_bridge
import cutover
import lab
import protected_state
import releases
import runner
import upgrade_point
import verify_independence as runtime
import verify_sentinel
from redis import Redis
from verify_balances import Audit
from verify_release import verify


def sha(value):
    return cutover.digest(value)


def ensure_idle(active=None):
    import deploy
    runner.check()
    if lab.PROJECT != 'er-ms-261218' or not all(runtime.closed(p) for p in (23888, 23889)):
        raise RuntimeError('Unexpected project or isolated legacy writer running')
    for env in lab.SERVER_ENVS:
        if env == active:
            continue
        if deploy.running(env):
            raise RuntimeError('Shared middleware still in use by ' + env)
        ports = [runner.port(env, s) for s in (*runner.PORTS, 'demo')] + [runner.port(env, 'mailbox') + 1]
        if not all(runtime.closed(p) for p in ports):
            raise RuntimeError('Another listener exists in ' + env)


def redis_probe(marker, *, create):
    ensemble = verify_sentinel.Ensemble()
    state = verify_sentinel.wait(ensemble.converged)
    ensemble.verify_grant(state)
    password = lab.config()['REDIS_PASSWORD']
    probes = {}
    for env, db, sibling in [('dev', 13, 14), ('test', 14, 13)]:
        key = f'erms:{env}:restart-check:{marker}'
        runner.check()
        for port in (state['port'], *(p for p in verify_sentinel.PORTS if p != state['port'])):
            def node(index):
                return Redis(host='127.0.0.1', port=port, password=password, db=index,
                             socket_timeout=12, socket_connect_timeout=3, decode_responses=True)

            with node(db) as current, node(sibling) as other:
                if create and port == state['port']:
                    with current.pipeline(transaction=False) as pipe:
                        pipe.set(key, marker, ex=3600, nx=True)
                        pipe.execute_command('WAITAOF', 1, 2, 7500)
                        if pipe.execute() != [True, [1, 2]]:
                            raise RuntimeError('Missing AOF acknowledgement')
                if current.get(key) != marker or current.ttl(key) <= 0 or other.exists(key):
                    raise RuntimeError('Redis probe missing or not isolated')
        probes[env] = dict(database=db, copies=3, visibleInSibling=False)
    return dict(topology=state, probes=probes)


def gates(env, databases):
    # AOF replay may reorder hash fields. Compare all logical values, stream entries and offsets.
    controls = cutover.coupon_snapshot(databases, env)
    result = {}
    with coupon_bridge.instance(env) as cache:
        for cid, info in controls.items():
            runner.check()
            metadata, stock, tenants, stream = coupon_bridge.keys(env, int(cid))
            def hashed(key):
                return sorted((k.hex(), v.hex()) for k, v in cache.hgetall(key).items())
            events = [[entry.hex(), sorted((k.hex(), v.hex()) for k, v in payload.items())]
                      for entry, payload in cache.xrange(stream)]
            group, = cache.xinfo_groups(stream)
            result[cid] = dict(meta=sha(hashed(metadata)), stock=int(cache.get(stock)), tenants=sha(hashed(tenants)),
                               entries=sha(events), count=len(events), offset=group['last-delivered-id'].decode(),
                               pending=group['pending'], lag=group['lag'], version=info['version'])
            assert result[cid]['count'] == info['accepted'] and result[cid]['stock'] == info['stock']
    return result


def fingerprint(env):
    upgrade_point.quiescent(env)
    with lab.connect('ms_' + env + '_user') as db, db.cursor() as cur:
        cur.execute('SELECT @@server_uuid')
        identity = sha(cur.fetchone()[0])
    data = {}
    tables = {}
    seq = {}
    for service in lab.SERVICES:
        runner.check()
        snapshot = data[service] = cutover.snapshot_database('ms_' + env + '_' + service)
        seq[service] = snapshot['next']
        for name, table in snapshot['tables'].items():
            tables[service + '.' + name] = dict(rows=len(table['rows']), sha256=sha(table),
                                                definition=snapshot['structure'][name])
    files = checkpoint.backup.read_uploads(data['user']['tables'], (lab.LOCAL / env / 'uploads').resolve())
    stores = upgrade_point.assistant(env)
    audit = Audit(env).audit()
    controls = gates(env, data)
    upgrade_point.quiescent(env)
    print('Fingerprint', env, len(tables), 'tables', sum(t['rows'] for t in tables.values()),
          'rows', len(files), 'files', len(controls), 'gates', flush=True)
    return dict(server=identity, tables=tables, sequences=seq, ready=len(files), files=sha(files),
                sqlite={k: sha(v) for k, v in stores.items()}, gates=controls,
                funds=audit['personal'], issues=audit['issues'])


def compare(before, after):
    for key in ('server', 'files', 'ready', 'funds', 'issues'):
        if before[key] != after[key]:
            raise RuntimeError('Different restart state: ' + key)
    for key in ('tables', 'sequences', 'sqlite', 'gates'):
        prior, new = before[key], after[key]
        changes = sorted(name for name in prior.keys() | new.keys() if prior.get(name) != new.get(name))
        if changes:
            raise RuntimeError('Inspect changed ' + key + ' before accepting reboot: ' + ', '.join(changes))


def offsets():
    groups = [(env, service) for env in lab.ENVS for service in lab.SERVICES]
    with ThreadPoolExecutor(max_workers=2) as pool:
        values = list(pool.map(lambda pair: broker_progress.group(*pair), groups))
    if any(x['pending'] or x['inFlight'] for x in values):
        raise RuntimeError('Broker groups must drain before cold restart')
    return {item['group']: sorted(item['queues'], key=lambda row: row['queue']) for item in values}


def processes(env):
    result = {}
    for name in runner.PORTS:
        proc = runner.owned(runner.path(env, name))
        if not proc or not runner.ready(env, name):
            raise RuntimeError('Not ready: ' + name)
        result[name] = dict(pid=proc.pid, started=proc.create_time())
    return result


def save(folder, name, value):
    runner.check()
    lab.write_json(folder / (name + '.json'), value)
    return json.loads((folder / (name + '.json')).read_text('utf8'))


def run(env):
    """Called with the deployment lock held. Leave the application stopped on evidence mismatch."""
    import deploy
    # This test stops the shared Compose project and fingerprints only MySQL/SQLite.
    if any((p := lab.runtime(name)) and p.postgres for name in lab.ENVS):
        raise RuntimeError("Legacy cold restart cannot verify PostgreSQL. Use pg_snapshot.py on the quiescent databases.")
    ensure_idle(env)
    if set(deploy.running(env)) != set(runner.PORTS):
        raise RuntimeError('Start only the selected installation first, without demo')
    if json.loads(runner.path(env, 'user').read_text('utf8')).get('mail') != 'local':
        raise RuntimeError('For this drill use only the local SMTP receiver')
    if any(releases.selected(env, s) != releases.built(s) or
           releases.checksum(releases.built(s)) != releases.checksum(releases.copy(env, s)) for s in runner.JAVA):
        raise RuntimeError('Start current workspace artifacts first')
    stamp = datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ-') + secrets.token_hex(6)
    folder = runtime.DEST / 'cold' / (env + '-' + stamp)
    folder.mkdir(exist_ok=False, parents=True)
    summary = dict(id=folder.name, env=env, started=time.time(), passed=False)
    print('Cold restart', folder.name, flush=True)
    try:
        identity = protected_state.verify()
        volumes = identity['volumes']
        verify(env, live=False, output=folder / 'initial')
        summary['initial'] = processes(env)
        summary['volumes'] = volumes
        save(folder, 'summary', summary)

        deploy.stop(env, keep=True)
        ensure_idle()
        marker = secrets.token_hex(16)
        summary['aofBefore'] = redis_probe(marker, create=True)
        before = {e: save(folder, 'before-' + e, fingerprint(e)) for e in lab.ENVS}
        prior = save(folder, 'queues-before', offsets())
        initial = runtime.containers()
        save(folder, 'summary', summary)
        ensure_idle()
        deploy.stop(env, keep=False)
        ensure_idle()
        if lab.compose('--profile', '*', 'ps', '--status', 'running', '-q').strip():
            raise RuntimeError('Project is still running')
        remaining = protected_state.volume_ids()
        if remaining != volumes:
            raise RuntimeError('Volumes changed on shutdown')
        summary['off'] = dict(time=time.time(), applications=0, containers=0, retained=len(remaining))
        save(folder, 'summary', summary)
        print('All managed units and project containers stopped, volumes retained', len(remaining), flush=True)

        runner.check()
        deploy.infra()
        ensure_idle()
        current = runtime.containers()
        for service, config in initial.items():
            if config['id'] != current[service]['id'] or sorted(config['volumes']) != sorted(current[service]['volumes']):
                raise RuntimeError('Changed images or mounts: ' + service)
        summary['infraReady'] = time.time()
        summary['aofAfter'] = redis_probe(marker, create=False)
        after = {e: save(folder, 'after-' + e, fingerprint(e)) for e in lab.ENVS}
        now = save(folder, 'queues-after', offsets())
        for e in lab.ENVS:
            compare(before[e], after[e])
        if now != prior:
            raise RuntimeError('Broker offsets changed before restarting clients')
        summary['brokerGroups'] = len(now)
        summary['queues'] = sum(len(x) for x in now.values())
        summary['equal'] = {e: dict(tables=len(d['tables']), rows=sum(t['rows'] for t in d['tables'].values()),
                        sequences=sum(len(v) for v in d['sequences'].values()), ready=d['ready'],
                        sqlite=len(d['sqlite']), gates=len(d['gates']), entries=d['funds']['entries'])
                        for e, d in after.items()}
        save(folder, 'summary', summary)
        print('Pre-application restart comparisons passed', summary['equal'], flush=True)

        summary['starting'] = time.time()
        deploy.start(env, 'local')
        summary['startedAgain'] = time.time()
        summary['after'] = processes(env)
        assert all(v['started'] > summary['off']['time'] for v in summary['after'].values())
        verify(env, live=True, output=folder / 'live')
        assert redis_probe(marker, create=False)['probes'] == summary['aofBefore']['probes']
        save(folder, 'summary', summary)
        deploy.start(env, 'local')
        summary['repeat'] = processes(env)
        if summary['repeat'] != summary['after']:
            raise RuntimeError('Repeated Start caused process replacement')
        if protected_state.verify()['volumes'] != volumes:
            raise RuntimeError('Changed volumes')
        for e, data in before.items():
            if protected_state.files_ready(e) != data['ready']:
                raise RuntimeError('READY file mismatch after restart')
            if sha(Audit(e).audit()['personal']) != sha(data['funds']):
                raise RuntimeError('Financial reconciliation failed after startup')
        summary.update(ended=time.time(), passed=True)
        print('PASS full cold restart and idempotent start', folder.name, flush=True)
    finally:
        lab.write_json(folder / 'summary.json', summary)
