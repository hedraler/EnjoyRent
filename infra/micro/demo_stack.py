"""Build and test the independent offline RentAgent compose stack on loopback:24618.

Each invocation uses new project, image tags, MySQL, Redis, state and output paths.
The customer's running demo and its historical reports are never targets.
"""
from __future__ import annotations

import json
import hashlib
import re
import secrets
import shutil
import subprocess
import sys
import time

import lab
import deploy
import runner
import verify_independence as runtime

PORT=24618
ROOT=lab.AGENT
LABEL='org.enjoyrent.demo-check'
FILES={'api':'Dockerfile','web':'deploy/Dockerfile.web'}


def tag(which, run):
    if which not in FILES or not re.fullmatch(r'demo-[a-f0-9]{12}',run):
        raise RuntimeError('Bad local demo tag')
    return 'rentagent-'+which+':erms-'+run


def local_builder():
    runner.check()
    if not runtime.closed(PORT) or lab.PROJECT!='er-ms-261218':
        raise RuntimeError('Unexpected project or occupied independent demo port')
    report=lab.docker('buildx','inspect','desktop-linux')
    for name,value in [('Driver','docker'),('Endpoint','desktop-linux'),('Status','running')]:
        if re.findall(r'(?m)^\s*'+name+r':\s*(\S+)',report)!=[value]:
            raise RuntimeError('Only the local desktop-linux Docker builder may be used')


def checked_images(run):
    images={}
    for key in FILES:
        name=tag(key,run)
        fmt='{{.Id}}|{{index .Config.Labels "'+LABEL+'"}}'
        digest,owner=lab.docker('image','inspect','--format',fmt,name).strip().split('|')
        if not re.fullmatch(r'sha256:[a-f0-9]{64}',digest) or owner!=run:
            raise RuntimeError('Image ownership mismatch')
        images[key]=dict(name=name,id=digest)
    return images


def invoke(logpath,command,env,timeout,*,cwd=ROOT):
    runner.check()
    import psutil
    start=time.monotonic()
    with logpath.open('xb') as log:
        proc=psutil.Popen(command,cwd=cwd,env=env,stdin=subprocess.DEVNULL,stdout=log,stderr=subprocess.STDOUT,
                          creationflags=subprocess.CREATE_NO_WINDOW)
        try:
            while proc.poll() is None:
                runner.check()
                if time.monotonic()-start>timeout:
                    raise TimeoutError('Demo action timeout')
                time.sleep(.5)
        finally:
            if proc.is_running():
                for child in [*proc.children(recursive=True),proc]:
                    try:child.terminate()
                    except psutil.NoSuchProcess:pass
    runner.check()
    if proc.returncode!=0:
        raise RuntimeError('Check private log '+logpath.name+' for '+logpath.parent.name)
    return round(time.monotonic()-start,2)


def build():
    local_builder()
    run='demo-'+secrets.token_hex(6)
    local=lab.LOCAL/'demo-compose'/run
    local.mkdir(parents=True)
    print('Building local standalone demo',run,flush=True)
    env=runner.clean_env()
    times={}
    for key,dockerfile in FILES.items():
        name=tag(key,run)
        if lab.docker('image','ls','-q',name).strip():
            raise RuntimeError('Unexpected existing tag')
        command=[shutil.which('docker.exe'),'--context','desktop-linux','build','--builder','desktop-linux',
                 '--pull=false','--progress=plain','--label',LABEL+'='+run,'-t',name,'-f',dockerfile,'.']
        times[key]=invoke(local/(key+'.log'),command,env,1500)
        print('Built',key,times[key],flush=True)
    images=checked_images(run)
    lab.write_json(local/'images.json',dict(buildSeconds=times,images=images))
    print('Ready',run,flush=True)


