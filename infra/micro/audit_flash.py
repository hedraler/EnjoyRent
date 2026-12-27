"""Join the two original flash tests to exact gateway log windows. Never export tokens."""
from collections import Counter
from datetime import datetime
import json
import math
import re
import sys

import checkpoint
import lab
import runner
import verify_traces

BASE=checkpoint.EVIDENCE.parent


def quantiles(data):
    samples=sorted(data)
    return {str(p):round(samples[math.ceil(len(samples)*p/100)-1],3) for p in (50,95,99,100)}


def inspect(source):
    runner.check()
    assert source=='04' or re.fullmatch('06/flash-[a-f0-9]{8}',source)
    directory=BASE/source
    flash=json.loads((directory/'flash-test.json').read_text('utf8'))
    progress=json.loads((directory/'flash-progress.json').read_text('utf8'))
    end=datetime.fromisoformat(progress['at']).timestamp()
    assert progress['step']=='verified' and progress['done']==flash['clients']==1000
    logs=lab.LOCAL/'test'/'logs'
    text=(logs/'gateway.log').read_text('utf8',errors='replace')
    groups=re.findall(r'(?m)^(\S+).*?'+verify_traces.GATE,text)
    # The run consists of draft, 1,000 refresh calls, publish, exactly 1,000 claims and logout.
    # Exclude unrelated health probes. Refuse ambiguous attribution if any request interleaves.
    rows=[r for r in groups if 0<=end-datetime.fromisoformat(r[0]).timestamp()<=140 and r[2]!='local']
    trades=[i for i,r in enumerate(rows) if r[2]=='trade']
    assert len(trades)==1002 and trades[1]-trades[0]==1001
    assert trades[-1]==trades[1]+1000 and len(rows)-1-trades[-1]==1001
    claims=rows[trades[2]:trades[-1]+1]
    assert all(r[2:5]==('trade','200','1') and int(r[7])==int(r[5])+int(r[6]) for r in claims)
    assert len({r[1] for r in claims})==len(claims)==1000
    if 'requestIds' in flash:
        assert set(flash['requestIds'])=={r[1] for r in claims}
    sessions=verify_traces.index(verify_traces.SESSION,(logs/'user.log').read_text('utf8',errors='replace'))
    auth=[verify_traces.one(sessions,c[1]) for c in claims]
    assert all(r[:2]==['1','1'] for r in auth)
    metrics={name:quantiles(int(r[i])/1000 for r in dataset) for dataset,i,name in
             [(claims,5,'auth'),(claims,6,'forward'),(claims,7,'gateway'),(auth,2,'session'),(auth,3,'roleSql')]}
    data=dict(source=source,run=flash['run'],campaign=flash['campaign'],gatewayTime=[claims[0][0],claims[-1][0]],
              firstRequest=claims[0][1],lastRequest=claims[-1][1],requests=len(claims),upstream='trade',
              perSecond=Counter(x[0][:19] for x in claims),httpStatus=Counter(x[3] for x in claims),
              clientMs=flash['latencyMs'],serverMs=metrics,sessionScripts=1000,roleQueries=1000,
              note='Gateway starts at request receipt. Percentiles are not additive.')
    lab.write_json(BASE/'06'/('flash-gateway-'+flash['run']+'.json'),data)
    print(flash['run'],metrics)


if __name__=='__main__':
    for value in sys.argv[1:]:inspect(value)
