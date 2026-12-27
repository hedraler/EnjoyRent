"""Version 1 of the migration plan. Only compile trusted, pinned release DDL.
Run this when reviewing changes to the legacy definition. Not part of startup.
"""
import re, csv, json, hashlib
from pathlib import Path
import lab
from checkpoint import backup

OWNERS=json.loads((lab.HERE/'ownership.json').read_text('utf8'))
SHARDS={'social_notification':'recipient_user_id','user_property_view':'user_id','user_post_view':'user_id'}
LOCAL={'review_event':('user','property'),
       'operation_event':lab.SERVICES,'maintenance_gate':('property','promotion'),
       'domain_event_outbox':lab.SERVICES,'workspace_event_receipt':('promotion','trade')}
def destinations(table):
    return LOCAL.get(table,(OWNERS[table],))
def folder(service):
    return lab.ROOT/'backend'/('enjoy-'+service)/'src/main/resources/db/migration'
def bucket(uid):
    if type(uid)!=int or uid<1: raise ValueError('Positive user id required')
    return hashlib.sha256(str(uid).encode('ascii')).digest()[0]
def partition(name,i):
    if name not in SHARDS or i not in range(4): raise ValueError()
    return f'{name}_{i:02d}'
def physical(table,row):
    return partition(table,bucket(row[SHARDS[table]])%4) if table in SHARDS else table
def names(table):
    return [partition(table,i) for i in range(4)] if table in SHARDS else [table]
def owner(table,row):
    if table not in LOCAL: return OWNERS[table]
    if table=='maintenance_gate': return OWNERS[row['resource_name']]
    if table=='workspace_event_receipt': return {'OWNER':'trade','CREATOR':'promotion'}[row['consumer']]
    if table=='domain_event_outbox':
        return {'PropertyInteraction':'promotion','UserFollowed':'promotion','POST_CREATED':'promotion',
          'POST_RANK_CHANGED':'promotion','BookingChanged':'trade','MessageStored':'message',
          'OwnerChatHintStored':'message','ConversationCreated':'message','PropertyCreated':'property',
          'RewardChanged':'trade','ContractChanged':'trade','PostCreated':'promotion'}[row['event_type']]
    return {'PROPERTY':'property','OWNER':'user','HOUSING':'user','OWNER_HOUSING':'user','CREATOR':'user',
        'ACCOUNT':'user','USER':'user','POST':'promotion','COOPERATION':'promotion','BOOKING':'trade',
        'CONTRACT':'trade','INTENT':'trade','RENT_BILL':'trade','CASE':'trade','REWARD':'trade',
        'WALLET':'wallet','DEMO_SEED_V1':'user','COUPON':'trade','COUPON_CAMPAIGN':'trade'}[row['subject_type']]
def generate():
    source=backup.target_schema({})
    tables={m[1]:m[0] for m in re.finditer(r'(?ms)^CREATE TABLE IF NOT EXISTS \x60?(\w+)\x60? \(.*?^\) ENGINE=InnoDB[^;]*;',source)}
    assert set(tables)==set(OWNERS) and len(tables)==73
    archived=backup.event_definitions()
    triggers=re.findall(r'(?ms)^CREATE TRIGGER .*?;',archived)
    assert len(triggers)==19
    plans={}
    for service in lab.SERVICES:
        sql=['SET NAMES utf8mb4;', 'SET SESSION innodb_ft_enable_stopword=OFF;']
        for table,ddl in tables.items():
            if service not in destinations(table):continue
            def foreign(m):
                key,target=m[1],m[2]
                keep=service in destinations(target) and (target!='operation_event' or table=='booking_outbox')
                if key not in plans:plans[key]={'table':table,'parent':target,'local':[],'remote':[]}
                plans[key]['local' if keep else 'remote'].append(service)
                return m[0] if keep else ''
            body=re.sub(r'(?m)^ +CONSTRAINT \x60?(\w+)\x60? FOREIGN KEY.*?REFERENCES \x60?(\w+)\x60?.*\n',foreign,ddl)
            body=re.sub(r',\n(?=\) ENGINE)',r'\n',body)
            if table=='notification':
                body=body.replace('  PRIMARY KEY','  event_source varchar(16) CHARACTER SET ascii NOT NULL DEFAULT \'legacy\',\n  KEY idx_case_recipient(user_id,subject_type,subject_id),\n  PRIMARY KEY').replace('(\x60user_id\x60,\x60event_id\x60)','(event_source,\x60user_id\x60,\x60event_id\x60)')
            if table=='support_case':
                body=body.replace("_utf8mb4'POST',","_utf8mb4'PROPERTY',_utf8mb4'POST',").replace("  PRIMARY KEY","  unit_id bigint NULL,\n  request_id varchar(64) CHARACTER SET ascii COLLATE ascii_bin NULL,\n  UNIQUE KEY uk_case_request(reporter_user_id, request_id),\n  PRIMARY KEY")
            if table=='social_notification':
                body=body.replace(' AUTO_INCREMENT','').replace('  PRIMARY KEY',
                  '  KEY idx_social_time(recipient_user_id,kind,created_at DESC,id DESC),\n  KEY idx_social_unread(recipient_user_id,read_at,kind),\n  KEY idx_social_feed(recipient_user_id,created_at DESC,id DESC),\n  PRIMARY KEY')
            for name in names(table):
                sql.append(body.replace(table,name))
        post=['SET NAMES utf8mb4;']
        for ddl in triggers:
            target=re.search(r'\bON (\w+)',ddl)[1]
            if service not in destinations(target) or re.search('capture_(business|closed_case)_notice',ddl):continue
            post.append(re.sub('^CREATE TRIGGER (?:IF NOT EXISTS )?','CREATE TRIGGER IF NOT EXISTS ',ddl))
        out=folder(service)
        out.mkdir(parents=True,exist_ok=True)
        for file,parts in [('V001__owned_tables.sql',sql),('V002__local_guards.sql',post)]:
            (out/file).write_text('\n\n'.join(parts)+'\n',encoding='utf8',newline='\n')
    assert len(plans)==137
    (lab.HERE/'references.json').write_text(json.dumps(plans,indent=2)+'\n',encoding='utf8',newline='\n')
    print('Compiled',len(tables),'tables,',len(plans),'reference decisions')
if __name__=='__main__':generate()
