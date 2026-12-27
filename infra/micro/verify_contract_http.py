"""Validate JSON observed through the isolated gateway. Keep only schema paths and request IDs."""
from __future__ import annotations
import argparse
from datetime import datetime, timezone, timedelta
import hashlib
import json
import re
import sys
import uuid
from urllib.parse import quote

import checkpoint
import lab
import runner
from export_contract import OUTPUT, SCHEMA, validate
from verify_identity import Client


def role(path):
    if path.startswith('/api/admin/') or path == '/api/rent-assistant/public-index':
        return 'admin'
    if path.startswith(('/api/owner/', '/api/wallet')) or path in ('/api/owner-applications', '/api/cooperations'):
        return 'owner'
    if path.startswith('/api/creator/') or path == '/api/rewards':
        return 'creator'
    return 'tenant'


def run(env, output=None):
    if not __debug__:
        raise RuntimeError('Enable assertions')
    runner.check()
    for service in [*runner.JAVA, 'agent']:
        assert runner.owned(runner.path(env, service)) and runner.ready(env, service), service
    def credentials(role):
        return {'username':'demo_'+role,'password':lab.config()['DEMO_PASSWORD']}
    sys.path.insert(0,str(lab.LOCAL/'contract-checker'))
    try:
        return check_gateway(Client(env), credentials, output)
    finally:
        sys.path.remove(str(lab.LOCAL/'contract-checker'))


