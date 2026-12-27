"""Metadata and offline tuple-level checks. Sources are read-only local cloned or sealed states."""
import json,collections,re,csv
from pathlib import Path
import cutover,lab,layout,checkpoint,runner
from cutover import OUTPUT,read
from layout import names,destinations,OWNERS

def metadata(schema):
    with lab.connect(schema) as db,db.cursor() as cur:
        cur.execute("""SELECT table_name,index_name,column_name FROM information_schema.statistics
            WHERE table_schema=DATABASE() AND non_unique=0 ORDER BY table_name,index_name,seq_in_index""")
        unique=collections.defaultdict(lambda:collections.defaultdict(list))
        for table,key,column in cur.fetchall():unique[table][key].append(column)
        cur.execute("""SELECT table_name,constraint_name,referenced_table_name,column_name,
                    referenced_column_name,referenced_table_schema FROM information_schema.key_column_usage
            WHERE table_schema=DATABASE() AND referenced_table_name IS NOT NULL ORDER BY table_name,constraint_name,ordinal_position""")
        constraints={}
        for table,key,parent,left,right,other in cur.fetchall():
            assert schema==other
            constraints.setdefault(key,dict(table=table,parent=parent,cols=[]))['cols'].append([left,right])
        return unique,constraints

def csv_file(name,headers,rows):
    with (OUTPUT/name).open('w',encoding='utf-8-sig',newline='') as f:
        writer=csv.writer(f)
        writer.writerow(headers)
        writer.writerows(rows)

def objects():
    sql="""SELECT trigger_schema,trigger_name,event_object_table,event_manipulation,action_timing
           FROM information_schema.triggers WHERE trigger_schema IN (%s) ORDER BY 1,2;"""
    targets=['ms_exercise_after_'+s for s in lab.SERVICES]
    where=','.join("'"+k+"'" for k in ['ms_base',*targets])
    meta=lab.admin(sql%where).splitlines()
    rows=[i.split('\t') for i in meta]
    triggers=[i for i in rows if i[0]=='ms_base']
    assert len(triggers)==19
    views=lab.admin('SELECT TABLE_SCHEMA,TABLE_NAME FROM information_schema.views WHERE table_schema IN ('+where+');')
    assert views=='ms_base\tbusiness_notice_backfill'
    assert lab.admin("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='ms_base' AND table_name='deposit_entry_legacy';")=='0'
    migration=[]
    for _,name,table,op,timing in triggers:
        dest=[i[0] for i in rows if i[0]!='ms_base' and i[1:]==[name,table,op,timing]]
        if name in ('capture_business_notice','capture_closed_case_notice'):
            assert not dest
            action='工单裁定事件与本人收件回执' if 'closed' in name else '版本化业务事件与本地收件投影'
            case='04/cases-dev.json' if 'closed' in name else '04/booking-dev.json'
        else:
            assert sorted(dest)==sorted('ms_exercise_after_'+s for s in destinations(table)),(name,dest)
            action='同库保留 '+op+' '+timing
            case='06/write-set.json' if table=='community_post' else '06/restore-http.json'
        migration.append([name,table,','.join(dest) or 'enjoy-message',action,case])
    migration.append(['business_notice_backfill','旧跨域视图','enjoy-message','保留并核对历史快照，增量由本地投影更新','06/migration-parity.json'])
    csv_file('migration-objects.csv',['旧对象','原表','目标库或投影','处理方式','证据'],migration)
    return dict(legacyTriggers=len(triggers),targetInstances=len(rows)-len(triggers),replaced=2,viewsReplaced=1,archiveTable=False)

def groups(data,table):
    for service in destinations(table):
        for part in names(table):
            t=data['db'][service]['tables'][part]
            for row in t['rows']:
                yield service,dict(zip(t['columns'],row,strict=True))

def inspect_reference(data,ref):
    # SQL nulls do not reference a parent. Preserve the event issuer for overlapping service-local IDs.
    child,parent=ref['table'],ref['parent']
    source={}
    for domain,row in groups(data,parent):
        key=tuple(row[right] for _,right in ref['cols'])
        source.setdefault(key,set()).add(domain)
    checked=0
    missing=0
    for service,row in groups(data,child):
        key=tuple(row[left] for left,_ in ref['cols'])
        if any(value is None for value in key):continue
        checked+=1
        domains=source.get(key,set())
        if parent=='operation_event':
            event_source='trade' if child=='booking_outbox' else row['event_source']
            if event_source!='legacy' and event_source not in domains:missing+=1
            elif event_source=='legacy' and not domains:missing+=1
        elif not domains:missing+=1
    return dict(nonNull=checked,orphans=missing)

def resolution(child,parent):
    if parent=='app_user':
        if child in ('rental_property','cooperation','creator_application'):
            return '用户服务核验签发身份和角色，业务方复核操作人归属；公开资料事件更新本地快照'
        if child=='operation_event' or child=='review_event':
            return '签名委托或系统执行身份，在业务事务中追加审计'
        if child.startswith('wallet_'):return '钱包成员事件及操作前用户状态核验'
        return '网关会话核验，归属方使用已签名用户或事件引用，按账号查验归属'
    return {
        'community_post':'推广服务批量核验帖子公开状态和作者，失效时拒绝详情或分享',
        'rental_property':'产权申请号到房源幂等登记' if child=='owner_housing_application' else '按房源版本和可见性批量核验，撤回后隐藏',
        'rental_unit':'房源服务单元归属、版本和租用状态裁决，变更经预留确认',
        'wallet_reservation':'稳定操作号预留，按号查证，消费回执及撤销补偿',
        'operation_event':'按事件来源与原号去重，历史保留 legacy 空间',
        'property_post_comment':'评论版本投影及展示前批量撤回核查',
        'verified_owner':'用户权属标识及房源服务权属复核'
    }[parent]
