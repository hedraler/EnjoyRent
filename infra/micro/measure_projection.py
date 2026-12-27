"""Read committed receipt timing by owner. Aggregate only, no cross-database query or write."""
from __future__ import annotations

from datetime import datetime, timezone
from collections import defaultdict
import argparse
import math
import secrets
import sys

import lab
import runner
from verify_independence import DEST


def distribution(values):
    sorted_ms = sorted(values)
    if not sorted_ms:
        return {'n': 0}
    return dict(n=len(values),minimum=sorted_ms[0],maximum=sorted_ms[-1],
                negatives=sum(v < 0 for v in values),over5s=sum(v > 5000 for v in values),
                **{'p'+str(q):sorted_ms[math.ceil(len(values)*q/100)-1] for q in (50,95,99)})


def collect(env):
    if env not in lab.ENVS:
        raise ValueError('Select a managed environment')
    result = {}
    for service in ('message','search','trade','promotion'):
        runner.check()
        with lab.connect('ms_'+env+'_'+service) as db, db.cursor() as cursor:
            cursor.execute('START TRANSACTION READ ONLY')
            cursor.execute("""SELECT source,event_type,TIMESTAMPDIFF(MICROSECOND,event_time,processed_at) DIV 1000
                             FROM event_receipt ORDER BY processed_at,source,event_id""")
            records=cursor.fetchall()
            db.rollback()
        lag=defaultdict(list)
        for source,kind,ms in records:
            if source not in lab.SERVICES or not kind.isascii() or not kind.replace('_','').isalnum() or len(kind)>64:
                raise ValueError('Unknown receipt form')
            lag[source+'/'+kind].append(int(ms))
        result[service]={'all':distribution([int(ms) for _,_,ms in records]),
                         'types':{key:distribution(v) for key,v in sorted(lag.items())}}
    return result


def main(targets):
    if not __debug__:
        raise RuntimeError('Enable assertions')
    runner.check()
    report={env:collect(env) for env in targets}
    runner.check()
    now=datetime.now(timezone.utc)
    folder=DEST/'receipt-lag'
    folder.mkdir(exist_ok=True)
    path=folder/(now.strftime('%Y%m%dT%H%M%SZ-')+secrets.token_hex(4)+'.json')
    lab.write_json(path,dict(measured=now.isoformat(),units='ms',data=report,
        method='All committed receipts from the named databases, including deliberate delays, pauses, outages and replays. '
               'event_time to processed_at (receipt insertion within transaction), not commit time or consumer lag. Nearest rank.'))
    print(path.name)
    for env,rows in report.items():
        for service,stat in rows.items():
            print(env,service,stat['all'])


if __name__ == '__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('env',choices=lab.ENVS,nargs='+')
    main(parser.parse_args().env)
