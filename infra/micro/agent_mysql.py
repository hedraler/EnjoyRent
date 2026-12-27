"""Run the opt-in Agent test with its exact schema and no access to the user's compose.env."""
from __future__ import annotations
import re
import secrets
import tempfile
import time
from pathlib import Path

import pymysql

import lab
import runner


def run(suite):
    runner.check()
    with tempfile.TemporaryDirectory(dir=suite.local,prefix='agent-it-') as temp:
        network_name='er-ms-agent-it-'+secrets.token_hex(7)
        label='enjoyrent.fixture='+network_name
        network=lab.docker('network','create','--driver','bridge','--opt',
                           'com.docker.network.bridge.enable_icc=false','--label',label,network_name).strip()
        assert re.fullmatch('[0-9a-f]{64}',network)
        container=None
        try:
            root=Path(temp).resolve()
            (root/'runtime').mkdir()
            keydir=root/'mysql-auth'
            keydir.mkdir()
            # The private mount holds ephemeral local passwords, never command-line parameters.
            password=secrets.token_hex(24)
            (keydir/'admin').write_text(secrets.token_hex(28),encoding='ascii')
            (keydir/'fixture').write_text(password,encoding='ascii')
            container=lab.docker('run','--rm','-d','--pull=never','--label',label,'--network',network_name,
                    '--security-opt','no-new-privileges','--tmpfs','/var/lib/mysql:rw,nosuid,nodev,size=320m',
                    '--tmpfs','/var/run/mysqld:rw,noexec,nosuid,nodev,size=8m','--memory','640m','--cpus','1.5',
                    '--mount',f'type=bind,src={keydir},dst=/run/secrets,readonly',
                    '-p','127.0.0.1::3306','-e','MYSQL_DATABASE=rent_agent','-e','MYSQL_USER=fixture',
                    '-e','MYSQL_PASSWORD_FILE=/run/secrets/fixture','-e','MYSQL_ROOT_PASSWORD_FILE=/run/secrets/admin',
                    'mysql:8.4','--skip-log-bin','--innodb-buffer-pool-size=48M','--innodb-redo-log-capacity=32M',
                    '--max-connections=24','--performance-schema=OFF').strip()
            assert re.fullmatch('[0-9a-f]{64}',container)
            binding=lab.docker('port',container,'3306/tcp').strip()
            assert re.fullmatch(r'127\.0\.0\.1:\d+',binding)
            port=int(binding.split(':')[1])
            for _ in range(100):
                runner.check()
                try:
                    with pymysql.connect(host='127.0.0.1',user='fixture',password=password,port=port,
                               database='rent_agent',connect_timeout=2,read_timeout=2) as db, db.cursor() as cur:
                        cur.execute('SELECT DATABASE(),CURRENT_USER()')
                        assert cur.fetchone()==('rent_agent','fixture@%')
                        cur.execute('SHOW TABLES')
                        assert not cur.fetchall()
                    break
                except pymysql.MySQLError:
                    time.sleep(.6)
            else:
                raise RuntimeError('Agent test instance did not start')
            (root/'runtime/compose.env').write_text(f'RENT_MYSQL_URL=mysql://fixture:{password}@127.0.0.1:{port}/rent_agent\n',encoding='ascii')
            target=str(lab.AGENT/'tests/test_booking_mysql.py')
            suite.run('agent-mysql',suite.agent+['-m','pytest','-p','no:cacheprovider','--tb=no','-q',target],cwd=root,
                      extra=dict(RENT_BOOKING_MYSQL_TEST='1',PYTHONPATH=str(lab.AGENT)),kind='pytest')
            assert suite.report['steps'][-1]['success']==1 and not suite.report['steps'][-1]['skipped']
        finally:
            ids=lab.docker('ps','-a','--filter','label='+label,'--no-trunc','-q').split()
            if ids:
                assert ids==[container]
                lab.docker('stop','-t','15',container)
            if lab.docker('network','inspect','--format','{{index .Labels "enjoyrent.fixture"}}',network).strip()==network_name:
                lab.docker('network','rm',network)
    assert not lab.docker('ps','-a','--filter','label='+label,'-q').strip()
    assert not lab.docker('network','ls','--filter','label='+label,'-q').strip()
    suite.report['agentMysql']=dict(image='mysql:8.4',loopbackOnly=True,temporaryStorage=True,
                                   cleanStart=True,containerRemoved=True,networkRemoved=True)
    suite.save()
