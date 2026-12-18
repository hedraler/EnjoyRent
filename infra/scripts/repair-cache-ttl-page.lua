-- redis-cli --eval infra/scripts/repair-cache-ttl-page.lua , <exact-prefix-with-colon> <cursor> <business|auth>
-- One bounded SCAN page. Continue with the returned cursor after a short pause until it returns 0.
local prefix, cursor, scope = ARGV[1], ARGV[2], ARGV[3]
if not prefix or #prefix < 3 or prefix:sub(-1) ~= ':' or prefix:find('[^%w_:%.%-]')
   or not cursor or not cursor:match('^%d+$') or (scope ~= 'business' and scope ~= 'auth') then
    return redis.error_reply('expected an exact namespace, unsigned cursor and scope')
end
local page = redis.call('SCAN', cursor, 'MATCH', prefix .. '*', 'COUNT', 100)
local markers, removed, windows, revoked = 0, 0, 0, 0
for _,key in ipairs(page[2]) do
    if redis.call('PTTL',key) == -1 then
        local name = key:sub(#prefix+1)
        if scope == 'business' and (name:match('^property%.public:%d+:version$') or name:match('^property%.stats:%d+:version$')) then
            local jitter = tonumber(redis.sha1hex(key):sub(1,8),16) % 21600001
            redis.call('PEXPIRE',key,86400000+jitter)
            markers = markers+1
        elseif scope == 'business' and (name:match('^property%.public:%d+$') or name:match('^property%.stats:%d+$')) then
            redis.call('DEL',key)
            removed = removed+1
        elseif (scope == 'business' and name:match('^limit:public%-miss:')) or
               (scope == 'auth' and (name:match('^limit:account:%x+$') or name:match('^limit:ip:%x+$'))) then
            redis.call('EXPIRE',key,60)
            windows = windows+1
        elseif scope == 'auth' and name:match('^login:{[%x%-]+}$') then
            -- The historical schema has no trusted absolute deadline from which to repair a persistent session.
            redis.call('DEL',key)
            revoked = revoked+1
        end
    end
end
return {page[1],markers,removed,windows,revoked}
