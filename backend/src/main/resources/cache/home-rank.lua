-- KEYS[1] is the environment-specific {rec:home} root. All generation keys share its slot.
local root, op, generation = KEYS[1], ARGV[1], ARGV[2]
local current, stage = root..':current', root..':stage'
local function pointer(key)
    if redis.call('TYPE',key).ok ~= 'string' then return nil end
    local value = redis.call('GET',key)
    if value and #value == 36 and not string.find(value,'[^%da-f%-]') then return value end
end
local active = pointer(current)
local function keys(g)
    return root..':'..g..':scores', root..':'..g..':versions'
end
local function healthy(g)
    if not g then return false end
    local scores, versions = keys(g)
    return redis.call('TYPE', versions).ok == 'hash' and redis.call('TYPE', scores).ok == 'zset'
        and redis.call('HGET', versions, '#generation') == g and redis.call('ZSCORE', scores, '#') ~= false
end
if op == 'begin' then
    if not healthy(pointer(stage)) then redis.call('DEL',stage) end
    if not redis.call('SET', stage, generation, 'NX', 'EX', 1800) then return {} end
    local scores, versions = keys(generation)
    redis.call('HSET', versions, '#generation', generation)
    redis.call('ZADD', scores, '-inf', '#')
    redis.call('EXPIRE', versions, 1800)
    redis.call('EXPIRE', scores, 1800)
    return {generation}
end
if op == 'read' then
    if not healthy(active) or (generation ~= '' and active ~= generation) then return {} end
    local scores = keys(active)
    local page = redis.call('ZREVRANGE', scores, ARGV[3], ARGV[4])
    if page[#page] == '#' then table.remove(page) end
    for _, id in ipairs(page) do
        if not string.match(id,'^[1-9]%d*$') or #id>19 or (#id==19 and id>'9223372036854775807') then
            redis.call('DEL',current)
            return {}
        end
    end
    table.insert(page, 1, active)
    return page
end
if op == 'active-write' then
    generation = active
elseif redis.call('GET',stage) ~= generation then
    return {}
end
if not healthy(generation) then return {} end
local scores, versions = keys(generation)
if op == 'publish' then
    redis.call('PERSIST', scores)
    redis.call('PERSIST', versions)
    redis.call('SET', current, generation)
    redis.call('DEL', stage)
    -- MySQL retains the last published generation even if the Redis pointer alone was lost.
    for _, old in ipairs({active or '', ARGV[3] or ''}) do
        if #old==36 and not string.find(old,'[^%da-f%-]') and generation ~= old then
            local oldScores, oldVersions = keys(old)
            redis.call('EXPIRE',oldScores,600)
            redis.call('EXPIRE',oldVersions,600)
        end
    end
    return {generation}
end
-- Compare unsigned decimal BIGINT versions as strings, including versions beyond Lua's exact integer range.
local id, incoming, eligible, score = ARGV[3], ARGV[4], ARGV[5], ARGV[6]
local previous = redis.call('HGET', versions, id)
if not previous or #previous < #incoming or (#previous == #incoming and previous < incoming)
        or (previous == incoming and eligible == '0') then
    redis.call('HSET', versions, id, incoming)
    if eligible == '1' then redis.call('ZADD', scores, score, id) else redis.call('ZREM', scores, id) end
end
if op == 'stage-write' then
    redis.call('EXPIRE', stage, 1800)
    redis.call('EXPIRE', scores, 1800)
    redis.call('EXPIRE', versions, 1800)
end
return {generation}
