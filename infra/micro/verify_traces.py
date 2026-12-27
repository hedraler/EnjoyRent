"""Match original A3, protected HTTP, SSE, booking and MQ records offline. No raw log exports."""
import json
import re
import statistics
import sys
from collections import defaultdict

import checkpoint
import lab
import runner

BASE = checkpoint.EVIDENCE.parent
ID = r"([a-f0-9-]{36})"
RID = "request=" + ID
LINK = RID + r" child=" + ID + r" callback=(\w+) ms=([0-9.]+) status=(\d+)"
GATE = RID + r" upstream=(\w+) status=(\d+).*? sessionCalls=(\d+) authUs=(\d+) forwardUs=(\d+) totalUs=(\d+)"
SESSION = r"\[" + RID + r"\].*?session redisCalls=(\d+) sqlCalls=(\d+) redisUs=(\d+) mysqlUs=(\d+)"
METRIC = RID + r" agentMs=([0-9.]+) status=(\d+) callbacks=(\d+) meCalls=(\d+)"
DELIVERY = r"\bid=([0-9A-F]+).*?\bkey=([a-zA-Z0-9_-]+).*?deliveryAttempt=(\d+)"
PUBLICATION = RID + r" published=([\w-]+) message=([0-9A-F]+)"
RPC = RID + r" target=([a-z]+) rpc=/internal/[\w/-]+ status=(\d+) elapsedUs=(\d+)"


def index(pattern, content):
    result = defaultdict(list)
    for ident, *data in re.findall(pattern, content):
        result[ident].append(data)
    return result


def one(mapping, key):
    values = mapping.get(key, [])
    assert len(values) == 1, (key, len(values))
    return values[0]


def trace(env):
    runner.check()
    assert env in ('dev', 'test')
    files = lab.LOCAL / env / "logs"

    def previous(name):
        return json.loads((BASE / "05" / f"{name}-{env}.json").read_text("utf8"))

    def log(service):
        return (files / (service + ".log")).read_text('utf8', errors='replace')

    cloud = previous('cloud')
    booking = previous('booking')
    agent = log("agent")
    gate = index(GATE, log("gateway"))
    user = index(SESSION, log("user"))
    measures = index(METRIC, agent)
    runs = index(RID + r' runId=([0-9a-f]{32})', agent)
    links = index(LINK, agent)
    query = index(RID + r' kind=(\w+) hits=(\d+) tookMs=(\d+)', log("search"))
    messages = defaultdict(list)
    calls = defaultdict(list)
    consumed = defaultdict(list)
    for service in lab.SERVICES:
        lines = log(service)
        for req, event, msg in re.findall(PUBLICATION, lines):
            messages[req].append(dict(source=service, event=event, message=msg))
        for msg, event, attempt in re.findall(DELIVERY, lines):
            consumed[msg, event].append(dict(service=service, attempt=int(attempt)))
        for req, target, code, elapsed in re.findall(RPC, lines):
            calls[req].append(dict(source=service, target=target, status=int(code), elapsedUs=int(elapsed)))
    nodes = {}

    def node(req):
        target, code, count, auth, forward, total = one(gate, req)
        redis, sql, redis_us, mysql_us = one(user, req)
        assert count == redis == sql == '1' and int(total) == int(auth) + int(forward)
        assert req not in nodes
        value = dict(requestId=req, upstream=target, status=int(code), gatewaySessions=int(count),
                     authUs=int(auth), forwardUs=int(forward), totalUs=int(total), loginRedisCalls=int(redis), primaryProbeCalls=1,
                     roleSqlCalls=int(sql), sessionUs=int(redis_us), roleSqlUs=int(mysql_us),
                     internal=calls[req], published=messages[req])
        for msg in messages[req]:
            msg['deliveries'] = consumed[msg['message'], msg['event']]
        if req in query:
            value['es'] = [dict(kind=k, hits=int(n), tookMs=int(t)) for k, n, t in query[req]]
        nodes[req] = value
        return value

    def parent(label, req, run=None):
        item = node(req)
        assert item['upstream'] == "agent"
        ms, code, count, me = one(measures, req)
        assert int(code) == item['status'] and len(links[req]) == int(count) and me == '0'
        item.update(action=label, agentMs=float(ms), callbacks=int(count), meCalls=int(me), children=[])
        if run:
            assert one(runs, req) == [run]
            item['runId'] = run
        for key, kind, elapsed, status in links[req]:
            child = node(key)
            assert child['status'] == int(status)
            child.update(callback=kind, callbackMs=float(elapsed))
            item['children'].append(child)
        return item

    roots = []
    for q in cloud['queries']:
        item = parent("A3", q['requestId'], q['runId'])
        retrieval = q['retrieval']
        es = [hit for c in item['children'] for hit in c.get('es', [])]
        assert len(es) == 1 and es[0]['hits'] == retrieval['esReturned']
        assert retrieval['timingsMs']['milvus'] > 0
        receipts = [r for r in cloud['receipts'] if r['run_id'] == q['runId']]
        assert [r['kind'] for r in receipts] == ['embed_query', 'rerank']
        item.update(collection=retrieval['collection'], timingsMs=retrieval['timingsMs'],
                    cloud=receipts, clientFirstMs=q['firstAnswerMs'], clientTotalMs=q['totalMs'])
        roots.append(item)
    for s in booking['steps']:
        if s['name'] not in {'history', 'search', 'historicalCard', 'preview', 'concurrentConfirm', 'lookup'}:
            continue
        row = parent(s['name'], s['id'], s.get('runId') if s.get('events') else None)
        assert row['status'] == s['status'] and row['callbacks'] == s['callbacks']
        roots.append(row)
    published = [m for r in roots if r['action'] == 'concurrentConfirm'
                 for c in r['children'] for m in c['published']]
    notices = [m for m in published if m['event'].startswith('NoticeRequested_')]
    assert len(notices) == 1 and any(x['service'] == 'message' for x in notices[0]['deliveries'])
    assert any(m['event'] == notices[0]['event'].replace('Requested', 'Visible') and
               m['source'] == 'message' for m in published)
    summary = dict(roots=len(roots), callbacks=len(nodes)-len(roots), sessions=len(nodes),
                   roleSql=len(nodes), loginRedis=len(nodes), primaryRedisProbe=len(nodes), agentMe=sum(r['meCalls'] for r in roots),
                   medianUs={k: statistics.median(x[k] for x in nodes.values())
                             for k in ('authUs', 'sessionUs', 'roleSqlUs', 'forwardUs', 'totalUs')})
    data = dict(environment=env, unit='us unless suffixed Ms', summary=summary,
                booking=booking['booking'], businessRequest=booking['orderRequest'], roots=roots,
                scope='One logical session script and one role query per gateway request. '
                      'The successful managed session path performs one primary probe before the login script. Session time includes it. Excludes Sentinel votes (which can be coalesced), script loading, connection setup and business I/O from counts.')
    lab.write_json(BASE / '06' / f'trace-{env}.json', data)
    print(env, summary)


if __name__ == '__main__':
    for environment in sys.argv[1:] or ('dev', 'test'):
        trace(environment)
