"""Shared fixtures for browser scenarios. The only target is the isolated test gateway."""
import io
import json
import re
import secrets
import subprocess
import sys
import traceback
import uuid
from pathlib import Path

from PIL import Image
import lab
import runner
from checkpoint import EVIDENCE
from trade_test import TestLab
from verify_identity import issue

class Suite(TestLab):
    def __init__(self, scenario):
        if not __debug__ or not re.fullmatch('[a-z-]+',scenario):
            raise RuntimeError('Requires Python assertions and a named scenario')
        runner.check()
        for name in (*runner.JAVA,'mailbox','agent','web','admin'):
            assert runner.owned(runner.path('test',name)) and runner.ready('test',name),name
        self.scenario=scenario
        self.secret='Xa9!'+secrets.token_hex(13)
        self.run=str(uuid.uuid4())
        self.proof=EVIDENCE.parent/'06'/scenario/self.run
        self.proof.mkdir(parents=True)
        print('RUN',scenario,self.run,flush=True)
        self.sessions=[]
        self.names={}
        self.report=dict(scenario=scenario,run=self.run,environment='test',passed=False)
        super().__init__('test')
        self.sessions.extend(self.people.values())
        self.report['steps']=self.client.out
        self.report['users']={}
        health=self.client.request('local-index','/api/agent/v1/health').json()
        assert health['index']['environment']=='test' and health['vectors']=='offline'

    def add(self,role):
        assert role not in self.people and re.fullmatch('[a-z_]{1,14}',role)
        name=role+'_'+secrets.token_hex(6)
        account=dict(email=secrets.token_hex(9)+'@example.invalid',username=name,password=self.secret)
        issue(self.client,account)
        uid=self.client.request('signup','/api/auth/register',201,body=account).json()['data']['id']
        self.names[role]=name
        self.report['users'][role]=uid
        self.relogin(role)
        return uid

    def relogin(self,role):
        session=self.client.login(self.names[role],self.secret)
        assert session['user']['id']==self.report['users'][role]
        self.people[role]=session
        self.sessions.append(session)

    def jpeg(self,role,purpose='PUBLIC_IMAGE'):
        stream=io.BytesIO()
        Image.new('RGB',(130,94),(60,secrets.randbelow(200),142)).save(stream,format='JPEG')
        return self.client.request('image','/api/files',201,self.people[role]['accessToken'],method='POST',
            files={'file':('image.jpg',stream.getvalue(),'image/jpeg')},data={'purpose':purpose}).json()['data']['id']

    def browser(self,script,args=(),settings=None):
        runner.check()
        assert re.fullmatch('[a-z-]+',script)
        env=runner.clean_env()
        env.update(ENJOY_BROWSER_RUN=self.run,ENJOY_BROWSER_KIND=self.scenario,ENJOY_BROWSER_MODE='micro')
        if settings:env.update(settings)
        cmd=['node','frontend-user/e2e/'+script+'.mjs',*map(str,args)]
        res=subprocess.run(cmd,cwd=lab.ROOT,env=env,encoding='utf8',errors='replace',timeout=260,
                           stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
                           creationflags=subprocess.CREATE_NO_WINDOW)
        # Playwright errors can contain rendered private fields. Keep stack locations only.
        lines=re.findall(r'([a-z-]+\.mjs):(\d+):\d+',res.stdout)
        self.report['browser']=dict(script=script,exitCode=res.returncode,locations=lines[-8:],
            captures=[p.name for p in self.proof.glob('*.png')])
        print('BROWSER',script,res.returncode,lines[-8:],flush=True)
        runner.check()
        assert res.returncode==0

    def close(self,passed):
        for s in self.sessions:self.client.logout(s['refreshToken'])
        self.report['passed']=passed
        lab.write_json(self.proof/'summary.json',self.report)

def run(name,operation):
    test=None
    success=False
    try:
        test=Suite(name)
        operation(test)
        success=True
        print('PASS',name,test.run)
    except Exception as exc:
        print('FAILED',type(exc).__name__,[(Path(x.filename).name,x.lineno) for x in traceback.extract_tb(exc.__traceback__)][-9:])
        sys.exit(1)
    finally:
        if test:test.close(success)
