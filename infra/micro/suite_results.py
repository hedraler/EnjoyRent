"""Reject incomplete results, including successful commands missing individual checks."""
import re
import lab


def fixture_scope(name):
    if name == 'legacy-persistence':
        return 'database'
    if name in ('booking-mq-scenario', 'booking-http-scenario'):
        return name.removesuffix('-scenario')
    if name.startswith(('redis-', 'sentinel-', 'topology-')) or name == 'redisson-lock':
        return 'cache'
    return None


def fixture_ports(log):
    ports = {int(p) for p in re.findall(r'(?i)(?:127\.0\.0\.1|localhost|\[::1\]):(\d{1,5})\b', log)}
    if ports.intersection({3306, 6379, 9876, 10909, 10911, 13306, 16379, 26379,
                           *range(17379,17382), *range(18379,18382),
                           *range(27379,27382), *range(28379,28382)}):
        raise ValueError('Unexpected connection to a reserved port')
    return ports


def single(log, expression):
    hits=re.findall(expression,log,re.M)
    if len(hits)!=1:
        raise ValueError('Expected exactly one result for '+expression)
    return hits[0]


def maven(name, log, step):
    counts=re.findall(r'(?m)^\[.*?\] Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)\s*$',log)
    assert counts and 'BUILD SUCCESS' in log
    total,failed,errors,skip=map(sum,zip(*(map(int,v) for v in counts)))
    assert total>0 and not failed and not errors
    executed=re.findall(r'(?m)^\[.*?\] Tests run: ([1-9]\d*), Failures: 0, Errors: 0, Skipped: (\d+), .*? -- in ([\w.$]+)',log)
    classes=[c.rsplit('.',1)[-1] for _,_,c in executed]
    if 'requiredClasses' in step or name == 'legacy-persistence':
        step['loopbackPorts'] = sorted(fixture_ports(log))
    if 'requiredClasses' in step:
        expected=set(step['requiredClasses'])
        assert set(classes) == expected and not skip
        step['temporaryDatabasesClosed']=log.count('WALLET_ISOLATED_TEST_DATABASE_REMOVED=true')
    elif name=='legacy-persistence':
        from legacy_persistence import TESTS
        expected=set(TESTS)
        step['temporaryDatabasesClosed']=log.count('WALLET_ISOLATED_TEST_DATABASE_REMOVED=true')
        assert step['temporaryDatabasesClosed']>0 and skip==0
    else:
        base='src/test/java' if name=='legacy-unit' else 'enjoy-*/src/test/java'
        expected={p.stem for p in (lab.ROOT/'backend').glob(base+'/**/*Test.java')}
    if not expected or expected-set(classes):
        raise ValueError('Missing test class results: '+str(sorted(expected-set(classes))))
    assert sum(int(n) for n,_,_ in executed)==total
    step.update(total=total,success=total-skip,skipped=skip,classes=sorted(classes))
    skipped=[c for _,n,c in executed if int(n)]
    step['skippedClasses']=skipped
    assert not skip or (skip==1 and len(skipped)==1 and skipped[0].endswith('.LocalFileStorageTest'))


def journeys(name, log, step):
    assert not re.search(r'(?im)\b(?:ws|http) proxy(?: socket)? error:',log)
    if name=='four-roles':
        from verify_roles import ORDER
        progress,api=map(int,single(log,r'^CROSS_ROLE FINISHED ([1-9]\d*) steps ([1-9]\d*) API responses 0 errors\s*$'))
        assert progress>=35 and api>0
        assert re.findall(r'(?m)^CROSS_ROLE CHECK (\w+)\s*$',log)==list(ORDER)
        step.update(steps=progress,responseCount=api,checkpoints=len(ORDER),
                    run=single(log,r'^CROSS_ROLE RUN ([a-f0-9-]{36})\s*$'))
    elif name=='user-journeys':
        for key,threshold in dict(light=250,dark=50,lightDrawers=10,darkDrawers=2,redirects=14,booking=64,community=13).items():
            count=int(single(log,rf'^USER_LIVE {key} ([1-9]\d*) issues 0\s*$'))
            assert count>=threshold and ('Drawers' not in key or count==threshold), key
            step[key]=count
        import verify_windows
        folders=re.findall(r'(?m)[\\/]windows[\\/](web_[a-f0-9]{14})\s*$',log)
        assert len(set(folders))==len(folders)==2
        for folder in folders:
            verify_windows.audit(folder)
        step['database']=folders
    elif name=='admin-views':
        step['views']=int(single(log,r'^Measurements .* checks ([1-9]\d*) issues 0\b'))
        assert step['views']>=100
    elif name=='admin-decisions':
        step['checks']=int(single(log,r' ([1-9]\d*) checks 0 errors PASS\s*$'))
        assert step['checks']>=30
        single(log,r'^ADMIN_ROOMS bookings 2 cancelled 2 unpaid 2 widths 320 390\s*$')
        step['roomBookings']=2
    elif name=='session-tabs':
        assert not re.search(r'(?m)^SESSION_ERROR ',log)
        for who in ('user','admin'):
            single(log,rf'^SESSION_LIVE {who} logout 200 previous 401 current 200 preserved cleaned 401 issues 0\s*$')
            single(log,rf'^SESSION_QUEUE {who} requests 0 previous 200 current 200 preserved cleaned 401 issues 0\s*$')
            single(log,rf'^SESSION_CLOSE {who} logout 200 previous 200 current 401 tabs 2 issues 0\s*$')
        single(log,r'^SESSION_SOCKET user opened 6 authenticated 6 closed 6 issues 0\s*$')
        assert len(re.findall(r'(?m)^SESSION_SOCKET ',log))==1
        step.update(queued=2,loggedOut=2,sockets=6)
    else:
        raise ValueError(name)


def verify(name, kind, log, step):
    if kind in ('maven','fixture'):
        maven(name,log,step)
    elif kind=='journey':
        journeys(name,log,step)
    elif kind=='isolation':
        for prefix in ('Docker target mock','Child environment isolation','Local npm cache',
                       'Application permit','Broker checkpoint mock'):
            assert prefix+' checks passed.' in log
    elif kind=='pytest':
        step['success']=int(re.findall(r'(\d+) passed',log)[-1])
        step['skipped']=sum(int(n) for n in re.findall(r'(\d+) skipped',log))
        assert step['success']>0
    elif kind=='unit':
        step['success']=int(single(log,r'Ran ([1-9]\d*) tests?'))
        single(log,r'^OK\s*$')
    elif kind=='browser':
        step['success']=int(single(log,r'^\s*([1-9]\d*) passed \('))
        assert not re.search(r'(?m)^\s*\d+ (flaky|skipped|failed)\b',log)
    elif kind=='vitest':
        passed,total=map(int,single(log,r'^\s*Tests\s+([1-9]\d*) passed\s+\((\d+)\)\s*$'))
        assert passed==total and not re.search(r'\d+ skipped',log)
        step['success']=passed
    elif kind=='storage':
        assert 'Original JUnit tests passed' in log
        step['success']=int(single(log,r'([1-9]\d*) tests successful'))
        assert step['success']>=4
    elif kind is not None:
        raise ValueError('Unknown result kind')