def check_gateway(client, credentials, output):
    """Run the same schema checks against the managed gateway or the disposable pilot."""
    if not __debug__:
        raise RuntimeError('Enable assertions')
    env=client.env
    from jsonschema import Draft202012Validator, FormatChecker
    spec=(OUTPUT/SCHEMA).read_bytes()
    doc=json.loads(spec)
    validate(doc)
    paths=doc['paths']
    # A map key in a response may be a user-supplied identifier. Only print field names from the spec.
    allowed=set()
    def collect(node):
        if isinstance(node,dict):
            allowed.update(node.get('properties',{}))
            for child in node.values(): collect(child)
        elif isinstance(node,list):
            for child in node: collect(child)
    collect(doc)
    def location(parts):
        return '.'.join(str(p) if p in allowed else '[]' if isinstance(p,int) else '*' for p in parts)
    def errors(schema, data):
        checker=Draft202012Validator({**schema,'components':doc['components']},format_checker=FormatChecker())
        return sorted({(location(e.absolute_path),str(e.validator),type(e.instance).__name__)
                       for e in checker.iter_errors(data)})
    # Do not load values into a string or serialize validation exceptions.
    results=[]
    paths_to_check={p for p,m in paths.items() if 'get' in m and '{' not in p and p!='/ws/conversations'
                    and m['get']['security']!=[{'Delegation':[]}]}
    report={'environment':env,'schemaSha256':hashlib.sha256(spec).hexdigest(),
            'cases':results,'passed':False,'collectionGets':len(paths_to_check)}
    def request(path, method='get', *, query=None, values=None, body=None, expected=200, anonymous=False):
        op=paths[path][method]
        url=path
        for key,value in (values or {}).items():
            value=str(value)
            assert re.fullmatch(r'[a-zA-Z0-9_-]+',value)
            url=url.replace('{'+key+'}',quote(value,safe=''))
        assert '{' not in url and not url.startswith('//')
        issues=[]
        if body is not None:
            issues.extend(errors(op['requestBody']['content']['application/json']['schema'],body))
        res=client.request(op['operationId'],url,None,None if anonymous else token,body=body,
                           method=method.upper(),params=query)
        rid=res.headers.get('X-Request-ID')
        item={'path':path,'method':method,'role':'anonymous' if anonymous else current,
              'status':res.status_code,'expected':expected}
        if rid and re.fullmatch(r'[a-fA-F0-9-]{36}',rid):
            item['request']=str(uuid.UUID(rid))
        else:
            issues.append(('header','requestId','missing'))
        if res.status_code!=expected:
            issues.append(('status','expected',str(expected)))
        results.append(item)
        value=None
        if res.status_code==expected:
            detail=op['responses'][str(expected)]
            if '$ref' in detail:
                detail=doc['components']['responses'][detail['$ref'].split('/')[-1]]
            media=res.headers.get('Content-Type','').split(';')[0].strip().lower()
            if media not in detail['content'] or not (media=='application/json' or media.endswith('+json')):
                issues.append(('response','media','expected-json'))
            else:
                value=res.json()
                item['media']=media
                issues.extend(errors(detail['content'][media]['schema'],value))
        if issues:
            item['issues']=issues
        return value

    current='tenant'
    token=None
    request('/api/me',anonymous=True,expected=401)
    for current in ('tenant','owner','creator','admin'):
        login=request('/api/auth/login','post',anonymous=True,body=credentials(current))['data']
        token=login['accessToken']
        try:
            assert current.upper() in login['user']['roles']
            if current=='tenant':
                previous=login
                login=request('/api/auth/refresh','post',anonymous=True,
                              body={'refreshToken':previous['refreshToken']})['data']
                assert login['user']==previous['user'] and login['refreshToken']!=previous['refreshToken']
                token=login['accessToken']
                assert request('/api/me')['data']==login['user']
                request('/api/admin/accounts',expected=403)
                request('/api/rent-assistant/vector-context',expected=401)
                request('/api/rent-assistant/vector-candidates','post',expected=401)
                request('/api/rent-assistant/candidates','post',expected=401)
                request('/api/rent-assistant/destinations/resolve','post',expected=401)
                request('/api/rent-assistant/commutes/estimate','post',expected=401)
                request('/api/posts',query={'q':'房'})
                request('/api/posts',anonymous=True)
                request('/api/coupon-campaigns',anonymous=True)
            if current=='owner':
                request('/api/me/transactions',query={'origin':'WALLET'})
            if current=='creator':
                request('/api/me/transactions',query={'direction':'IN'})
            for path in sorted(p for p in paths_to_check if role(p)==current):
                if path=='/api/agent/v1/preferences':
                    continue
                args={}
                if path=='/api/bookings/calendar':
                    args['month']=datetime.now(timezone(timedelta(hours=8))).strftime('%Y-%m')
                result=request(path,query=args)
                if not isinstance(result,dict):
                    continue
                if path=='/api/agent/v1/sessions':
                    if result.get('items'):
                        sid=result['items'][0]['sessionId']
                        request('/api/agent/v1/preferences',query={'sessionId':sid})
                        request('/api/agent/v1/sessions/{sid}',values={'sid':sid})
                if path=='/api/me/business-notices':
                    records=result.get('data') or {}
                    if records.get('items'):
                        request(path+'/{id}',values={'id':records['items'][0]['id']})
        finally:
            token=None
            request('/api/auth/logout','post',anonymous=True,body={'refreshToken':login['refreshToken']})
        if current=='tenant':
            request('/api/auth/refresh','post',anonymous=True,expected=401,
                    body={'refreshToken':login['refreshToken']})
    runner.check()
    missing=sorted(paths_to_check-{r['path'] for r in results if r['status']==200})
    failed=[r for r in results if r.get('issues')]
    report.update(failed=len(failed),requests=len(results),missing=missing,passed=not missing and not failed,uniqueOperations=len({(r['path'],r['method']) for r in results}))
    output=output or checkpoint.EVIDENCE.parent/'06'/'contract-http'
    output.mkdir(parents=True,exist_ok=True)
    target=output/(env+'-'+uuid.uuid4().hex[:12]+'.json')
    lab.write_json(target,report)
    print('Contract check',target.name,len(results),'responses,',len(failed),'mismatches, missing',missing)
    if not report['passed']:
        raise RuntimeError('Gateway responses differ from their documented schemas.')
    return report


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('env',choices=lab.ENVS)
    run(parser.parse_args().env)
