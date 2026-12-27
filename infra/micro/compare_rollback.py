"""Compare the three independently captured Verify -Suite live reports against sealed Java releases."""
from __future__ import annotations

import argparse
import json
import re
import sys

import lab
import protected_state
import releases
import runner
from verify_independence import DEST


def compare(env, current, previous, runs):
    runner.check()
    snapshots = []
    for name in (current, previous):
        release = releases.read(env, name)
        for expected in release['jars'].values():
            if releases.checksum(releases.object_path(expected)) != expected:
                raise RuntimeError('Damaged archive')
    for run, name in zip(runs, (current, previous, current), strict=True):
        runner.check()
        if not re.fullmatch(r'\d{8}-\d{6}-[a-f0-9]{8}', run):
            raise ValueError('Invalid run ID')
        folder = DEST / 'checks' / run

        def read(file):
            return json.loads((folder / (file + '.json')).read_text('utf8'))

        summary = read('summary')
        verify = read('verification')
        info = read('current-' + env)
        assert summary['passed'] and summary['id'] == run
        assert verify['live'] and verify['passed'] and not info['legacyListeners']
        assert info['environment'] == verify['environment'] == env
        assert all(x['healthy'] for x in info['units'].values())
        assert all(info['units'][s]['matchesSelected'] for s in runner.JAVA)
        assert not any(verify['database']['issues'].values())
        jars = {s: info['units'][s]['sha256'] for s in runner.JAVA}
        assert jars == releases.read(env, name)['jars']
        snapshot = dict(run=run, release=name, time=info['time'], jars=jars, routes=info['routeSha256'],
                        routed=info['units']['gateway']['routes'], probes=verify['healthCompatibility'],
                        processes={k: [v['pid'], v['started']] for k, v in info['units'].items()},
                        volumes=sorted({v for c in info['containers'].values() for v in c['volumes']}),
                        images={k: v['id'] for k, v in info['containers'].items()},
                        statuses=[[v['case'], v['status']] for v in verify['http']],
                        financial=verify['database']['personal'],
                        protected=verify['protectedState'], es=info['es'], agent=info['agent'])
        assert len(snapshot['statuses']) >= 33
        contract = summary.get('contracts')
        if contract:
            source, = [p for p in folder.glob(env+'-*.json') if re.fullmatch(env+'-[0-9a-f]{12}',p.stem)]
            report = read(source.stem)
            assert contract['passed'] and all(report.get(k)==v for k,v in contract.items())
            assert not report['failed'] and not report['missing']
            assert report['environment']==env and len(report['cases'])==contract['requests']
            assert all(r['status']==r['expected'] and not r.get('issues') for r in report['cases'])
            contract={**contract,'observed':[[c[k] for k in ('method','path','role','status')] for c in report['cases']]}
        snapshot['contracts']=contract
        named = {v for v in snapshot['volumes'] if v.startswith(lab.PROJECT + '_')}
        assert named == {lab.PROJECT + '_' + v for v in protected_state.VOLUMES}
        assert len(named) == snapshot['protected']['volumes']
        assert snapshot['financial']['differences'] == 0 and info['agent']['vectors'] in ('offline','cloud')
        if snapshots:
            before = snapshots[-1]
            assert snapshot['time'] > before['time']
            assert all(snapshot['processes'][s] != proc for s, proc in before['processes'].items())
            for key in ('volumes', 'images', 'statuses', 'financial', 'protected', 'es', 'agent', 'contracts'):
                assert snapshot[key] == before[key], key
        snapshots.append(snapshot)
    first, old, restored = snapshots
    changed = sorted(s for s in first['jars'] if old['jars'][s] != first['jars'][s])
    assert changed and first['jars'] == restored['jars'] and first['routes'] == restored['routes']
    assert first['probes'] and restored['probes']
    out = dict(environment=env, passed=True, scope='Java packages only', changed=changed,
               matchingHttp=len(first['statuses']), snapshots=[
                   {k: v for k, v in s.items() if k in ('run', 'release', 'time', 'jars', 'routes',
                                                         'routed', 'probes', 'processes')} for s in snapshots])
    out['unchanged'] = {k: v for k, v in first.items() if k not in out['snapshots'][0]}
    runner.check()
    destination = DEST / 'rollbacks'
    destination.mkdir(exist_ok=True)
    target = destination / (env+'-'+runs[-1]+'.json')
    if target.exists():
        if json.loads(target.read_text('utf8')) != out:
            raise RuntimeError('A different comparison already exists for this run')
    else:
        lab.write_json(target, out)
    print('Verified rollback evidence', target.name,'contracts',(first['contracts'] or {}).get('requests',0))
    print('Verified archive rollback and return', env, len(changed), 'changed,', out['matchingHttp'],
          'matching HTTP statuses,', first['financial']['matched'], 'ledger entries')


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Enable assertions')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('env', choices=lab.ENVS)
    parser.add_argument('current')
    parser.add_argument('previous')
    parser.add_argument('runs', nargs=3)
    compare(**vars(parser.parse_args()))
