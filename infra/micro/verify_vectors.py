"""Synthetic vectors only, >10000 rows, restart, isolated DB and non-destructive reconciliation."""
import logging,time,sys,json,gc
import vector_lab as labvec
import lab,runner
sys.path.insert(0,str(lab.AGENT))
from backend.retrieval.standalone import Connection,Standalone
from backend.retrieval.documents import sha
logging.disable(logging.CRITICAL)

def index(env):
    s=labvec.service(env)
    return Standalone(Connection(s['uri'],s['db_name'],s['user'],s['password'],env),
                      'synthetic-offline',generation='boundary')
def verify(env,mode):
    runner.check()
    ix=index(env)
    number=10037
    size=ix.dimension
    keys=[sha('boundary-'+str(i)) for i in range(number+2)]
    def vector(i):
        row=[0.]*size
        row[i%size]=1.
        row[(i//size+731)%size]=0.11
        return row
    def values(stop):
        return {keys[i]:vector(i) for i in range(stop)}
    path=labvec.OUT/f'boundary-{env}.json'
    start=time.perf_counter()
    if mode=='write':
        marks=[]
        class Drill(Exception):pass
        def checkpoint(stage,count):
            runner.check()
            marks.append([stage,count])
            if stage=='upsert' and count>=384:raise Drill()
        desired=values(number)
        ix.ensure('units',create=True)
        initial=ix.keys('units')
        if not initial:
            try:ix.sync('units',desired,checkpoint=checkpoint)
            except Drill:pass
            assert marks==[['upsert',192],['upsert',384]]
            ix.close()
            assert len(ix.keys('units'))==384
        first=ix.sync('units',desired,checkpoint=lambda *args:runner.check())
        assert first['total']==number and len(ix.keys('units'))==number
        if not initial:assert first['written']==number-384
        print('complete',env,first,flush=True)
        assert not ix.sync('units',desired)['written']
        gone=[keys[0],keys[-3],keys[10001]]
        for key in gone:desired.pop(key)
        for k in (number,number+1):desired[keys[k]]=vector(k)
        delta=ix.sync('units',desired)
        assert delta['written']==2 and delta['removed']==3
        assert not set(gone).intersection(ix.keys('units'))
        assert ix.search('units',vector(number),[keys[number],*gone])==[keys[number]]
        assert ix.search('units',vector(number+1),list(desired))[0]==keys[number+1]
        rec=dict(environment=env,dimension=size,type='synthetic-local',cloudCalls=0,collection=ix.name('units'),
                  interruption=marks,checkpointRecovery=first,deleted=gone,increment=delta,
                  elapsedMs=round((time.perf_counter()-start)*1000,2),unchangedWrites=0)
        if initial and path.exists():rec['originalExercise']=json.loads(path.read_text('utf8'))['interruption']
        lab.write_json(path,rec)
    elif mode=='check':
        rec=json.loads(path.read_text('utf8'))
        ix.ensure('units')
        expected=set(keys)-set(rec['deleted'])
        assert len(expected)==number-1 and ix.keys('units')==expected
        assert ix.search('units',vector(number+1),[keys[number+1],*rec['deleted']])==[keys[number+1]]
        rec['verifiedAfterRestart']=len(expected)
        lab.write_json(path,rec)
    ix.close()
    print('PASS',mode,env,flush=True)
if __name__=='__main__':
    try:
        if sys.argv[1]=='restart':
            runner.check()
            lab.compose('--profile','vector','stop','-t','30','milvus',timeout=90)
            labvec.up()
        else:verify(*sys.argv[1:])
    except Exception as e:
        import traceback
        print('ERROR',type(e).__name__,[(lab.Path(x.filename).name,x.lineno) for x in traceback.extract_tb(e.__traceback__)][-10:])
        desc=str(e)
        for key in [labvec.service(v)['password'] for v in lab.ENVS]:desc=desc.replace(key,'[private]')
        print(desc[:430])
        sys.exit(1)
