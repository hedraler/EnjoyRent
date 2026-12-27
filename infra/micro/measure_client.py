"""Time the load generator's own pre-request checks. Never issue HTTP."""
from concurrent.futures import ThreadPoolExecutor
import time

import checkpoint
import lab
import runner
from audit_flash import quantiles


def run():
    runner.check()
    summary=dict(clients=1000,concurrency=48,requestsSent=0,rounds=[])
    with ThreadPoolExecutor(1) as guard, ThreadPoolExecutor(48) as workers:
        def measure(i):
            at=time.perf_counter()
            if shared:
                guard.submit(runner.check).result()
            else:
                runner.check()
            return (time.perf_counter()-at)*1000
        for shared in (False,True,True,False):
            begin=time.perf_counter()
            times=list(workers.map(measure,range(1000)))
            row=dict(fifo=shared,checks=len(times),elapsedSeconds=round(time.perf_counter()-begin,4),
                     latencyMs=quantiles(times))
            print(row,flush=True)
            summary['rounds'].append(row)
    lab.write_json(checkpoint.EVIDENCE.parent/'06'/'client-overhead.json',summary)


if __name__=='__main__':run()
