-- KEYS: metadata, published bitmap, candidate bitmap (same Redis hash slot).
-- Each bitmap carries its generation in the first 36 bytes. All membership
-- operations check the header AND exact allocated length before using any bit.
local meta, live, stage = KEYS[1], KEYS[2], KEYS[3]
local op, layout, bytes = ARGV[1], ARGV[2], tonumber(ARGV[3])
local function field(name) return redis.call('HGET', meta, name) end
local function intact(key, generation, format)
    return generation and string.len(generation) == 36 and format == layout
        and redis.call('STRLEN', key) == 36 + bytes
        and redis.call('GETRANGE', key, 0, 35) == generation
end
local function decimal(n) return n and (n == '0' or string.match(n, '^[1-9][0-9]*$')) end
-- Compare decimal longs as strings; Lua doubles cannot distinguish consecutive IDs above 2^53.
local function greater(a, b)
    return #a > #b or (#a == #b and a > b)
end
local function mark(key, start)
    for i = start, #ARGV do redis.call('SETBIT', key, 288 + tonumber(ARGV[i]), 1) end
end
if op == 'pause' then
    if field('paused') then
        return field('epoch') == ARGV[4] and 'OK' or 'BUSY'
    end
    redis.call('HSET', meta, 'epoch', ARGV[4], 'paused', '1')
    redis.call('HDEL', meta, 'generation', 'high', 'layout', 'building', 'buildLayout')
    redis.call('DEL', live, stage)
    return 'OK'
end
if op == 'resume' then
    if field('paused') ~= '1' or field('epoch') ~= ARGV[4] then return 'STALE' end
    redis.call('HDEL', meta, 'paused')
    return 'OK'
end
if field('paused') then return 'PAUSED' end
local generation, high = field('generation'), field('high')
local function liveHealthy() return decimal(high) and intact(live, generation, field('layout')) end
if op == 'check' then
    if not liveHealthy() then return 'UNREADY' end
    if greater(ARGV[4], high) then return 'OUTSIDE' end
    for i = 5, #ARGV do
        if redis.call('GETBIT', live, 288 + tonumber(ARGV[i])) == 0 then return 'ABSENT' end
    end
    return 'POSSIBLE'
end
if op == 'created' then
    if liveHealthy() then mark(live, 4) end
    if intact(stage, field('building'), field('buildLayout')) then mark(stage, 4) end
    return 'OK'
end
if op == 'plan' then
    redis.call('HSETNX', meta, 'epoch', ARGV[4])
    return table.concat({field('epoch'), generation or '', high or '0', liveHealthy() and '1' or '0'}, '|')
end
-- Pin the original epoch, active generation and original H through the entire scan.
if field('epoch') ~= ARGV[4] or (generation or '') ~= ARGV[5] or (high or '0') ~= ARGV[6] then
    return 'STALE'
end
if op == 'prepare' then
    local building = field('building')
    if intact(stage, building, field('buildLayout')) then return building end
    redis.call('SET', stage, ARGV[7])
    redis.call('SETRANGE', stage, 35 + bytes, string.char(0))
    redis.call('HSET', meta, 'building', ARGV[7], 'buildLayout', layout)
    return ARGV[7]
end
local target = ARGV[7]
local rebuilding = target ~= generation
local key = rebuilding and stage or live
if rebuilding then
    if field('building') ~= target or not intact(stage, target, field('buildLayout')) then return 'STALE' end
elseif not liveHealthy() then return 'STALE' end
if op == 'batch' then
    mark(key, 8)
    return 'OK'
end
if op ~= 'publish' then return redis.error_reply('unknown bitmap operation') end
if not rebuilding and greater(high, ARGV[8]) then return 'STALE' end
if rebuilding then
    redis.call('RENAME', stage, live)
    redis.call('HDEL', meta, 'building', 'buildLayout')
end
redis.call('HSET', meta, 'generation', target, 'high', ARGV[8], 'layout', layout)
return 'OK'