def check(run):
    local_builder()
    images=checked_images(run)
    base=lab.LOCAL/'demo-compose'/run
    saved=json.loads((base/'images.json').read_text('utf8'))
    if saved['images']!=images:raise RuntimeError('Different demo artifacts')
    uid='demo-'+secrets.token_hex(6)
    name=lab.PROJECT+'-'+uid
    folder=lab.LOCAL/'demo-compose'/uid
    folder.mkdir(parents=True)
    token='com.docker.compose.project='+name
    print('Isolated demo',uid,flush=True)
    for args in [('ps','-aq'),('volume','ls','-q'),('network','ls','-q')]:
        if lab.docker(*args,'--filter','label='+token).strip():raise RuntimeError('Demo already exists')
    for suffix in ('mysql','state'):
        if lab.docker('volume','ls','--format','{{.Name}}','--filter','name='+name+'_'+suffix).strip():
            raise RuntimeError('Volume name collision')
    if lab.docker('network','ls','-q','--filter','name='+name+'_default').strip():
        raise RuntimeError('Network name collision')
    env=folder/'demo.env'
    with env.open('x',encoding='ascii') as stream:
        for key,value in dict(RENT_PORT=PORT, RENT_TAG='erms-'+run,
                              RENT_DB_PASSWORD=secrets.token_hex(24),RENT_DB_ROOT_PASSWORD=secrets.token_hex(32)).items():
            stream.write(f'{key}={value}\n')
    compose=['compose','-p',name,'--env-file',str(env),'-f',str(ROOT/'compose.yaml')]
    command=[shutil.which('docker.exe'),'--context','desktop-linux',*compose]
    services={'api','web','redis','mysql'}
    assert set(lab.docker(*compose,'config','--services').split())==services
    def inventory(active):
        ids=lab.docker('ps','-aq','--filter','label='+token).split()
        if not ids:return {}
        fmt=('{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.service"}}'
             '|{{.Image}}|{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{end}}|{{json .NetworkSettings.Ports}}'
             '|{{range .Mounts}}{{if eq .Type "volume"}}{{.Name}} {{end}}{{end}}')
        result={}
        for line in lab.docker('inspect','--format',fmt,*ids).splitlines():
            group,service,digest,status,health,ports,volumes=line.split('|')
            if group!=name or service not in services or service in result:raise RuntimeError('Wrong demo project')
            if service in images and digest!=images[service]['id']:raise RuntimeError('Wrong image')
            result[service]=dict(image=digest,status=status,health=health,volumes=volumes.split())
            if active:
                assert status=='running' and health=='healthy'
                bindings={k:v for k,v in (json.loads(ports) or {}).items() if v}
                assert bindings==({'8080/tcp':[dict(HostIp='127.0.0.1',HostPort=str(PORT))]} if service=='web' else {})
        if active:
            assert set(result)==services
            for key,suffix in [('api','state'),('mysql','mysql')]:
                assert result[key]['volumes']==[name+'_'+suffix]
        return result
    historic=[ROOT/'reports'/p for p in ('compose-browser.json','compose.json')]
    def fingerprints():
        return [hashlib.sha256(p.read_bytes()).hexdigest() if p.is_file() else None for p in historic]
    before=fingerprints()
    evidence=runtime.DEST/'demo-compose'
    evidence.mkdir(exist_ok=True)
    target=evidence/(uid+'.json')
    report=dict(project=name,run=uid,build=run,passed=False,**saved)
    lab.write_json(target,report)
    local_builder()
    try:
        report['startSeconds']=invoke(folder/'up.log',command+['up','-d','--no-recreate','--no-build','--pull','never',
                                  '--wait','--wait-timeout','180'],runner.clean_env(),240)
        report['live']=inventory(True)
        lab.write_json(target,report)
        variables=dict(runner.clean_env(),RENT_DEMO_TEST_PORT=str(PORT),RENT_DEMO_RUN=uid,
                       PLAYWRIGHT_HTML_OPEN='never',npm_config_offline='true')
        cmd=[shutil.which('node.exe'),'node_modules/@playwright/test/cli.js','test','-c','playwright.compose.config.ts',
             '--output',str(folder/'results')]
        report['browserSeconds']=invoke(folder/'playwright.log',cmd,variables,125,cwd=ROOT/'web')
        result=json.loads((ROOT/'runtime'/'compose-checks'/uid/'compose-browser.json').read_text('utf8'))
        assert result['cloudCalls']==0 and result['originCount']==1 and result['jsErrors']==0
        assert result['retrieval']['keywordBackend']=='mysql-ngram'
        assert result['retrieval']['vectorBackend']=='cosine/local-hash'
        assert result['health']['mode']=='demo' and result['health']['vectors']=='offline'
        assert result['bookingSteps']==['empty calendar','reloaded draft','REQUESTED','WITHDRAWN']
        report.update({key:result[key] for key in ('entry','contentType','bookingSteps','jsErrors','originCount','runId')})
        report['engines']={key:result['retrieval'][key] for key in ('vectorBackend','keywordBackend')}
        report['browserCloudCalls']=result['cloudCalls']
    finally:
        if inventory(False):
            lab.docker(*compose,'stop','-t','20',timeout=90)
        stopped=inventory(False)
        report['stopped']=all(d['status'] in ('exited','created') for d in stopped.values()) and runtime.closed(PORT)
        report['historicUnchanged']=before==fingerprints()
        lab.write_json(target,report)
    runner.check()
    assert report['stopped'] and report['historicUnchanged']
    report.update(passed=True)
    lab.write_json(target,report)
    print('Independent demo verified and stopped',uid)


if __name__=='__main__':
    if not __debug__:raise RuntimeError('Assertions required')
    if sys.argv[1:]==['build']:build()
    elif len(sys.argv)==3 and sys.argv[1]=='check':
        with deploy.operation_lock():check(sys.argv[2])
    else:raise ValueError('Expected build or check RUN')
