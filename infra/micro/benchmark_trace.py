"""Connect paired HTTP samples to local RPC counts. Do not copy access logs."""
from __future__ import annotations

from collections import Counter, defaultdict
import json
import math
import re
import sys

import benchmark_pair as bench
import lab
import runner

ID = re.compile(r'\brequest=([0-9a-fA-F-]{36}) ')
RPC = re.compile(r'(?:rpc=(/internal/[A-Za-z/-]+)|es=POST [^ ]+) status=200 elapsedUs=([0-9]+)')
TIMING = re.compile(r'status=200(?: OK)? sessionCalls=(\d+) authUs=(\d+) forwardUs=(\d+) totalUs=(\d+)')


def rollup(values):
    values = sorted(values)
    result = dict(n=len(values), mean=round(sum(values)/len(values), 1))
    for n in (50, 95, 99):
        result['p' + str(n)] = values[math.ceil(n/100 * len(values)) - 1]
    return result


def trace(ident):
    runner.check()
    if not re.fullmatch(r'[0-9]{8}T[0-9]{6}Z-[a-f0-9]{10}', ident):
        raise ValueError('Invalid comparison ID')
    folder = bench.DEST / ident
    summary = json.loads((folder / 'summary.json').read_text('utf8'))
    assert summary['passed'] and summary['mode'] == 'run'
    series = {}
    for filename in folder.glob('*-new.json'):
        case = filename.stem.split('-')[1]
        assert case in bench.ROUTES
        for row in json.loads(filename.read_text('utf8'))['rows']:
            assert row['request'] and row['request'] not in series and row['status'] == 200
            series[row['request']] = case
    counts = Counter(series.values())
    assert counts == {case: 216 for case in bench.ROUTES}
    elapsed = defaultdict(list)
    sessions, edge, downstream = Counter(), set(), defaultdict(Counter)
    for unit in bench.ORDER:
        runner.check()
        with (lab.LOCAL / 'bench' / 'logs' / (unit+'.log')).open(encoding='utf8', errors='replace') as stream:
            for line in stream:
                r = ID.search(line)
                if r is None or r[1] not in series:
                    continue
                case = series[r[1]]
                if unit == 'gateway':
                    stamp = TIMING.search(line)
                    if stamp:
                        assert r[1] not in edge
                        edge.add(r[1])
                        sessions[case] += int(stamp[1])
                        for i, step in enumerate(('auth','forward','total'), 2):
                            elapsed[case, unit, step].append(int(stamp[i]))
                else:
                    rpc = RPC.search(line)
                    if rpc:
                        key = case, unit, rpc[1] or 'elasticsearch'
                        elapsed[key].append(int(rpc[2]))
                        downstream[key][r[1]] += 1
    assert edge == set(series), (len(edge), len(series))
    out = {label: dict(n=n, sessionCalls=sessions[label], timingsUs=[]) for label, n in counts.items()}
    for key, samples in sorted(elapsed.items()):
        case, unit, step = key
        entry = dict(unit=unit, operation=step, **rollup(samples))
        if unit != 'gateway':
            entry['callsPerRequest'] = dict(Counter(downstream[key][r] for r in series if series[r] == case))
        out[case]['timingsUs'].append(entry)
        if step == '/internal/homes/visibility' or case == 'agentInventory':
            print(case, step, len(samples), entry['p95'])
    runner.check()
    lab.write_json(folder / 'traces.json', dict(id=ident, requests=len(series), cases=out))
    print('Matched all', len(series), 'request IDs', flush=True)


if __name__ == '__main__':
    trace(sys.argv[1])
