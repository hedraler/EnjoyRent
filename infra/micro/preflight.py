"""Read-only readiness checks for the already provisioned Windows installation.

Do not initialize anything if state or containers are missing. The evidence file is
outside of both repositories. No model request, schema update or service restart.
"""
from __future__ import annotations

from datetime import datetime, timezone
import importlib.metadata as metadata
import json
import os
from pathlib import Path
import platform
import re
import secrets
import shutil
import subprocess
import sys

import lab
import protected_state
import releases
import runner


def requirements(*paths):
    pins = {}
    for path in paths:
        for raw in path.read_text('utf8').splitlines():
            line = raw.split('#',1)[0].strip()
            if not line or line.startswith('-r '):
                continue
            package, equals, version = line.partition('==')
            if not equals:
                raise RuntimeError('Expected pinned dependencies in ' + path.name)
            name = package.split('[')[0]
            if pins.setdefault(name,version) != version:
                raise RuntimeError('Inconsistent dependency pin for ' + name)
    return pins


def dependency_status(pins, versions, label):
    missing = sorted(k for k in pins if not versions.get(k))
    different = sorted(k for k in pins if versions.get(k) and versions[k]!=pins[k])
    if missing:
        raise RuntimeError(label+' dependencies missing: '+', '.join(missing))
    if different:
        print(label,'versions differ from the tested versions:', ', '.join(different), flush=True)
    return dict(versions=versions,different=different)


def execute(args, home=None):
    runner.check()
    env = runner.clean_env()
    java = runner.jdk21()
    env.update(JAVA_HOME=str(java),PATH=str(java/'bin')+os.pathsep+env['PATH'],
               npm_config_offline='true', npm_config_update_notifier='false',
               PYTHON_DOTENV_DISABLED='1', PYTHONUTF8='1')
    if not args[0] or not Path(args[0]).is_file():
        raise RuntimeError('Executable unavailable: '+(home or 'system tool'))
    proc=subprocess.run(args,stdin=subprocess.DEVNULL,capture_output=True,timeout=30,cwd=lab.ROOT,env=env,
                        creationflags=subprocess.CREATE_NO_WINDOW)
    if proc.returncode:
        raise RuntimeError('Cannot read '+(home or 'tool')+' version')
    return proc.stdout.decode('utf8',errors='replace').strip()


def packages():
    if sys.version_info<(3,11):
        raise RuntimeError('Select Python 3.11 or later for deployment')
    pins=requirements(lab.HERE/'requirements.txt')
    def installed(names):
        result={}
        for k in names:
            try:
                result[k]=metadata.version(k)
            except metadata.PackageNotFoundError:
                result[k]=None
        return result
    host=dependency_status(pins,installed(pins),'Micro')
    pins=requirements(lab.HERE/'requirements-contracts.txt')
    sys.path.insert(0,str(lab.LOCAL/'contract-checker'))
    try:
        contracts=dependency_status(pins,installed(pins),'OpenAPI')
    finally:
        sys.path.pop(0)
    python=lab.AGENT/'.venv/Scripts/python.exe'
    pins=requirements(*(lab.AGENT/name for name in ('requirements.txt','requirements-dev.txt','requirements-vectors.txt')))
    code="""import json,sys,platform,importlib.metadata as meta
out={}
for name in sys.argv[1:]:
    try:out[name]=meta.version(name)
    except meta.PackageNotFoundError:out[name]=None
print(json.dumps([platform.python_version(),out]))"""
    version, versions=json.loads(execute([str(python),'-B','-I','-c',code,*pins],'Agent Python'))
    return {'python':platform.python_version(),'host':host,'contracts':contracts,'agentPython':version,
            'agent':dependency_status(pins,versions,'Agent')}