def audit():
    runner.check()
    source=checkpoint.read()
    old,keys=metadata('ms_base')
    plans=json.loads((lab.HERE/'references.json').read_text('utf8'))
    if sorted(keys)!=sorted(plans) or len(keys)!=137:raise RuntimeError('Original constraints changed')
    new={s:metadata('ms_exercise_after_'+s) for s in lab.SERVICES}
    data={k:read(k) for k in ('before','after')}
    tables=[]
    indexes=[]
    checks={}
    refs=[]
    for logical in sorted(OWNERS):
        dest=[]
        before=sum(1 for _ in groups(data['before'],logical))
        after=sum(1 for _ in groups(data['after'],logical))
        legacy=len(source['tables'][logical]['rows'])
        if before!=legacy:raise RuntimeError('Count difference '+logical)
        for service in destinations(logical):
            unique,_=new[service]
            for part in names(logical):
                dest.append(service+'.'+part)
                for k,cols in old[logical].items():
                    want=cols
                    rule='同库原键'
                    if logical=='notification' and cols==['user_id','event_id']:
                        want=['event_source',*cols]
                        rule='事件来源加原键，保留历史标识'
                    if logical=='social_notification':rule='同收件人路由，notification_identity 全局去重及 ID 分配'
                    if want not in unique[part].values():
                        raise RuntimeError('Unique mismatch '+str((logical,k,cols,unique[part])))
                    target=next(x for x,y in unique[part].items() if y==want)
                    indexes.append([logical,k,','.join(cols),service,part,target,','.join(want),rule])
        mapping='原键保留'
        if logical in layout.LOCAL:mapping='按行归属分流，服务名与原主键共同定位'
        if logical in layout.SHARDS:mapping='SHA-256 首字节分 256 桶映射 4 表，原键保留'
        if logical=='social_notification':mapping+='，缺失来源补 legacy_原号，统一主键登记'
        if logical=='verified_owner':mapping+='，已知合成标识按独立环境密钥重新计算'
        tables.append([logical,','.join(dest),','.join('enjoy-'+s for s in destinations(logical)),mapping,
                       ','.join(old[logical]['PRIMARY']),legacy,before,after,'原列回读一致，见各库 *-frozen.json',
                       'checkpoint-before.json','写后使用 recovery-after.json，先冻结并核实最新增量'])
    for key,ref in keys.items():
        spec=plans[key]
        child,parent=ref['table'],ref['parent']
        assert child==spec['table'] and parent==spec['parent']
        for service in (*spec['local'],*spec['remote']):
            _,constraints=new[service]
            for table in names(child):
                matches=[n for n,v in constraints.items() if v==dict(ref,table=table)]
                assert bool(matches)==(service in spec['local']),(table,key,matches)
        checks[key]={k:inspect_reference(v,ref) for k,v in data.items()}
        plan='保留库内外键' if not spec['remote'] else resolution(child,parent)
        refs.append([key,child,','.join(x[0] for x in ref['cols']),parent,','.join(x[1] for x in ref['cols']),
                    ','.join(spec['local']),','.join(spec['remote']),plan,checks[key]['before']['nonNull'],
                    checks[key]['after']['nonNull'],checks[key]['before']['orphans'],checks[key]['after']['orphans']])
    csv_file('migration-tables.csv',['逻辑表','库及表（库省略 ms_环境_）','写入方','键映射','原主键','旧记录','切换前','切换后','比对','检查点','回退'],tables)
    csv_file('migration-references.csv',['原约束','子表','子列','父表','父列','保留库内约束','契约或投影','替代校验','切换前非空引用','写后非空引用','切换前缺失','写后缺失'],refs)
    csv_file('migration-uniqueness.csv',['原表','约束','列','目标服务','物理表','目标约束','目标列','规则'],indexes)
    counts=collections.Counter((bool(v['local']),bool(v['remote'])) for v in plans.values())
    report=dict(tables=len(tables),physicalTargets=sum(len(row[1].split(',')) for row in tables),oldUnique=sum(len(v) for v in old.values()),
        checkedUnique=len(indexes),references=len(checks),pureLocal=counts[(True,False)],pureRemote=counts[(False,True)],mixed=counts[(True,True)],
        localInstances=sum(len(v[1]) for v in new.values()),sourceRows=sum(r[5] for r in tables),**objects())
    missing={k:v for k,v in checks.items() if any(x['orphans'] for x in v.values())}
    report['missing']=missing
    report['tuples']={k:sum(t[k]['nonNull'] for t in checks.values()) for k in data}
    print(report)
    lab.write_json(OUTPUT/'migration-audit.json',report)
    if missing:raise RuntimeError('Referential gaps need investigation')
if __name__=='__main__':audit()
