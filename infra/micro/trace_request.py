"""Find one gateway request and its callbacks locally. Emit only typed diagnostics."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
import uuid

import lab
import runner
import verify_traces as trace

SERVICES = {'local', 'agent', 'gateway', *lab.SERVICES}
CALLBACKS = {'candidates','inventory','preview','booking','bookings','window','check','public_index'}
TIMINGS = {'keyword','queryEmbedding','milvus','vector','fusion','beforeRerankCheck','hybrid','rerank','total'}


def valid_request(value):
    try:
        return str(uuid.UUID(value)) == value
    except (ValueError, TypeError, AttributeError):
        return False


def evidence(env, req, run):
    path = trace.BASE / '05' / ('cloud-'+env+'.json')
    if not path.is_file():
        return None
    report = json.loads(path.read_text('utf8'))
    for row in report['queries']:
        if (row['requestId'],row['runId']) != (req,run):
            continue
        receipts = []
        for receipt in report['receipts']:
            if receipt['environment'] != env or receipt['run_id'] != run:
                continue
            sha = receipt['receiptSha256']
            if not re.fullmatch('[0-9a-f]{64}',sha) or receipt['kind'] not in ('embed_query','rerank'):
                raise ValueError('Invalid receipt summary')
            receipts.append(dict(kind=receipt['kind'],tokens=int(receipt['input_tokens']),receiptSha256=sha))
        return dict(timingsMs={k:float(v) for k,v in row['retrieval']['timingsMs'].items() if k in TIMINGS},
                    clientFirstMs=float(row['firstAnswerMs']),clientTotalMs=float(row['totalMs']),
                    receipts=receipts)
    return None


def lookup(env, req):
    if env not in lab.ENVS or not valid_request(req):
        raise ValueError('Use dev or test and one canonical X-Request-ID')
    runner.check()
    folder=lab.LOCAL / env / 'logs'
    missing=[]
    def read(service):
        runner.check()
        path = folder / (service+'.log')
        if not path.is_file():
            missing.append(service)
            return ''
        if path.resolve() != path:
            raise ValueError('Non-local log')
        return path.read_text('utf8',errors='replace')

    agent=read('agent')
    links=re.findall(trace.LINK,agent)
    roots={p for p,c,*_ in links if c==req and valid_request(p)}
    if len(roots)>1:
        raise ValueError('Non-unique parent request')
    parent=next(iter(roots),req)
    data={parent:dict(requestId=parent)}
    for p,c,kind,ms,code in links:
        if p==parent and valid_request(c):
            data[c]=dict(requestId=c,callback=kind if kind in CALLBACKS else 'other',
                         callbackMs=float(ms),callbackStatus=int(code))
    for p,run in re.findall(trace.RID+r' runId=([0-9a-f]{32})\b', agent):
        if p==parent:
            data[p].update(runId=run,matchedCloudSample=evidence(env,p,run))
    for p,ms,status,n,me in re.findall(trace.METRIC,agent):
        if p==parent:
            data[p].update(agentMs=float(ms),agentStatus=int(status),callbacks=int(n),meCalls=int(me))
    gateway=read('gateway')
    for p,target,code,count,auth,fwd,total in re.findall(trace.GATE,gateway):
        if p in data and target in SERVICES:
            data[p].update(upstream=target,status=int(code),gatewaySessions=int(count),
                           authUs=int(auth),forwardUs=int(fwd),totalUs=int(total))
    events={}
    deliveries=[]
    for service in lab.SERVICES:
        raw=read(service)
        for line in raw.splitlines():
            if 'deliveryAttempt=' in line:
                for msg,key,attempt in re.findall(trace.DELIVERY,line):
                    deliveries.append((msg,key,service,int(attempt)))
            if not any(p in line for p in data):
                continue
            for p,redis,sql,rs,ms in re.findall(trace.SESSION,line):
                if p in data and service=='user':
                    data[p].update(loginRedisCalls=int(redis), roleSqlCalls=int(sql),
                                   sessionUs=int(rs),roleSqlUs=int(ms))
            for p,target,code,elapsed in re.findall(trace.RPC,line):
                if p in data and target in SERVICES:
                    data[p].setdefault('internal',[]).append(dict(source=service,target=target,
                        status=int(code),elapsedUs=int(elapsed)))
            for p,kind,hits,took in re.findall(trace.RID+r' kind=(\w+) hits=(\d+) tookMs=(\d+)',line):
                if p in data and service=='search' and kind in ('posts','units'):
                    data[p].setdefault('es',[]).append(dict(kind=kind,hits=int(hits),tookMs=int(took)))
            for p,key,msg in re.findall(trace.PUBLICATION,line):
                if p in data and re.fullmatch('[0-9A-F]{16,64}',msg):
                    public_key = key if re.fullmatch(r'[a-zA-Z_]+_\d+(_\d+){0,3}',key) else (
                        'sha256:'+hashlib.sha256(key.encode()).hexdigest())
                    event=dict(source=service,event=public_key,message=msg,deliveries=[])
                    data[p].setdefault('published',[]).append(event)
                    events[msg,key]=event
    for msg,key,svc,attempt in deliveries:
        if (msg,key) in events:
            events[msg,key]['deliveries'].append(dict(service=svc,attempt=attempt))
    runner.check()
    return dict(environment=env,query=req,parent=parent,matchedGateway='status' in data.get(req,{}),
                missingLogs=missing,requests=list(data.values()))


if __name__ == '__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('env',choices=lab.ENVS)
    parser.add_argument('request')
    args=parser.parse_args()
    try:
        result=lookup(args.env,args.request)
        print(json.dumps(result,ensure_ascii=False,indent=2))
        if not result['matchedGateway']:
            sys.exit(2)
    except (OSError,ValueError,KeyError,TypeError):
        sys.exit('Invalid request ID, unreadable logs or incomplete matching evidence.')
