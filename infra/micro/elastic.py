"""Provision one role per environment on a loopback-only single node. Never print authentication fields."""
import lab,runner,secrets,requests,json,time,sys
from checkpoint import EVIDENCE
BASE='http://127.0.0.1:29200'
def session(env):
    s=requests.Session()
    s.trust_env=False
    if env=='admin':s.auth=('elastic',lab.config()['ES_PASSWORD'])
    else:
        assert env in lab.SERVER_ENVS
        s.auth=('erms_'+env,(lab.LOCAL/env/'keys/elastic.key').read_text('ascii'))
    return s
def up():
    runner.check()
    lab.compose('--profile','search','up','-d','--wait','--wait-timeout','200','elastic',timeout=255,show=True)
    root=session('admin')
    assert root.get(BASE,timeout=5).json()['version']['number']=='9.6.0'
    for env in lab.SERVER_ENVS:
        name='erms_'+env
        path=lab.LOCAL/env/'keys/elastic.key'
        if not path.exists():
            with path.open('x') as f:f.write(secrets.token_hex(24))
        role={'indices':[{'names':['erms-'+env+'-*'],'privileges':['manage','read','write','create_index','view_index_metadata']}],
              'cluster':['monitor']}
        r=root.put(BASE+'/_security/role/'+name,json=role,timeout=8)
        r.raise_for_status()
        root.put(BASE+'/_security/user/'+name,json={'roles':[name],'password':path.read_text('ascii')},timeout=10).raise_for_status()
        user=session(env)
        assert user.get(BASE+'/_security/_authenticate',timeout=4).ok
        other='dev' if env=='test' else 'test'
        assert user.get(BASE+'/erms-'+other+'-posts/_search',timeout=5).status_code==403
    status=root.get(BASE+'/_cluster/health',timeout=5).json()
    assert status['status']!='red'
    out=EVIDENCE.parent/('06' if 'exercise' in lab.SERVER_ENVS else '03')
    out.mkdir(exist_ok=True)
    lab.write_json(out/('elastic-bench.json' if 'bench' in lab.SERVER_ENVS else 'elastic.json'),dict(version='9.6.0',health=status['status'],nodes=status['number_of_nodes'],
                                          otherEnvironmentDenied=True,clients=list(lab.SERVER_ENVS),port=29200))
    print('Elasticsearch 9.6.0',status['status'],'isolated roles',len(lab.SERVER_ENVS))
if __name__=='__main__':up()