def tools():
    jdk=runner.jdk21()
    java=re.search(r'(?m)^JAVA_VERSION="([^"]+)"',(jdk/'release').read_text('utf8'))[1]
    raw=execute([shutil.which('mvn.cmd'),'-version'],'Maven')
    maven=re.search(r'Apache Maven ([0-9.]+)',raw)
    if not maven:
        raise RuntimeError('Missing Maven version')
    node=execute([shutil.which('node.exe'),'--version'],'node').lstrip('v')
    if tuple(map(int,node.split('.'))) < (22,18,0):
        raise RuntimeError('Expected Node >=22.18.0')
    npm=execute([shutil.which('npm.cmd'),'--version'],'npm')
    clients={}
    for name in ('user','admin','assistant'):
        root=lab.AGENT/'web' if name == 'assistant' else lab.ROOT/('frontend-'+name)
        label='rent-agent/web' if name == 'assistant' else 'frontend-'+name
        package=json.loads((root/'package.json').read_text('utf8'))
        required={**package['dependencies'],**package['devDependencies']}
        locked=json.loads((root/'package-lock.json').read_text('utf8'))['packages']
        actual={}
        for module in required:
            key='node_modules/'+module
            if not (root/key/'package.json').is_file():
                raise RuntimeError('Run npm ci in '+label+' before starting')
            actual[module]=json.loads((root/key/'package.json').read_text('utf8'))['version']
            if actual[module]!=locked[key]['version']:
                raise RuntimeError('Check '+label+' lockfile: '+module)
        clients[name]=actual
    return dict(java=java,maven=maven[1],node=node,npm=npm,clients=clients)


def listeners():
    import psutil
    sockets={}
    for con in psutil.net_connections(kind='tcp'):
        if con.status==psutil.CONN_LISTEN and con.laddr:
            sockets.setdefault(con.laddr.port,[]).append((con.laddr.ip,con.pid))
    if any(p in sockets for p in (23888,23889)):
        raise RuntimeError('Close the comparison runtime before starting an application')
    info={}
    for env in lab.SERVER_ENVS:
        active=[]
        for s in (*runner.PORTS,'demo'):
            handle=runner.owned(runner.path(env,s))
            owned=set()
            if handle:
                active.append(s)
                owned={handle.pid,*(p.pid for p in handle.children(recursive=True))}
            ports=[runner.port(env,s)]
            if s=='mailbox':
                ports.append(ports[0]+1)
            for p in ports:
                if any(ip!='127.0.0.1' or pid not in owned for ip,pid in sockets.get(p,[])):
                    raise RuntimeError('Unexpected listener on port '+str(p))
                if handle and p not in sockets:
                    raise RuntimeError('Registered unit does not listen on port '+str(p))
        info[env]=active
    return info


def inspect(env):
    runner.check()
    import checkpoint
    if env not in lab.ENVS or not __debug__:
        raise RuntimeError('Select dev or test with assertions enabled')
    result=dict(environment=env,
                dependencies=packages(),tools=tools())
    active=lab.runtime(env)
    if active:
        if active.postgres:
            pins=requirements(lab.HERE/'requirements-postgresql.txt')
            drivers={name:metadata.version(name) for name in pins}
            result['dependencies']['postgres']=dependency_status(pins,drivers,'PostgreSQL')
        result['targets']=active.verify()
    identity=protected_state.verify()
    result.update(registered=listeners(),volumes=len(identity['volumes']),
                  configurationFiles=len(identity['common']),keyFiles={k:len(v) for k,v in identity['keys'].items()},
                  javaArtifacts={k:releases.selected(env,k).is_file() for k in runner.JAVA})
    for name in ('permit.properties',):
        path=lab.LOCAL/name
        if not path.is_file() or path.resolve()!=path:
            raise RuntimeError('Restore the existing protected Redis permit')
    result['project']=lab.PROJECT
    result['compose']=lab.docker('compose','version','--short').strip()
    result['docker']=lab.docker('version','--format','{{.Server.Version}}').strip()
    services=lab.compose('--profile','*','ps','-a','--services').split()
    required=lab.required_middleware(env)
    if not required.issubset(services):
        raise RuntimeError('Missing deployment containers. Inspect the original volumes and configuration.')
    result['containers']=sorted(services)
    runner.check()
    name=env+'-'+datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ-')+secrets.token_hex(4)
    folder=checkpoint.EVIDENCE.parent/'06'/'preflight'
    folder.mkdir(exist_ok=True,parents=True)
    lab.write_json(folder/(name+'.json'),dict(**result,passed=True))
    print('Preflight',name,'JDK',result['tools']['java'],'Maven',result['tools']['maven'],
          'Node',result['tools']['node'],'Docker',result['docker'],'Compose',result['compose'])
    print('Installed',len(services),'containers,',sum(result['javaArtifacts'].values()),'built Java units')
    print('Managed units',result['registered'])
    return result
