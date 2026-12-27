"""Read the committed group offsets of this lab only. Save offsets without host addresses."""
import sys, re, time
from concurrent.futures import ThreadPoolExecutor
import lab, runner, checkpoint

def group(env,service):
    runner.check()
    name='erms-'+env+'-'+service+'-v2'
    result=lab.compose('exec','-T','broker','sh','mqadmin','consumerProgress','-n','namesrv:9876','-g',name)
    entries=[]
    for line in result.splitlines():
        fields=line.split()
        if fields and fields[0]=='erms-'+env+'-facts':
            qid,end,at,diff,flight=map(int,fields[2:7])
            entries.append(dict(queue=qid,end=end,offset=at,pending=diff,inFlight=flight))
    if sorted(x['queue'] for x in entries)!=[0,1,2,3]:raise RuntimeError(name+' missing offset')
    pending=int(re.search('Consume Diff Total: ([0-9]+)',result)[1])
    inflight=int(re.search('Consume Inflight Total: ([0-9]+)',result)[1])
    print(name,pending,inflight,flush=True)
    return dict(service=service,group=name,queues=entries,pending=pending,inFlight=inflight)

def run(env,label):
    assert env in lab.SERVER_ENVS and re.fullmatch('[a-z0-9-]+',label)
    with ThreadPoolExecutor(max_workers=2) as pool:
        result=list(pool.map(lambda s:group(env,s),lab.SERVICES))
    dest=checkpoint.EVIDENCE.parent/'06'
    dest.mkdir(exist_ok=True,parents=True)
    lab.write_json(dest/f'mq-{env}-{label}.json',result)
    if 'drain' in label and any(x['pending'] or x['inFlight'] for x in result):
        raise RuntimeError('Pending local facts, defer recovery until drained')
if __name__=='__main__':run(*sys.argv[1:])
