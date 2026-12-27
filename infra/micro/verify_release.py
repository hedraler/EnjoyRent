"""Small release verification. Creates only disposable login sessions."""
from datetime import datetime, timezone
import json
import secrets
import sys

import checkpoint
import lab
import runner
import verify_independence as status
from verify_balances import Audit
from verify_identity import Client

DEST = checkpoint.EVIDENCE.parent / "06" / "release"
TESTS = {
    "tenant": ("me", "me/transactions", "me/coupons", "me/support-cases", "me/business-notices",
               "me/unread-counts", "agent/v1/sessions"),
    "owner": ("owner/workspace/overview", "owner/coupon-campaigns", "wallet"),
    "creator": ("creator/rewards",),
    "admin": ("admin/accounts?size=1", "admin/operation-events?size=1", "admin/support-cases?size=1"),
}


def verify(env, live=True, output=None):
    runner.check()
    if env not in lab.ENVS:
        raise ValueError('Expected dev or test')
    if output is None:
        output = DEST / (env + '-' + secrets.token_hex(6))
    output.mkdir(parents=True, exist_ok=True)
    report = dict(environment=env, started=datetime.now(timezone.utc).isoformat(), live=live, passed=False)
    try:
        import protected_state
        identity=protected_state.verify(env)
        report['protectedState']=dict(readyFiles=protected_state.files_ready(env),volumes=len(identity['volumes']),
                keyFiles=len(identity['keys'][env]),sqliteTables=identity['sqlite'][env])
        runtime = status.runtime(env, 'current', destination=output)
        report['units'] = len(runtime['units'])
        report['mail'] = json.loads(runner.path(env,'user').read_text('utf8')).get('mail', 'local')
        report['port'] = runner.port(env, 'gateway')
        report['database'] = Audit(env).audit()
        # Historical artifacts can be selected for the rollback exercise only.
        import releases
        from zipfile import ZipFile
        with ZipFile(releases.copy(env,'gateway')) as archive:
            probe='BOOT-INF/classes/com/enjoyrent/edge/HealthCompatibility.class' in archive.namelist()
        if not probe and releases.selected(env,'gateway')==releases.built('gateway'):
            raise AssertionError('The active build must support all original health paths')
        report['healthCompatibility']=probe
        if probe:
            checks=Client(env)
            report['probes']=checks.out
            assert checks.request('health','/api/health').json()==dict(status='UP',application='enjoy-gateway')
            ready=checks.request('infra','/actuator/health/infra').json()
            assert ready['status']=='UP' and set(ready['services'])==set(lab.SERVICES)
            assert set(ready['components'])=={'db','redis','cachePermit'}
            assert all(v=={'status':'UP'} for k in ('services','components') for v in ready[k].values())
            assert all(x['request'] for x in checks.out)
            report['dependencies']=ready
        if live:
            c = Client(env)
            report['http'] = c.out
            for route in ('posts?size=3','posts?q=杭州&size=3','discovery/posts?size=3','coupon-campaigns?size=3'):
                response = c.request(route.split('?')[0], '/api/'+route)
                assert response.json()['code'] == 0
            listings=c.request('publicListings','/api/properties?size=5').json()['data']['items']
            assert listings
            for item in listings:
                assert not set(item).intersection({'address','ownershipFileId','housingApplicationId','verifiedOwnerId'})
                assert item['status']=='APPROVED' and item['published'] and not item['history']
            report['publicListingsRedacted']=len(listings)
            for role, paths in TESTS.items():
                login = c.login('demo_'+role)
                token = login['accessToken']
                try:
                    for path in paths:
                        r = c.request(role+'_'+path.split('?')[0],'/api/'+path,token=token)
                        assert r.headers.get('X-Request-ID')
                        if path.startswith('agent/'):
                            assert r.json() is not None
                        else:
                            assert r.json()['code'] == 0
                    if role == 'tenant':
                        c.request('denyAdmin','/api/admin/accounts',403,token)
                        c.request('denyDirect','/api/me',401,token,endpoint=runner.url(env,'user'))
                finally:
                    runner.check()
                    c.logout(login['refreshToken'])
                c.request('revoked','/api/me',401,token)
        runner.check()
        report['ended'] = datetime.now(timezone.utc).isoformat()
        report['passed'] = True
    finally:
        lab.write_json(output/'verification.json',report)
    print('PASS',env,'release checks',output.name,'HTTP',len(report.get('http',[])),'new cloud calls 0')


if __name__=='__main__':
    verify(sys.argv[1],'--health' not in sys.argv)
