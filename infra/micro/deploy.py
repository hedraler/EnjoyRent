"""Local release operations for the existing protected deployment. The old processes are never targets."""
from __future__ import annotations

import argparse
import json
import os
import sys
from contextlib import contextmanager
from pathlib import Path

import lab
import mail_settings
import releases
import runner
import protected_state

ORDER = ('mailbox','user','property','wallet','trade','message','promotion','search','gateway','agent','web','admin')


def running(env):
    return [s for s in (*runner.PORTS, 'demo') if runner.owned(runner.path(env,s))]


def show(env):
    for name in (*ORDER,'demo'):
        handle = runner.owned(runner.path(env,name))
        state = 'OFF' if not handle else 'UP' if runner.ready(env,name) else 'UNHEALTHY'
        print(f'{env:5} {name:12} {state:10} {runner.port(env,name):5} pid={handle.pid if handle else "-"}')
    pointer = releases.pointer(env)
    print('Release', json.loads(pointer.read_text('utf8'))['release'] if pointer.is_file() else 'workspace')


def stop(env, keep):
    # Never touch PIDs inferred from an occupied port. A sibling may share infrastructure.
    for name in ('demo', *reversed(ORDER)):
        runner.stop(runner.path(env,name))
    if keep:
        return
    if any(running(e) for e in lab.SERVER_ENVS):
        print('Other managed units running. Kept shared middleware.')
        return
    stop_infra()


def infra(env=None):
    # Check the original volumes before Compose has a chance to recreate an empty replacement.
    protected_state.verify(env)
    # A lost local key set must not be replaced in front of existing persistent volumes.
    for item in ('lab.json','drill-accounts.json','compose.env','sentinel.yaml','redis.sh',
                 'milvus-user.yaml','permit.properties'):
        if not (lab.LOCAL/item).is_file():
            raise RuntimeError('Missing protected deployment state: '+item+' (restore the original, do not reset data)')
    from verify_independence import containers
    live = set(lab.compose('--profile','*','ps','--status','running','--services').split())
    required = lab.required_middleware(env)
    base = required - lab.VECTOR_SERVICES - {'elastic'}
    groups = [(None, tuple(sorted(base))), ('search', ('elastic',))]
    if 'milvus' in required:
        groups.append(('vector', ('milvus',)))
    for profile, units in groups:
        expected = lab.VECTOR_SERVICES if profile == 'vector' else set(units)
        if expected <= live:
            continue
        runner.check()
        args = ('--profile', profile) if profile else ()
        lab.compose(*args, 'up', '-d', '--no-recreate', '--pull', 'never', '--wait',
                    '--wait-timeout', '210', *units, timeout=270, show=True)
    containers(env)
    lab.grant()


def validate_data(env):
    # Compare committed checksums directly. Never seed a non-empty application as part of normal startup.
    from migrate import digest,folder
    active=lab.runtime(env)
    if active:
        print('Pinned service targets',active.verify(),flush=True)
    for service in lab.SERVICES:
        runner.check()
        if active and service in active.postgres:
            continue
        with lab.connect('ms_'+env+'_'+service) as db, db.cursor() as c:
            c.execute('SELECT version,checksum FROM migration_history')
            rows=dict(c.fetchall())
        if not rows.get('history') or rows['history']=='empty':
            raise RuntimeError('Missing history in '+service+'. Restore or migrate the separate target first.')
        for path in folder(service).glob('V*.sql'):
            if rows.get(path.stem)!=digest(path.read_text('utf8')):
                raise RuntimeError('Missing/changed schema '+service+'/'+path.stem+'; check migrate.py before starting')
    print('Verified 7 independent database histories',env,flush=True)


def mail(env, mode):
    if mode=='smtp' and env!='dev':
        raise mail_settings.InvalidMailSettings('SMTP requires dev')
    if mode=='smtp':
        mail_settings.external()
    os.environ['ER_MS_MAIL_MODE']=mode

def start(env, mode, restart=False, switch=False, release=None, backend_only=False):
    mail(env,mode)
    if not (lab.AGENT/'.venv/Scripts/python.exe').is_file():
        raise RuntimeError('Missing Agent interpreter. Install its pinned dependencies.')
    from verify_independence import closed
    if not all(closed(p) for p in (23888,23889)):
        raise RuntimeError('The isolated comparison process is still listening.')
    requested = set(ORDER) if not backend_only else (set(ORDER) - {'web','admin'}) | set(running(env))
    selected = release or 'workspace'
    infra(env)
    validate_data(env)
    print('Verified READY attachments',protected_state.files_ready(env),flush=True)
    artifacts = releases.prepare(env,selected)
    sibling = 'dev' if env=='test' else 'test'
    if running(sibling) and switch:
        stop(sibling,keep=True)
    if running(env) and all(releases.copy(env,s).is_file() for s in runner.JAVA):
        stale = [s for s in runner.JAVA if runner.owned(runner.path(env,s)) and
                 releases.checksum(releases.copy(env,s))!=releases.checksum(artifacts[s])]
        if restart or release or stale:
            releases.archive(env)
            stop(env,keep=True)
    elif restart or release:
        stop(env,keep=True)
    if not running(env):
        releases.activate(env,selected)
    elif any(releases.selected(env,s)!=artifacts[s] for s in runner.JAVA):
        raise RuntimeError('Partial deployment is pinned to another release. Use restart.')
    print('Starting',env,'mail mode',mode,flush=True)
    for name in ORDER:
        if name in requested:
            runner.start(env,name)
    if backend_only:
        return verify_stack(env, scope='backend')
    from verify_release import verify
    verify(env,live=False)
    print('User  ',runner.url(env,'web')+'/')
    print('Admin ',runner.url(env,'admin')+'/')
    print('API   ',runner.url(env,'gateway')+'/actuator/health')
    print('Agent ',runner.url(env,'web')+'/agent')



