-- The Java adapter prepends the master run_id/role guard. All generation objects use the same hash tag.
local meta, lease, retired = KEYS[1], KEYS[2], KEYS[3]
local op, run, topology, prefix, layout = ARGV[1], ARGV[2], ARGV[3], ARGV[4], ARGV[5]
local bits, k, capacity, probability = ARGV[6], ARGV[7], ARGV[8], ARGV[9]
local leaseMs, graceMs = tonumber(ARGV[10]), tonumber(ARGV[11])
if not permitted(run) then return 'UNTRUSTED' end
local function field(f) return redis.call('HGET',meta,f) end
local function reg(f,v) redis.call('HSET',meta,f,v) end
local function timeMs()
    local t=redis.call('TIME')
    return tonumber(t[1])*1000+math.floor(tonumber(t[2])/1000)
end
local function decimal(s) return s and (s=='0' or string.match(s,'^[1-9]%d*$')) end
local function greater(a,b) return #a>#b or (#a==#b and a>b) end
local function data(g) return prefix..':gen:'..g end
local function validGen(g) return g and #g==36 and not string.find(g,'[^%da-f%-]') end
local function configured(g)
    if not validGen(g) then return false end
    local config=data(g)..':config'
    if redis.call('TYPE',config).ok~='hash' then return false end
    local v=redis.call('HMGET',config,'size','hashIterations','expectedInsertions','falseProbability')
    return v[1]==bits and v[2]==k and v[3]==capacity and v[4]==probability
end
local bytes=math.ceil(tonumber(bits)/8)
local function intact(g)
    if not configured(g) then return false end
    local key=data(g)
    return redis.call('TYPE',key).ok=='string' and redis.call('STRLEN',key)==bytes+36
        and redis.call('GETRANGE',key,bytes,bytes+35)==g
end
local function allSet(g,first)
    for i=first,#ARGV do
        if redis.call('GETBIT',data(g),ARGV[i])==0 then return false end
    end
    return true
end
local function retire(g)
    if validGen(g) then redis.call('ZADD',retired,'NX',timeMs()+graceMs,g) end
end
local function abandon()
    retire(field('candidate'))
    redis.call('HDEL',meta,'candidate','progress')
    redis.call('DEL',lease)
end
local function reset(epoch)
    retire(field('active'))
    abandon()
    redis.call('HDEL',meta,'active','high','activeLayout')
    reg('epoch',epoch)
    reg('topology',topology)
end
if op=='plan' then
    if field('topology')~=topology or not field('epoch') then reset(ARGV[12]) end
    if field('candidate') and redis.call('GET',lease)~=field('candidate') then abandon() end
end
if field('topology')~=topology then return 'UNTRUSTED' end
local epoch=field('epoch')
local active, high, candidate=field('active') or '', field('high') or '0', field('candidate') or ''
local function healthy()
    return field('activeLayout')==layout and decimal(high) and intact(active)
end
local function working()
    return validGen(candidate) and redis.call('GET',lease)==candidate
end
if op=='pause' then
    if field('paused') then return 'BUSY' end
    reset(ARGV[12])
    reg('paused',ARGV[12])
    return 'OK'
elseif op=='resume' then
    if field('paused')~=ARGV[12] then return 'STALE' end
    redis.call('HDEL',meta,'paused')
    return 'OK'
elseif op=='garbage' then
    local list=redis.call('ZRANGEBYSCORE',retired,'-inf',timeMs(),'LIMIT',0,16)
    return table.concat(list,'|')
elseif op=='collect' or op=='collected' then
    local g=ARGV[12]
    local due=redis.call('ZSCORE',retired,g)
    if not validGen(g) or active==g or candidate==g or redis.call('GET',lease)==g
        or not due or tonumber(due)>timeMs() then return 'STALE' end
    if op=='collected' then
        if redis.call('EXISTS',data(g),data(g)..':config')~=0 then return 'BUSY' end
        redis.call('ZREM',retired,g)
    end
    return 'OK'
elseif op=='abandon' then
    if candidate==ARGV[12] then abandon()
    elseif active~=ARGV[12] then retire(ARGV[12]) end
    return 'OK'
end
if field('paused') then return 'PAUSED' end
if op=='plan' then
    return table.concat({epoch,active,high,healthy() and '1' or '0'},'|')
elseif op=='read' then
    if not healthy() then return 'UNREADY' end
    if greater(ARGV[12],high) then return 'OUTSIDE' end
    return epoch..'|'..active
elseif op=='negative' then
    if epoch~=ARGV[12] or active~=ARGV[13] or not healthy() then return 'UNREADY' end
    if greater(ARGV[14],high) then return 'OUTSIDE' end
    return allSet(active,15) and 'POSSIBLE' or 'ABSENT'
elseif op=='targets' then
    if not healthy() then active='' end
    -- Even an uninitialised candidate counts: the caller must retry before acknowledging.
    return table.concat({epoch,active,working() and candidate or '',working() and intact(candidate) and '1' or '0'},'|')
elseif op=='confirm' then
    if epoch~=ARGV[12] or not healthy() or active~=ARGV[13] or not allSet(active,15) then return 'STALE' end
    local desired=working() and candidate or ''
    if desired~=ARGV[14] then return 'STALE' end
    if desired~='' and (not intact(desired) or not allSet(desired,15)) then return 'STALE' end
    return 'OK'
end
-- All construction operations fence the original state, including incremental batches.
if epoch~=ARGV[12] or active~=ARGV[13] or high~=ARGV[14] then return 'STALE' end
local target=ARGV[15]
if op=='prepare' then
    if working() then return 'BUSY' end
    abandon()
    reg('candidate',target)
    reg('progress','0')
    redis.call('SET',lease,target,'PX',leaseMs)
    return 'OK'
elseif op=='init' then
    if not working() or candidate~=target or not configured(target) or redis.call('EXISTS',data(target))~=0
        then return 'STALE' end
    redis.call('SETRANGE',data(target),bytes,target)
    return 'OK'
end
local rebuilding=target~=active
if rebuilding then
    if not working() or target~=candidate or not intact(target) then return 'STALE' end
elseif working() or not healthy() then return 'STALE' end
if op=='batch' then
    if not allSet(target,17) then return 'STALE' end
    if rebuilding and greater(ARGV[16],field('progress') or '0') then
        reg('progress',ARGV[16])
        redis.call('PEXPIRE',lease,leaseMs)
    end
    return 'OK'
elseif op=='publish' then
    if not rebuilding and greater(high,ARGV[16]) then return 'STALE' end
    if rebuilding then
        retire(active)
        redis.call('HDEL',meta,'candidate','progress')
        redis.call('DEL',lease)
    end
    redis.call('HSET',meta,'active',target,'high',ARGV[16],'activeLayout',layout,
        'size',bits,'hashIterations',k,'expectedInsertions',capacity,'falseProbability',probability)
    return 'OK'
end
return redis.error_reply('unknown bloom operation')
