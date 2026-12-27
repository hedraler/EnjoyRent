"""Start both npm development commands on their managed ports and verify their proxy.
Run after Start-Backend, with the two managed UI processes stopped. No browser or provider key.
"""
from datetime import datetime, timezone
import secrets
import shutil
import subprocess
import sys
import time

import lab
import deploy
import psutil
import runner
import verify_independence as runtime


def test_frontend(env, unit):
    runner.check()
    port = runner.port(env, unit)
    if runner.owned(runner.path(env, unit)) or not runtime.closed(port):
        raise RuntimeError('Stop this managed frontend first: ' + unit)
    root = lab.ROOT / ('frontend-user' if unit == 'web' else 'frontend-admin')
    cmd = [shutil.which('npm.cmd'), 'run', 'dev']
    local = dict(runner.clean_env(), npm_config_offline='true', npm_config_update_notifier='false',
                 NO_COLOR='1', FORCE_COLOR='0')
    # dev-client rejects unexpected destinations before making any HTTP request.
    rejected = subprocess.run(cmd, cwd=root, env=dict(local, ENJOY_BACKEND_PORT='8088'),
                              creationflags=subprocess.CREATE_NO_WINDOW, timeout=20, capture_output=True)
    assert rejected.returncode and b'Expected a local EnjoyRent microservice gateway' in rejected.stderr
    assert runtime.closed(port)
    runner.check()
    if env == 'test':
        cmd += ['--', '--test']
    info = dict(ui=unit, port=port, rejectedOldPort=True, testFlag=env=='test')
    proc = psutil.Popen(cmd, cwd=root, env=local, creationflags=subprocess.CREATE_NO_WINDOW,
                        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    started = proc.create_time()
    try:
        for _ in range(80):
            runner.check()
            if proc.poll() is not None:
                raise RuntimeError('npm dev exited prematurely')
            if runner.ready(env, unit):
                break
            time.sleep(.3)
        else:
            raise RuntimeError('Vite did not start')
        nodes = [p for p in proc.children(recursive=True)
                 if p.name().lower() == 'node.exe' and any('dev-client.mjs' in a for a in p.cmdline())]
        assert len(nodes) == 1 and nodes[0].create_time() >= started
        listening = [(s.laddr.ip, s.laddr.port) for s in nodes[0].net_connections('tcp')
                     if s.status == psutil.CONN_LISTEN]
        assert listening == [('127.0.0.1', port)]
        deploy.proxy(env,unit)
        info.update(pid=nodes[0].pid, gateway=runner.port(env,'gateway'), proxy=True)
    finally:
        if proc.is_running() and proc.create_time() == started:
            owned = [proc] + proc.children(recursive=True)
            for item in reversed(owned):
                try:
                    if item.is_running() and item.create_time() >= started:
                        item.terminate()
                except psutil.NoSuchProcess:
                    pass
            _, alive = psutil.wait_procs(owned, timeout=8)
            if alive:
                raise RuntimeError('Check process tree of npm invocation')
    assert runtime.closed(port)
    return dict(**info, closed=True)


def run(env):
    if env not in lab.ENVS or not __debug__:
        raise RuntimeError('Select dev or test with assertions')
    with deploy.operation_lock():
        runner.check()
        if not runner.owned(runner.path(env,'gateway')) or not runner.ready(env,'gateway'):
            raise RuntimeError('Start the corresponding managed backend')
        entries = [test_frontend(env, unit) for unit in ('web','admin')]
        runner.check()
        name = env+'-'+datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ-')+secrets.token_hex(4)
        folder = runtime.DEST/'npm'
        folder.mkdir(exist_ok=True)
        lab.write_json(folder/(name+'.json'),dict(environment=env,passed=True,entries=entries))
        print('Verified dev-client entrypoints',name)


if __name__ == '__main__':
    run(sys.argv[1])
