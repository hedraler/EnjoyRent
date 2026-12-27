"""Build a local OpenAPI 3.1 import from compiled MVC mappings, gateway routes and FastAPI's platform document."""
from __future__ import annotations
import argparse
from copy import deepcopy
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

import checkpoint
import lab
import releases
import runner

OUTPUT=lab.ROOT/'docs/micro'
CACHE=lab.LOCAL/'contracts'
TABLE=lab.ROOT/'backend/enjoy-gateway/src/main/resources/routes.tsv'
SCANNER=lab.HERE/'contracts/Describe.java'
SCHEMA='enjoyrent-gateway.openapi.json'
# The Windows release suite retains its original evidence location. HK
# development scans must not create or replace that historical export.
EVIDENCE=checkpoint.EVIDENCE.parent/'06' if os.name=='nt' else CACHE/'checks'


def read(path):
    return json.loads(path.read_text('utf-8-sig'))


def compiled():
    """The loader selects only Describe as main. It does not initialize any Spring application."""
    runner.check()
    if os.name=='nt':
        jdk=runner.jdk21()/'bin'
    else:
        javac=shutil.which('javac')
        if not javac:
            raise RuntimeError('Contract scan needs JDK 21')
        jdk=Path(javac).resolve().parent
        if not re.search(r'^JAVA_VERSION="21(?:[."]|$)',(jdk.parent/'release').read_text('utf8'),re.M):
            raise RuntimeError('Contract scan needs JDK 21')
    suffix='.exe' if os.name=='nt' else ''
    CACHE.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='scan-',dir=CACHE) as name:
        work=Path(name)
        libs=work/'libs'
        libs.mkdir()
        bytecode=work/'classes'
        bytecode.mkdir()
        with ZipFile(releases.built('user')) as jar:
            for file in jar.namelist():
                if re.fullmatch(r'BOOT-INF/lib/(spring-(web|core)|jakarta.validation-api|jackson-annotations|jackson-(core|databind)-3[.]\d+)-[\w.-]+\.jar',file) or re.fullmatch(
                        r'BOOT-INF/lib/jackson-(core|databind)-3[\d.]+\.jar',file):
                    (libs/Path(file).name).write_bytes(jar.read(file))
        def invoke(args):
            runner.check()
            subprocess.run([str(a) for a in args],env=runner.clean_env(),cwd=work,check=True,timeout=90,
                           stdin=subprocess.DEVNULL,creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
        invoke([jdk/('javac'+suffix),'-proc:none','-encoding','UTF-8','-cp',str(libs/'*'),'-d',bytecode,SCANNER])
        result={}
        for service in lab.SERVICES:
            artifact=releases.built(service)
            dest=work/(service+'.json')
            invoke([jdk/('java'+suffix),'-Xmx128m','-XX:ActiveProcessorCount=2','-Dfile.encoding=UTF-8',
                    '-Dloader.path='+str(bytecode),'-Dloader.main=Describe','-cp',artifact,
                    'org.springframework.boot.loader.launch.PropertiesLauncher',artifact,dest])
            doc=read(dest)
            print('Scanned',service,len(doc['ops']),'API handlers',len(doc['schemas']),'record types',flush=True)
            result[service]=doc
        lab.write_json(CACHE/'mvc.json',result)
        return result

EXPLAIN={
    'post /api/auth/register/email-code':'仅限注册用途。响应不包含验证码。批次 300 秒内有效，重发需等 60 秒。服务端限制来源和邮箱的频率。',
    'post /api/auth/register':'提交邮箱、最近一次批次和六位验证码。成功后请另行登录。旧账号不需要补填邮箱才能登录。',
    'post /api/auth/refresh':'只接受刷新凭证。成功后同时替换两个令牌，同一个旧凭证不能并发复用。',
    'post /api/auth/logout':'注销本次登录。已退出时允许按原凭证再次退出。',
    'post /api/admin/search/{kind}/rebuild':'管理员可选 posts 或 units。全量写入后核对数量、抽样和来源版本。变更尚未追平时保留当前别名并返回冲突。',
    'post /api/admin/search/{kind}/rollback':'回退前从来源重扫备用代并补齐更新和撤回。核对版本和事件位置后切换。没有可用备用代时返回冲突。',
    'get /api/posts':'空词读取社区推荐并返回精确总数。非空词搜索默认精确计数，exactTotal=false 时按来源核验后给出 hasNext，只有读完全部候选才给出 total。',
    'get /api/discovery/posts':'只返回有封面、处于有效合作期、房源和出租单元仍可展示的推广帖。默认精确计数，exactTotal=false 时核验下一条后可停止，按 hasNext 翻页，读完全部候选才给出 total。',
    'post /api/posts/{id}/touch':'打开推广卡片时记录来源。可省略请求体。客户端可为一次点击生成 clickId，重试原点击时沿用该编号。同一登录账号用同号指向其他帖子会返回 409。只有明确收到 recorded 才算已确认。',
    'get /api/files/{id}/content':'不带 width 读取原件。仅公开用途的图片可指定缩略图宽度，保留比例，生成受限或无压缩收益时返回原件。私有材料带 width 返回 404。',
    'head /api/files/{id}/content':'与 GET 采用相同的用途、权限和缩略图宽度限制，仅返回文件响应头。',
    'get /api/properties':'对出租单元检索后按房源合并并核对公开版本。不会写入浏览或触达记录。',
    'get /api/coupon-campaigns':'items 只含活动资料，claims 按活动 ID 返回当前账号状态。匿名请求的 claims 为空。focus 用于定位登录前查看的活动。',
    'get /api/me/coupons':'券包可用仅表示未过期且未使用。是否适用某笔账单请查询该账单的 coupon-options。',
    'post /api/owner/coupon-campaigns/{id}/publish':'首次发布提交当前草稿版本。预热失败后核对状态，已进入 PREPARING 的同一版本可以继续尝试。',
    'post /api/coupon-campaigns/{id}/claims':'PROCESSING 表示已受理。按原领取编号查到 SUCCESS 和券号后才算到账。响应丢失时先查本人领取状态。',
    'get /api/me/rent-bills/{id}/coupon-options':'按账单原额判门槛，再抵预约款，最后抵一张本人持有的首期券。每项均含稳定的原因码和实际抵扣额。',
    'post /api/demo/rent-bills/{id}/pay':'模拟付款。在同一事务中按权威状态核销，按 requestId 去重，金额或资格变化时重新确认。所有金额使用整数分。',
    'get /api/me/transactions':'日期以北京时间为准。月份与起止日期互斥。收入、支出、净额与分页使用相同过滤条件。冻结变动单列。',
    'get /api/agent/v1/capabilities':'按经网关核验的当前租客和最新开关返回界面可用项。不返回账号或白名单。每轮调用独立鉴权。',
    'get /api/rent-assistant/public-index':'仅供获得授权的管理员执行公开索引同步。对话委托无权读取整库快照。',
    'get /api/rent-assistant/vector-context':'仅供助手查询委托读取现役检索代、区域词典及就绪状态。',
    'post /api/rent-assistant/vector-candidates':'仅供助手查询委托按代检索公开出租单元。jointRead 为真时可选传固定公开标签 keyword 与空 keywordIds，同步返回经复核的关键词候选。展示前仍须复核。',
    'post /api/rent-assistant/destinations/resolve':'仅限有效的租客对话查询委托。按杭州公开地点名称和可选区县核对唯一性，同名时让租客确认。不会提供坐标。',
    'post /api/rent-assistant/commutes/estimate':'仅限有效的租客对话查询委托。重新核对当前房源版本、公共入口和用户选择的目的地。禁止以坐标代替引用。日期和时刻按上海时区。路线仅限本次展示。',
    'post /api/rent-assistant/candidates':'仅接受来自平台 Agent 的有效受限委托，普通登录不能直接调用。不会计入浏览和推广触达。',
    'post /api/agent/v1/sessions/{sid}/runs':'以 text/event-stream 返回。持续读取到完成帧，断流时先恢复原会话和请求，遇到预约确认请先按原号查单。',
    'get /ws/conversations':'使用 WebSocket 升级连接。握手后先发送 AUTH 帧，验证通过后再收发，令牌不得进入查询串。工作区内重连按游标补齐。',
    'get /actuator/health/infra':'每个服务的数据库、Redis 和主节点许可均正常才返回 UP。仅展示状态，不返回连接配置。',
}
AGENT_LABELS={
    'stop':'按会话、消息和运行编号停止本人当前回答',
    'capabilities':'查看本人可用的找房功能',
    'health':'查看助手及平台索引状态','rule':'读取预约规则','start':'创建本人会话','history':'分页查看历史会话',
    'get':'恢复历史会话与卡片顺序','verify_card':'按当前房源事实复核卡片','run':'发起流式找房',
    'get_api_agent_v1_preferences_get':'查看本人偏好','put':'更新一条偏好','delete':'删除一条偏好',
    'window':'查看单元的预约时间范围','preview':'生成预约确认草稿','confirm':'本人确认预约',
    'dismiss':'取消未提交的草稿','operation':'查询本人预约操作的恢复状态','current':'按原请求号查看预约',
}


def route_table():
    with ZipFile(releases.built('gateway')) as gateway:
        data=gateway.read('BOOT-INF/classes/routes.tsv').decode('utf8').replace('\r\n','\n')
        assert data==TABLE.read_text('utf8')
        assert 'BOOT-INF/classes/com/enjoyrent/edge/HealthCompatibility.class' in gateway.namelist()
    rows=[line.split('\t') for line in data.splitlines() if line]
    for path in ('/api/health','/actuator/health','/actuator/health/infra'):
        rows.append(['GET',path,'gateway'])
    table={m.lower()+' '+p:dest.split('|') for m,p,dest in rows}
    assert len(rows)==len(table)
    return table


def security(key):
    method,path=key.split()
    if path in ('/api/health','/actuator/health','/actuator/health/infra','/api/agent/v1/health') or path.startswith('/api/auth/'):
        return '公开',[]
    if path=='/ws/conversations':return '首帧认证',[]
    if path in {'/api/rent-assistant/candidates','/api/rent-assistant/vector-context','/api/rent-assistant/vector-candidates','/api/rent-assistant/destinations/resolve','/api/rent-assistant/commutes/estimate'}:return '助手受限委托',[{'Delegation':[]}]
    if path=='/api/agent/v1/profiles/activate':return '接入版禁用',[{'BearerAuth':[]}]
    member=[{'BearerAuth':[]}]
    if path.startswith('/api/admin/') or path=='/api/rent-assistant/public-index':return '管理员',member
    if path.startswith(('/api/owner/','/api/demo/wallet/')):return '房东',member
    if path.startswith('/api/creator/'):return '创作者',member
    if key=='post /api/discovery/location':return '公开',[]
    if method in ('get','head') and re.fullmatch(
            r'/api/(?:coupon-campaigns|discovery/(?:location/status|posts)|files/[^/]+/content|'
            r'properties(?:/[^/]+(?:/availability|/coupons|/units/[^/]+(?:/posts)?|/social|/comments)?)?|'
            r'posts(?:/[^/]+(?:/comments|/social)?)?|users/[^/]+/(?:profile|posts|home(?:/posts)?))',path):
        return ('公开图片或本人授权' if path.startswith('/api/files/') else '可匿名'),[{},*member]
    if path.startswith('/api/me/'):return '本人',member
    return '登录并校验业务权限',member


def ref(name):
    return {'$ref':'#/components/schemas/'+name}


def nullable(shape):
    # Preserve the exact non-null constraints, even for enums and nested DTOs.
    return {'anyOf':[shape,{'type':'null'}]}


def projections(schemas):
    posts=schemas['search.SearchController.PostPage']
    posts['properties']['items']['items']=ref('promotion.dto.PromotionContracts.Post')
    posts['required']=['items','page','size']
    posts['anyOf']=[{'required':['total']},{'required':['hasNext']}]
    posts['properties']['total']['description']='仅在结果已精确计数时提供。'
    posts['properties']['hasNext']['description']='快速模式返回，表示来源仍有可展示的下一条。'
    touch=schemas['promotion.dto.PromotionContracts.Touch']['properties']
    touch['clickId']=nullable(touch['clickId'])
    vector=schemas['search.SemanticController.Ask']
    vector['required']=['generation','model','template','vector','exclude','keywordIds','limit']
    fields=vector['properties']
    fields['generation']['minimum']=1
    fields['model']['const']='text-embedding-v4'
    fields['template']['const']='rent-v1'
    fields['vector'].update(minItems=1024,maxItems=1024)
    fields['vector']['items'].update(minimum=-65504,maximum=65504)
    fields['limit'].update(minimum=1,maximum=80)
    for key,cap in (('exclude',500),('keywordIds',200)):
        fields[key].update(uniqueItems=True,maxItems=cap)
        fields[key]['items']['minimum']=1
    for key in ('city','district'):
        fields[key]['maxLength']=80
    fields['rentalMode']['enum']=['','WHOLE','ROOM']
    for key in ('city','district','rentalMode','minRentFen','maxRentFen','target'):
        fields[key]=nullable(fields[key])
    labels=schemas['search.SemanticController.Keyword']
    labels['required']=['text','sort']
    tag='(?:整租|分间|安静|允许养猫|独卫|阳台|地铁|采光|朝南|绿地|通勤|书桌|宽敞|客厅|电梯|开间|可租房源)'
    labels['properties']['text'].update(minLength=1,maxLength=80,pattern='^'+tag+'(?: '+tag+')*$',
        description='仅限无重复的公开标签，以单个空格分隔。不可直接转发用户输入。')
    labels['properties']['sort']['enum']=['relevance','rentAsc']
    fields['keyword']=nullable(fields['keyword'])
    vector['allOf']=[{'if':{'required':['keyword'],'properties':{'keyword':{'type':'object'}}},
                     'then':{'properties':{'keywordIds':{'maxItems':0}}}}]
    joint=schemas['search.SemanticController.Candidates']
    joint['required']=['generation','hits','keys']
    joint['properties']['keywords'].update(maxItems=200,description='仅联合查询返回，按同一组硬条件和排除范围筛选')
    for name in ('Context','Hit','Region'):
        shape=schemas['search.SemanticController.'+name]
        shape['required']=list(shape['properties'])
    schemas['search.SemanticController.Hit']['properties']['docKey']['pattern']='^[a-f0-9]{64}$'
    schemas['search.SemanticController.Candidates']['properties']['keys']['additionalProperties']['pattern']='^[a-f0-9]{64}$'
    commute='promotion.dto.CommuteContracts.'
    query=schemas[commute+'Query']['properties']
    query['name'].update(minLength=2,maxLength=26,description='杭州公开地点名称，不传住址或坐标')
    query['district'].update(maxLength=7,description='空串或已确认的区县')
    req=schemas[commute+'Request']['properties']
    req['departure']['pattern']=r'^(?:[01][0-9]|2[0-3]):[0-5][0-9]$'
    req['strategy']['enum']=['fast','walk','changes','subway']
    req['checkAll'].update(default=False,description='指定卡片逐张核对，最多两套')
    req['limitSeconds']['description']='可选的全程秒数上限，服务端仍按原始秒数复核并过滤'
    for typ in ('Choice','Places','Estimates'):
        shape=schemas[commute+typ]
        shape['required']=list(shape['properties'])
    schemas[commute+'Places']['properties']['status']['enum']=['UNIQUE','AMBIGUOUS','UNKNOWN','UNAVAILABLE']
    schemas[commute+'Leg']['properties']['mode']['enum']=['walk','bus','metro']
    for typ,key in (('Route','legs'),('Estimate','status'),('Leg','mode')):
        schemas[commute+typ].setdefault('required',[]).append(key)
    # Java reference types alone cannot distinguish required display values and nullable ones.
    # Check the explicit response contract against the package before generating OpenAPI.
    for name, fields in read(SCANNER.with_name('nullable.json')).items():
        record=schemas[name]
        for field in fields:
            assert field not in record.get('required',[]),(name,field)
            record['properties'][field]=nullable(record['properties'][field])
    home='catalog.dto.CatalogContracts.View'
    unit='catalog.dto.CatalogContracts.UnitView'
    for name in ('PublicHome','SavedHome'):
        public=deepcopy(schemas[home])
        for denied in ('address','ownershipFileId','housingApplicationId','verifiedOwnerId','reviewBlocked'):
            public['properties'].pop(denied,None)
        if name=='SavedHome':
            item=deepcopy(schemas[unit])
            item['properties']['available']={'type':'boolean'}
            schemas['SavedUnit']=item
            public['properties']['units']['items']=ref('SavedUnit')
        schemas[name]=public
    letter=deepcopy(schemas['booking.service.TradeLetters.Letter'])
    letter['properties']['notice']=ref('support.notice.BusinessNoticeService.Notice')
    schemas['PersonalLetter']=letter
    schemas['SettlementJob']={'type':'object','properties':{name:{'type':kind} for name,kind in
            (('operation_id','string'),('reward_id','integer'),('state','string'),('tries','integer'),('next_at','string'))}}
    schemas['GatewayError']={'type':'object','required':['code','message'],'properties':{
        'code':{'type':'integer'},'message':{'type':'string'},'data':{}}}


def response(description,body=None,mime='application/json'):
    result={'description':description}
    if body is not None:result['content']={mime:{'schema':body}}
    return result


def from_java(key,svc,mapping):
    method,path=key.split()
    if key=='head /api/files/{id}/content':
        obj=from_java('get '+path,svc,mapping)
        return {'parameters':obj['parameters'],'responses':{'200':response('仅文件响应头')}}
    item=deepcopy(mapping[key])
    props=item['response'].get('properties',{})
    data=props.get('data',{})
    if key=='get /api/posts':
        props['data']=ref('search.SearchController.PostPage')
    if key=='post /api/posts/{id}/touch':
        props['data']={'type':'object','required':['recorded'],'properties':{'recorded':{'type':'boolean'}}}
    if key in ('get /api/properties','get /api/me/favorite-properties'):
        name={'get /api/properties':'PublicHome','get /api/me/favorite-properties':'SavedHome'}[key]
        data['properties']['items']['items']=ref(name)
    if key=='get /api/me/creator-enrollment':
        props['data']=nullable(data)
    if key=='get /api/me/business-notices/{id}':
        props['data']=ref('PersonalLetter')
    if key=='get /api/admin/settlement-jobs':
        data['items']=ref('SettlementJob')
    body=item['response']
    success=response('成功',body)
    if key=='get /api/files/{id}/content':
        success=response('授权的文件内容',body,'application/octet-stream')
    if path in ('/api/rent-assistant/destinations/resolve','/api/rent-assistant/commutes/estimate'):
        success['headers']={'Cache-Control':{'schema':{'type':'string','const':'no-store'}}}
    op={'responses':{item['status']:success},'x-source-method':item['method'],
        'x-source-file':'backend/enjoy-'+svc+'/src/main/java/'+item['controller'].replace('.','/')+'.java'}
    if item['parameters']:
        op['parameters']=item['parameters']
    if 'requestBody' in item:op['requestBody']=item['requestBody']
    for p in op.get('parameters',[]):
        name=p['name']
        if name=='width' and path=='/api/files/{id}/content':p['schema']['enum']=[160,384,512,768,1024]
        if name=='kind' and path.startswith('/api/admin/search/'):p['schema']['enum']=['posts','units']
        if key=='get /api/me/transactions':
            if name=='direction':p['schema']['enum']=['ALL','IN','OUT','NEUTRAL']
            if name=='origin':p['schema']['enum']=['ALL','DEPOSIT','RENT','WALLET']
            if name=='month':p['schema']['pattern']=r'^\d{4}-(?:0[1-9]|1[0-2])$'
        if key=='get /api/me/coupons' and name=='status':
            p['schema']['enum']=['ALL','AVAILABLE','USED','EXPIRED']
    return op

def assemble(mvc):
    routes=route_table()
    notes=read(SCANNER.with_name('summaries.json'))
    agent=read(lab.AGENT/'docs/openapi-enjoyrent.json')
    docs=deepcopy(agent['components']['schemas'])
    extras={'get /ws/conversations','head /api/files/{id}/content'}
    for svc,model in mvc.items():
        expected={key for key,v in routes.items() if svc in v}-extras
        if expected!=set(model['ops']):
            raise ValueError(f'{svc}: routes and controllers differ: {expected ^ set(model["ops"])}')
        for name,schema in model['schemas'].items():
            if docs.setdefault(name,schema)!=schema:raise ValueError(f'Different layouts for {name}')
    denied='post /api/agent/v1/profiles/activate'
    assert {m+' '+p for p,verbs in agent['paths'].items() for m in verbs} == {
        k for k,v in routes.items() if v==['agent'] and k!=denied}
    projections(docs)
    schemas=dict(sorted(docs.items()))
    operations={}
    rows=[]
    for key,targets in sorted(routes.items(),key=lambda kv:kv[0].split()[::-1]):
        m,path=key.split()
        svc=targets[0]
        role,auth=security(key)
        if key==denied:
            op={'responses':{'403':response('接入版无演示身份切换功能')},'x-disabled':True}
        elif svc=='agent':
            op=deepcopy(agent['paths'][path][m])
            code=op['operationId']
            handler=next((n for n in ('verify_card',) if code.startswith(n+'_')),code.split('_')[0])
            notes[key]=AGENT_LABELS[code if code in AGENT_LABELS else handler]
            op['x-source-file']='../rent-agent/backend/app.py'
        elif path=='/ws/conversations':
            op={'responses':{'101':response('切换到 WebSocket，首帧须鉴权')},'x-protocol':'WebSocket'}
        elif svc=='gateway':
            props={'status':{'type':'string'}}
            if path=='/api/health':props['application']={'type':'string'}
            else:props['components']={'type':'object','additionalProperties':True}
            if path.endswith('/infra'):props['services']={'type':'object','additionalProperties':True}
            if path=='/actuator/health':props['groups']={'type':'array','items':{'type':'string'}}
            obj={'type':'object','properties':props,'required':['status']}
            op={'responses':{'200':response('正常',obj)}}
            if path!='/api/health':op['responses']['503']=response('存在不可用的依赖',obj)
            if path=='/actuator/health':
                for detail in op['responses'].values():
                    detail['content']['application/vnd.spring-boot.actuator.v3+json']={'schema':obj}
        else:
            op=from_java(key,svc,mvc[svc]['ops'])
            if len(targets)==2:
                assert targets==['promotion','search'] and path=='/api/posts'
                other=mvc['search']['ops'][key]
                # 空词归推荐服务，非空词另有可选的快速分页开关。
                assert [p['name'] for p in op['parameters']]+['exactTotal']==[p['name'] for p in other['parameters']]
                flag=deepcopy(other['parameters'][-1])
                flag['description']='只对非空关键词生效。空词推荐始终返回精确总数。'
                op['parameters'].append(flag)
                op['x-search-method']=other['controller']+'.'+other['method']
        op['tags']=[svc]
        op['x-apifox-folder']=svc
        op['x-services']=targets
        op['x-access']=role
        op['security']=auth
        op['operationId']=svc+'_'+m+'_'+re.sub('[^A-Za-z0-9]+','_',path).strip('_')
        op['summary']=notes[key]
        op['description']=EXPLAIN.get(key,notes[key]+'。')+'\n\n访问范围为'+role+'。'
        if path.startswith('/api/demo/'):op['x-simulated-payment']=True
        if svc!='agent' and not path.startswith('/actuator/'):
            statuses=['400','429','503']
            if auth:statuses+=['401','403','404']
            if path in ('/api/auth/login','/api/auth/refresh'):statuses.append('401')
            if m in ('put','post','delete','patch'):statuses+=['409','415']
            if key=='post /api/files':statuses+=['413']
            for status in statuses:op['responses'].setdefault(status,{'$ref':'#/components/responses/Error'+status})
        for value in op['responses'].values():
            if '$ref' not in value:
                value.setdefault('headers',{})['X-Request-ID']={'$ref':'#/components/headers/RequestID'}
        operations.setdefault(path,{})[m]=op
        rows.append([m.upper(),path,'/'.join(targets),role,op['summary'],op['operationId']])
    errors={400:'参数或业务条件不满足',401:'身份无效或已退出',403:'无权操作',404:'记录不存在或对本人不可见',
            409:'版本或状态冲突，按原号查证后处理',413:'文件过大',415:'请求格式不受支持',429:'请求过于频繁',503:'依赖暂不可用'}
    components={'schemas':schemas,'headers':{'RequestID':{'description':'由网关分配的请求编号',
            'schema':{'type':'string','format':'uuid'}}},
        'responses':{'Error'+str(k):{**response(v,ref('GatewayError')),
           'headers':{'X-Request-ID':{'$ref':'#/components/headers/RequestID'}}} for k,v in errors.items()},
        'securitySchemes':{'BearerAuth':{'type':'http','scheme':'bearer','bearerFormat':'JWT'},
           'Delegation':{'type':'apiKey','in':'header','name':'X-Er-Agent-Callback','description':'仅平台助手回调使用，客户端不能自行签发。'}}}
    return {'openapi':'3.1.0','info':{'title':'享租客 · 微服务网关','version':'1.0.0',
            'description':'本机隔离服务。金额均为模拟资金，单位为分。使用开发或测试环境的短期访问凭证。不要把凭证写入集合或导出文件。'},
        'servers':[{'url':runner.url(e,'gateway'),'description':'开发环境' if e=='dev' else '测试环境'} for e in lab.ENVS],
        'tags':[{'name':n} for n in ('gateway',*lab.SERVICES,'agent')],'paths':operations,'components':components},rows


def validate(doc):
    ids=set()
    routes=route_table()
    for path,methods in doc['paths'].items():
        for method,op in methods.items():
            assert routes[method+' '+path]==op['x-services']
            assert op['operationId'] not in ids
            ids.add(op['operationId'])
            args=[p['name'] for p in op.get('parameters',[]) if p.get('in')=='path' and p.get('required')]
            assert sorted(args)==sorted(re.findall(r'\{(\w+)\}',path)),path
            assert all(set(entry)<=set(doc['components']['securitySchemes']) for entry in op['security'])
            assert op['responses'] and not path.startswith('/internal')
            assert not re.search(r'[\x00-\x1f]',op['summary']),path
    assert len(routes)==len(ids)
    count=0
    def walk(item):
        nonlocal count
        if isinstance(item,dict):
            if '$ref' in item:
                count+=1
                assert item['$ref'].startswith('#/components/')
                ptr=doc
                for part in item['$ref'][2:].split('/'):ptr=ptr[part]
            for value in item.values():walk(value)
        if isinstance(item,list):
            for x in item:walk(x)
    walk(doc)
    schemes=doc['components']['schemas']
    assert set(schemes['identity.dto.RegisterRequest']['required'])=={'username','email','password','batchId','code'}
    for path in ('/api/auth/login','/api/auth/refresh'):
        assert '401' in doc['paths'][path]['post']['responses']
    assert 'reasonCode' in schemes['coupon.Coupons.Option']['properties']
    assert {'requestId','couponId','expectedPaidFen'}<=schemes['booking.dto.ContractContracts.Pay']['properties'].keys()
    for method in ('get','head'):
        params=doc['paths']['/api/files/{id}/content'][method]['parameters']
        assert [p['schema']['enum'] for p in params if p['name']=='width']==[[160,384,512,768,1024]]
    for path in ('/api/posts','/api/discovery/posts'):
        op=doc['paths'][path]['get']
        assert any(p['name']=='exactTotal' and p['schema']['default'] is True and not p['required'] for p in op['parameters'])
        assert op['responses']['200']['content']['application/json']['schema']['properties']['data']==ref('search.SearchController.PostPage')
    touch=doc['paths']['/api/posts/{id}/touch']['post']
    assert touch['requestBody']['required'] is False
    assert 'recorded' in touch['responses']['200']['content']['application/json']['schema']['properties']['data']['required']
    assert 'text/event-stream' in doc['paths']['/api/agent/v1/sessions/{sid}/runs']['post']['responses']['200']['content']
    for method,name in (('get','vector-context'),('post','vector-candidates'),('post','candidates'),('post','destinations/resolve'),('post','commutes/estimate')):
        assert doc['paths']['/api/rent-assistant/'+name][method]['security']==[{'Delegation':[]}]
    assert doc['paths']['/api/rent-assistant/public-index']['get']['security']==[{'BearerAuth':[]}]
    assert 'publicPlaceId' in schemes['agent.AssistantCatalog.Check']['properties']
    assert schemes['promotion.dto.CommuteContracts.Request']['properties']['origins']['maxItems']==3
    for name in ('commutes/estimate','destinations/resolve'):
        op=doc['paths']['/api/rent-assistant/'+name]['post']
        assert op['responses']['200']['headers']['Cache-Control']['schema']['const']=='no-store'
    return dict(operations=len(ids),paths=len(doc['paths']),schemas=len(schemes),checkedRefs=count,
                forwarded=len(routes)-3,local=3,unresolved=0)


def export(check=False, use_cache=False):
    import io
    runner.check()
    model=read(CACHE/'mvc.json') if use_cache else compiled()
    result,rows=assemble(model)
    summary=validate(result)
    stream=io.StringIO()
    writer=csv.writer(stream,lineterminator='\n')
    writer.writerow(['方法','路径','服务','访问范围','用途','操作编号'])
    writer.writerows(rows)
    files={SCHEMA:json.dumps(result,ensure_ascii=False,indent=2)+'\n','routes.csv':'\ufeff'+stream.getvalue()}
    OUTPUT.mkdir(parents=True,exist_ok=True)
    for entry,data in files.items():
        target=OUTPUT/entry
        if check:
            if target.read_text('utf8')!=data:raise ValueError('Stale public contract: '+entry)
        else:
            target.write_text(data,encoding='utf8',newline='\n')
    summary.update(handlers={s:len(row['ops']) for s,row in model.items()},freshScan=not use_cache,
                   sha256=hashlib.sha256(files[SCHEMA].encode()).hexdigest())
    if not use_cache:
        EVIDENCE.mkdir(parents=True,exist_ok=True)
        lab.write_json(EVIDENCE/'contracts.json',summary)
    print('OpenAPI verified',summary)


if __name__=='__main__':
    if not __debug__:raise RuntimeError('Assertions must be enabled')
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check',action='store_true')
    parser.add_argument('--cached',action='store_true',help=argparse.SUPPRESS)
    args=parser.parse_args()
    export(args.check,args.cached)
