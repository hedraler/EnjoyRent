"""Layered local tests. No user environment, provider credentials or legacy runtime ports."""
from __future__ import annotations

import argparse
import os
import re
import secrets
import shutil
import subprocess
import sys
import time

import checkpoint
import lab
import runner


class Suite:
    def __init__(self):
        self.id = time.strftime('%Y%m%d-%H%M%S')+'-'+secrets.token_hex(4)
        self.out = checkpoint.EVIDENCE.parent / '06' / 'checks' / self.id
        self.local = lab.LOCAL / 'checks' / self.id
        self.out.mkdir(parents=True)
        self.local.mkdir(parents=True)
        self.report = dict(id=self.id, steps=[], passed=False)
        self.vars = runner.clean_env()
        self.vars.update(JAVA_HOME=str(runner.jdk21()),
                         PATH=str(runner.jdk21()/'bin')+os.pathsep+os.environ['PATH'],
                         MAVEN_OPTS='-Xmx448m -XX:ActiveProcessorCount=3 -Dfile.encoding=UTF-8',
                         PYTHONIOENCODING='utf-8', PYTHONDONTWRITEBYTECODE='1', PYTHON_DOTENV_DISABLED='1',
                         PLAYWRIGHT_HTML_OPEN='never', npm_config_update_notifier='false',
                         OPENBLAS_NUM_THREADS='1', OMP_NUM_THREADS='1')
        self.venv = lab.AGENT/'.venv/Scripts/python.exe'
        self.host = [sys.executable,'-X','utf8','-B']
        self.agent = [str(self.venv),'-X','utf8','-B']
        self.maven = [shutil.which('mvn.cmd'),'-o','-B','-ntp','-f']
        print('Verification', self.id,flush=True)

    def save(self):
        lab.write_json(self.out/'summary.json',self.report)

    def run(self, name, args, cwd=lab.ROOT, extra=None, kind=None):
        runner.check()
        start = time.perf_counter()
        step = dict(name=name, passed=False)
        if kind == 'fixture':
            selection, = (a.partition('=')[2] for a in args if a.startswith('-Dtest='))
            step['requiredClasses'] = [x.partition('#')[0] for x in selection.split(',')]
        self.report['steps'].append(step)
        self.save()
        print('Running',name,flush=True)
        private = self.local / (name+'.log')
        env = dict(self.vars,**(extra or {}))
        with private.open('xb') as log:
            proc=subprocess.Popen(args,stdout=log,stderr=subprocess.STDOUT,cwd=cwd,env=env,
                                  stdin=subprocess.DEVNULL,creationflags=subprocess.CREATE_NO_WINDOW)
            try:
                while proc.poll() is None:
                    runner.check()
                    try:
                        proc.wait(1)
                    except subprocess.TimeoutExpired:
                        pass
            except BaseException:
                if proc.poll() is None:
                    import psutil
                    owner=psutil.Process(proc.pid)
                    children=owner.children(recursive=True)
                    for task in [owner,*children]:
                        try:task.terminate()
                        except psutil.NoSuchProcess:pass
                raise
        step.update(seconds=round(time.perf_counter()-start,2),exit=proc.returncode)
        self.save()
        if proc.returncode:
            raise RuntimeError(f'{name} failed, see private log {private.name}, run {self.id}')
        runner.check()
        log=re.sub(r'\x1b\[[0-9;]*[mK]','',private.read_text('utf8',errors='replace'))
        import suite_results
        suite_results.verify(name,kind,log,step)
        step['passed']=True
        self.save()
        print('PASS',name,step,flush=True)

    def run_all(self, args):
        runner.check()
        self.report.update(environment=args.env, suites=list(args.parts), passed=False, status='running')
        self.save()
        try:
            self.execute(args)
        except Exception as error:
            # Never persist arbitrary exception messages, response data, tokens or private paths.
            self.report.update(passed=False, status='failed', errorType=type(error).__name__)
            self.save()
            raise

    def execute(self, args):
        modes=args.parts
        groups = ('roles','user-live','admin-live','admin-actions','session-live')
        requested = set(groups) if 'journeys' in modes else set(groups).intersection(modes)
        if requested and args.env!='test':
            raise ValueError('Use only the isolated test stack for synthetic browser journeys.')
        pwsh=os.environ.get("ER_MS_SHELL") or shutil.which("pwsh.exe") or shutil.which("powershell.exe")
        if 'build' in modes:
            self.run('package',self.maven+['backend/pom.xml','package'],kind='maven')
            import releases
            self.report['packagedVersions'] = releases.check_packaged()
            print('Checked packaged versions for all Java services', flush=True)
        elif 'java' in modes:
            self.run('services',self.maven+['backend/pom.xml','test'],kind='maven')
        if 'legacy' in modes:
            self.run('legacy-unit',self.maven+['backend/legacy/pom.xml','test'],kind='maven')
        if 'storage' in modes:
            storage=[pwsh,'-NoProfile','-NonInteractive','-File','infra/scripts/Test-FileStorageLinux.ps1']
            self.run('posix-storage',storage,kind='storage')
            self.run('legacy-posix-storage',storage+['-LegacyModule'],kind='storage')
        if 'database' in modes:
            import legacy_persistence
            legacy_persistence.run(self)
        if set(modes).intersection({'cache','cache-lock','cache-http','cache-payment','redis-auth','topology','topology-java'}):
            import deploy, fixture_suite, protected_state
            with deploy.operation_lock():
                protected_state.verify()
                fixture_suite.run(self, modes)
        if set(modes).intersection({'booking-mq','booking-http','broker'}):
            import deploy, fixture_mq, protected_state
            with deploy.operation_lock():
                protected_state.verify()
                fixture_mq.run(self, args.env, modes)
        if 'offline' in modes:
            self.run('mail',self.host+['infra/micro/test_mail_settings.py'],kind='unit')
            self.run('protected-state',self.host+['infra/micro/test_protected_state.py'],kind='unit')
            self.run('deployment',self.host+['infra/micro/test_deployment.py'],kind='unit')
            self.run('pg-offline',self.host+['-m','unittest','discover','-s','infra/micro','-p','test_pg_*.py'],kind='unit')
            self.run('infra', [pwsh,'-NoProfile','-NonInteractive','-File','infra/scripts/Test-DockerTargetOffline.ps1'],kind='isolation')
            for label,path,pattern in [('migrations','infra/scripts/database','test*.py'),('sentinel','infra/scripts','test_dev_redis_permit.py'),
                                       ('reports','infra/scripts','test_verification_evidence.py')]:
                self.run(label,self.host+['-m','unittest','discover','-s',path,'-p',pattern],kind='unit')
        if 'agent' in modes:
            self.run('agent',self.agent+['-m','pytest','-q','-rs'],cwd=lab.AGENT,kind='pytest')
            self.run('ruff',self.agent+['-m','ruff','check','.'],cwd=lab.AGENT)
        if 'agent-ui' in modes:
            # The original offline demo may be serving web/dist. Never replace that tree.
            import socket
            root=lab.AGENT/'web'
            npm=[shutil.which('npm.cmd'),'run']
            build=self.local/'assistant-dist'
            output=self.local/'assistant-results'
            assert not build.exists() and not output.exists()
            self.run('assistant-build',npm+['build','--','--outDir',str(build)],cwd=root)
            assert (build/'index.html').is_file()
            with socket.socket() as port:
                port.bind(('127.0.0.1',18018))
            self.run('assistant-browser',npm+['test:ui','--','--output',str(output)],cwd=root,
                     extra=dict(RENT_UI_TEST_BUILD=str(build)),kind='browser')
        if 'agentmysql' in modes:
            import agent_mysql
            agent_mysql.run(self)
        if 'frontend' in modes or 'browser' in modes:
            for ui in ('user','admin'):
                root=lab.ROOT/('frontend-'+ui)
                npm=[shutil.which('npm.cmd'),'run']
                self.run(ui+'-build',npm+['build'],cwd=root)
                if ui=='user':
                    self.run('user-unit',npm+['test','--','--maxWorkers=1'],cwd=root,kind='vitest')
                if 'browser' in modes:
                    self.run(ui+'-browser',npm+['test:e2e'],cwd=root,kind='browser')
        if 'contracts' in modes:
            import export_contract, validate_openapi, verify_contract_http
            export_contract.export(check=True)
            validate_openapi.main()
            result=verify_contract_http.run(args.env, self.out)
            self.report['contracts']={k:result[k] for k in ('passed','schemaSha256','uniqueOperations','collectionGets','requests')}
            self.save()
        if 'live' in modes or requested:
            import verify_release
            verify_release.verify(args.env,live=True,output=self.out)
            self.report['live']=True
            self.save()
        if 'roles' in requested:
            self.run('four-roles',self.host+['infra/micro/verify_roles.py'],kind='journey')
        if requested:
            node=shutil.which('node.exe')
            for group,title,ui,script in [('user-live','user-journeys','user','windows-suite'),
                    ('admin-live','admin-views','admin','windows-admin-live'),
                    ('admin-actions','admin-decisions','admin','windows-admin-actions'),
                    ('session-live','session-tabs','user','windows-session-live')]:
                if group in requested:
                    self.run(title,[node,f'e2e/{script}.mjs'],cwd=lab.ROOT/('frontend-'+ui),kind='journey')
            verify_release.verify(args.env,live=False,output=self.out/'after')
        runner.check()
        if self.report.get('fixtures'):
            import fixture_report
            proof = fixture_report.collect(self.report)
            lab.write_json(self.out/'fixture-metrics.json', proof)
            self.report['verifiedFixtureCounts'] = proof['scopeCases']
        runner.check()
        self.report.update(passed=True,status='passed')
        self.save()
        print('VERIFIED',self.id,flush=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('env',choices=lab.ENVS)
    parser.add_argument('parts',nargs='+',choices=('build','java','legacy','storage','database','agentmysql','agent-ui','offline','agent','frontend','browser','live','contracts','journeys','roles','user-live','admin-live','admin-actions','session-live','cache','cache-lock','cache-http','cache-payment','redis-auth','topology','topology-java','booking-mq','booking-http','broker'))
    if not __debug__:raise RuntimeError('Assertions are required')
    runner.check()
    Suite().run_all(parser.parse_args())