def verify_stack(env, *, scope='infra', skip_database=False):
    from verify_independence import containers
    import fixture_mq
    import verify_sentinel
    from verify_identity import Client
    protected_state.verify(env)
    units = containers(env)
    for service, port in [('mysql', 23306), ('broker', 20911), ('namesrv', 19876), ('elastic', 29200), ('milvus', 29530)]:
        if service not in lab.required_middleware(env):
            continue
        if not any(int(binding['HostPort']) == port for group in units[service]['ports'].values() for binding in group):
            raise RuntimeError('Unexpected port for ' + service)
    ensemble, state = verify_sentinel.preflight()
    ensemble.verify_grant(state)
    fixture_mq.topics()
    for suffix in ('facts', 'due'):
        fixture_mq.route('erms-' + env + '-' + suffix, 4)
    if not skip_database:
        validate_data(env)
        print('READY', env, protected_state.files_ready(env), flush=True)
        from verify_balances import Audit
        print('Reconciled', env, Audit(env).audit()['personal']['matched'], flush=True)
    if scope != 'infra':
        client = Client(env)
        if not runner.owned(runner.path(env, 'gateway')):
            raise RuntimeError('Expected the managed gateway')
        for service in ORDER:
            if service in ('web', 'admin') and scope == 'backend':
                continue
            if not runner.owned(runner.path(env, service)) or not runner.ready(env, service):
                raise RuntimeError('Unavailable local process: ' + service)
        check = client.request('infra', '/actuator/health/infra').json()
        assert check['status'] == 'UP'
        assert set(check['components']) == {'cachePermit', 'db', 'redis'}
        assert set(check['services']) == set(lab.SERVICES)
        assert all(item['status'] == 'UP' for section in ('services', 'components') for item in check[section].values())
        if scope == 'all':
            for ui in ('web', 'admin'):
                proxy(env, ui)
        online = fixture_mq.until(lambda: fixture_mq.consumers(env), 'Check consumers and backlog', 95)
        print('Online and drained:', len(online), flush=True)
    print('Verified', env, scope, 'Compose ownership, ports, Sentinel quorum and MQ routes', flush=True)


def proxy(env, ui):
    import requests
    assert ui in ('web', 'admin')
    runner.check()
    with requests.Session() as client:
        client.trust_env = False
        start = runner.url(env, ui)
        root = client.get(start + '/', allow_redirects=False, timeout=7)
        assert root.status_code == 200 and 'text/html' in root.headers['Content-Type']
        reply = client.get(start + '/api/health', allow_redirects=False, timeout=8)
        assert reply.status_code == 200 and reply.headers['X-Request-ID']
        assert reply.json() == {'status': 'UP', 'application': 'enjoy-gateway'}
        print('Gateway proxy UP', start, flush=True)


def unit_action(env, selected, action, mode):
    if not selected or len(set(selected)) != len(selected):
        raise ValueError('Pass distinct service names with -Unit')
    ordered = [k for k in ORDER if k in selected]
    if set(ordered) != set(selected):
        raise ValueError('Unknown application unit')
    if action == 'unitstop':
        for name in reversed(ordered):
            runner.stop(runner.path(env, name))
        return
    from verify_independence import closed, containers
    if not all(closed(p) for p in (23888, 23889)):
        raise RuntimeError('Close the isolated comparison process first')
    protected_state.verify(env)
    containers(env)
    if 'agent' in selected and (active:=lab.runtime(env)):
        active.verify()
    if any(s in runner.JAVA for s in selected):
        validate_data(env)
        release = {s: releases.selected(env, s) for s in runner.JAVA}
        releases.compatible(env, release)
    if 'user' in ordered:
        mail(env, mode)
        protected_state.files_ready(env)
    if 'gateway' not in ordered and set(ordered).intersection({'web', 'admin', 'agent'}):
        if not runner.owned(runner.path(env, 'gateway')) or not runner.ready(env, 'gateway'):
            raise RuntimeError('Start the matching managed gateway first')
    if action == 'unitrestart':
        for name in reversed(ordered):
            runner.stop(runner.path(env, name))
    for name in ordered:
        runner.start(env, name)
        if name in ('web', 'admin'):
            proxy(env, name)


def stop_infra():
    from verify_restart import ensure_idle
    ensure_idle()
    if (lab.LOCAL / 'compose.env').is_file():
        lab.compose('--profile', '*', 'stop', '-t', '25', show=True)


