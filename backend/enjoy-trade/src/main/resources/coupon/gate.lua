-- KEYS share the campaign hash slot: metadata, available stock, tenant map, retained stream.
local m,s,u,x=KEYS[1],KEYS[2],KEYS[3],KEYS[4]
local op=ARGV[1]
local function now()
 local t=redis.call('TIME'); return tonumber(t[1])*1000+math.floor(tonumber(t[2])/1000)
end
local function hasgroup()
 if redis.call('EXISTS',x)==0 then return false end
 for _,g in ipairs(redis.call('XINFO','GROUPS',x)) do
  for i=1,#g,2 do if g[i]=='name' and g[i+1]=='issuers' then return true end end
 end
 return false
end
local function intact()
 local count=redis.call('HGET',m,'accepted');local stock=redis.call('GET',s)
 return count and string.match(count,'^%d+$') and stock and string.match(stock,'^%d+$')
    and redis.call('HGET',m,'expectedStock')==stock and redis.call('HGET',u,'_version')==redis.call('HGET',m,'version')
    and redis.call('HLEN',u)==tonumber(count)+1 and redis.call('EXISTS',x)==1 and redis.call('XLEN',x)==tonumber(count) and hasgroup()
end
-- Only for local Sentinel, not sharded Redis. Return a bounded page in one round trip.
if op=='meters' then
 local out={};local t=now()
 for j=1,#KEYS,4 do
  m,s,u,x=KEYS[j],KEYS[j+1],KEYS[j+2],KEYS[j+3]
  local state=redis.call('HGET',m,'state')
  local available='';local claim=''
  if ARGV[2]~='0' then claim=redis.call('HGET',u,ARGV[2]) or '' end
  if not intact() then state='PAUSED'
  else
   available=redis.call('GET',s)
   if state=='STOPPED' or t>=tonumber(redis.call('HGET',m,'end')) then state='ENDED'
   elseif state~='OPEN' then state='PAUSED'
   elseif t<tonumber(redis.call('HGET',m,'start')) then state='UPCOMING'
   elseif tonumber(available)<=0 then state='SOLD_OUT'
   else state='AVAILABLE' end
  end
  table.insert(out,state..'|'..available..'|'..claim)
 end
 return out
end
if op=='prepare' then
 -- Only called under a locked MySQL PREPARING row. OPEN campaigns never enter this branch again.
 local state,ver,accepted=unpack(redis.call('HMGET',m,'state','version','accepted'))
 if (state and state~='PREPARED' and state~='PAUSED') or (ver and ver~=ARGV[2]) or (accepted and accepted~='0')
   or redis.call('XLEN',x)~=0 or redis.call('HLEN',u)>redis.call('HEXISTS',u,'_version') then return 'PAUSED' end
 if not hasgroup() then redis.call('XGROUP','CREATE',x,'issuers','0','MKSTREAM') end
 redis.call('HSET',m,'state','PREPARED','accepted',0,'version',ARGV[2],'start',ARGV[3],'end',ARGV[4],'expectedStock',ARGV[5])
 redis.call('SET',s,ARGV[5]); redis.call('HSET',u,'_version',ARGV[2])
 return 'OK'
end
if op=='pause' then redis.call('HSET',m,'state','PAUSED','fence',ARGV[2]); return 'OK' end
if op=='stop' then
 if ARGV[2]=='PREPARING' and not hasgroup() then redis.call('XGROUP','CREATE',x,'issuers','0','MKSTREAM') end
 local cutoff=redis.call('HGET',m,'stoppedAt')
 if cutoff and redis.call('HGET',m,'state')=='STOPPED' then return cutoff end
 cutoff=tostring(now());redis.call('HSET',m,'state','STOPPED','stoppedAt',cutoff); return cutoff
end
if op=='repair' then
 -- DB campaign lock and paused gate fence both consumers and admissions during reconciliation.
 if redis.call('HGET',m,'fence')~=ARGV[9] or redis.call('HGET',m,'state')~='PAUSED' or redis.call('EXISTS',x)==0 then return 'PAUSED' end
 local n=tonumber(ARGV[7]); if redis.call('XLEN',x)~=n then return 'PAUSED' end
 if not hasgroup() then redis.call('XGROUP','CREATE',x,'issuers','0')
 elseif tonumber(ARGV[8])>0 then redis.call('XGROUP','SETID',x,'issuers','0') end
 redis.call('DEL',u); redis.call('HSET',u,'_version',ARGV[2])
 for i=10,#ARGV,3 do
  redis.call('HSET',u,ARGV[i],ARGV[i+1])
  if ARGV[i+2]=='1' then redis.call('HSET',m,'refund:'..ARGV[i+1],'1') end
 end
 redis.call('SET',s,ARGV[5])
 redis.call('HSET',m,'version',ARGV[2],'start',ARGV[3],'end',ARGV[4],'accepted',n,'state',ARGV[6],'expectedStock',ARGV[5])
 return 'OK'
end
if op=='admit' then
 local prior=redis.call('HGET',u,ARGV[2]); if prior then return prior end
end
if not intact() then
 -- Once a gap is observed, only reconciliation under the campaign lock may reopen admission.
 if redis.call('EXISTS',m)==1 and redis.call('HGET',m,'state')~='STOPPED' then redis.call('HSET',m,'state','PAUSED') end
 return 'PAUSED'
end
local state=redis.call('HGET',m,'state')
if op=='open' then
 if state=='PREPARED' then redis.call('HSET',m,'state','OPEN');return 'OK' end
 return state=='OPEN' and 'OK' or 'PAUSED'
end
if op=='reject' then
 if state=='PAUSED' or redis.call('HGET',u,ARGV[2])~=ARGV[3] then return 'PAUSED' end
 local row=redis.call('XRANGE',x,ARGV[4],ARGV[4])
 if #row~=1 then return 'PAUSED' end
 local fields={};for i=1,#row[1][2],2 do fields[row[1][2][i]]=row[1][2][i+1] end
 if fields.tenantId~=ARGV[2] or fields.claimId~=ARGV[3] or fields.version~=redis.call('HGET',m,'version') then return 'PAUSED' end
 if ARGV[5]=='1' and redis.call('HSETNX',m,'refund:'..ARGV[3],1)==1 then redis.call('HSET',m,'expectedStock',redis.call('INCR',s)) end
 if ARGV[5]=='0' and state=='OPEN' then redis.call('HSET',m,'state','PAUSED') end
 redis.call('XACK',x,'issuers',ARGV[4]);return 'OK'
end
local t=now()
if state=='STOPPED' or t>=tonumber(redis.call('HGET',m,'end')) then return 'ENDED' end
if state~='OPEN' then return 'PAUSED' end
if t<tonumber(redis.call('HGET',m,'start')) then return 'UPCOMING' end
if tonumber(redis.call('GET',s))<=0 then return 'SOLD_OUT' end
if op=='state' then return 'AVAILABLE' end
if op~='admit' then return redis.error_reply('invalid operation') end
redis.call('XADD',x,'*','claimId',ARGV[3],'campaignId',ARGV[4],'tenantId',ARGV[2],
 'version',redis.call('HGET',m,'version'),'acceptedAt',tostring(t))
redis.call('HSET',m,'expectedStock',redis.call('DECR',s));redis.call('HSET',u,ARGV[2],ARGV[3]);redis.call('HINCRBY',m,'accepted',1)
return ARGV[3]
