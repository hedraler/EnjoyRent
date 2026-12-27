"""Validate the self-contained gateway file locally, with no upload, login or external reference."""
import hashlib
import importlib.metadata
import json
import sys

import lab
import runner
from export_contract import EVIDENCE,OUTPUT,SCHEMA,validate


def main():
    if not __debug__: raise RuntimeError('Assertions required')
    runner.check()
    sys.path.insert(0,str(lab.LOCAL/'contract-checker'))
    from openapi_spec_validator import OpenAPIV31SpecValidator
    from jsonschema import Draft202012Validator, FormatChecker
    data=(OUTPUT/SCHEMA).read_bytes()
    doc=json.loads(data)
    result=validate(doc)
    for schema in doc['components']['schemas'].values():
        Draft202012Validator.check_schema(schema)
    # A new visitor may have no conversation with the owner. An unbooked
    # property also has no last activity. Non-null timestamps remain strict.
    option=doc['components']['schemas']['owner.workspace.OwnerIntentOptions.Option']
    activity=Draft202012Validator(option['properties']['activityAt'],format_checker=FormatChecker())
    assert all(activity.is_valid(x) for x in (None,'2026-12-18T16:40:00.000Z'))
    assert not any(activity.is_valid(x) for x in ('invalid',0,False,[],{}))
    result['optionActivityChecks']=7
    problems=list(OpenAPIV31SpecValidator(doc).iter_errors())
    for problem in problems[:8]:
        print(list(problem.absolute_path),problem.validator,str(problem.message)[:120])
    result.update(sha256=hashlib.sha256(data).hexdigest(),validator='openapi-spec-validator',
                  version=importlib.metadata.version('openapi-spec-validator'),schema='3.1',errors=len(problems))
    lab.write_json(EVIDENCE/'openapi-validation.json',result)
    assert not problems
    runner.check()
    print('PASS',result)


if __name__=='__main__':
    main()