def migrate(env):
    active=lab.runtime(env)
    if active and active.postgres:
        raise RuntimeError('Mixed targets require explicit per-service migrations. Do not upgrade the frozen MySQL source.')
    if running(env):
        raise RuntimeError('Stop the managed target first.')
    import upgrade_point
    import migrate as installer
    infra(env)
    point=upgrade_point.capture(env)
    todo=[service for service,revisions in point['pending'].items() if revisions]
    if todo:
        upgrade_point.quiescent(env)
        installer.run(env,services=todo)
    else:
        print('No pending migrations. Existing SQL rows and Redis streams left unchanged.')
    validate_data(env)
    protected_state.files_ready(env)
    from verify_balances import Audit
    if Audit(env).audit()['personal']['sha256']!=point['financialDigest']:
        raise RuntimeError('Review the financial reconciliation before starting')
    print('Migration checks passed',point['id'])


@contextmanager
def operation_lock():
    """Serialize deployment and maintenance actions for both environments on this host."""
    import msvcrt
    with (lab.LOCAL/'deployment.lock').open('a+b') as lock:
        lock.seek(0)
        try:
            msvcrt.locking(lock.fileno(),msvcrt.LK_NBLCK,1)
        except OSError:
            raise RuntimeError('A deployment operation is already running. Check its result first.') from None
        try:
            yield
        finally:
            lock.seek(0)
            msvcrt.locking(lock.fileno(),msvcrt.LK_UNLCK,1)


def main():
    if not __debug__:
        raise RuntimeError('Do not disable verification assertions')
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action',choices=('preflight','status','check','stop','start','switch','restart','archive',
                                          'rollback','verify','migrate','mail','infra','coldcheck',
                                          'backend','infracheck','infrastop','unitstart','unitstop','unitrestart','targetcheck','targetpin'))
    parser.add_argument('env',choices=lab.ENVS)
    parser.add_argument('--mail',choices=('local','smtp'),default='local')
    parser.add_argument('--keep-infra',action='store_true')
    parser.add_argument('--release')
    parser.add_argument('--units', choices=ORDER, nargs='+')
    parser.add_argument('--restart', action='store_true')
    parser.add_argument('--with-applications', action='store_true')
    parser.add_argument('--skip-database', action='store_true')
    args=parser.parse_args()
    if bool(args.units) != args.action.startswith('unit'):
        parser.error('Specify --units only for a unit command')
    if args.action in ('preflight','start','switch','restart','rollback','stop','migrate','archive','infra','coldcheck',
                        'backend','infracheck','infrastop','unitstart','unitstop','unitrestart','targetcheck','targetpin'):
        with operation_lock():
            return dispatch(args)
    return dispatch(args)


def dispatch(args):
    action,env=args.action,args.env
    if action=='stop':
        return stop(env,args.keep_infra)
    if action=='unitstop':
        return unit_action(env, args.units, action, args.mail)
    if action=='infrastop':
        return stop_infra()
    runner.check()
    if action in ('targetcheck','targetpin'):
        import pg_runtime
        protected_state.verify(env)
        print(action,pg_runtime.candidate(env,pin=action=='targetpin'))
        return
    if action in ('unitstart', 'unitrestart'):
        return unit_action(env, args.units, action, args.mail)
    if action=='backend':
        return start(env, args.mail, restart=args.restart, backend_only=True)
    if action=='infracheck':
        return verify_stack(env, scope='all' if args.with_applications else 'infra', skip_database=args.skip_database)
    if action=='preflight':
        import preflight
        return preflight.inspect(env)
    if action=='mail':
        mail_settings.external()
        return print('SMTP values passed local validation (no network request).')
    if action=='status':
        return show(env)
    if action=='infra':
        return infra(env)
    if action=='coldcheck':
        import verify_restart
        return verify_restart.run(env)
    if action=='migrate':
        return migrate(env)
    if action in ('start','restart','switch'):
        return start(env,args.mail,restart=action=='restart',switch=action=='switch')
    if action=='archive':
        return releases.archive(env)
    if action=='rollback':
        if not args.release or args.release=='workspace':
            raise RuntimeError('Specify the retained --release ID from archive')
        releases.read(env,args.release)
        return start(env,args.mail,release=args.release)
    if action in ('verify','check'):
        from verify_release import verify
        return verify(env,live=action=='verify')
    raise RuntimeError('Unsupported action')


if __name__=='__main__':
    try:
        main()
    except (mail_settings.InvalidMailSettings, RuntimeError) as error:
        # Do not relay raw connection errors, credentials or database contents.
        print('Deployment stopped:',str(error) if type(error) in (RuntimeError,mail_settings.InvalidMailSettings)
              else type(error).__name__,file=sys.stderr)
        sys.exit(1)
    except Exception as error:
        import traceback
        print('Deployment stopped:',type(error).__name__,
              [(Path(f.filename).name,f.lineno) for f in traceback.extract_tb(error.__traceback__)[-6:]],file=sys.stderr)
        sys.exit(1)
