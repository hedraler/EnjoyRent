local batch
if ARGV[5]=='fresh' then
 local res=redis.call('XREADGROUP','GROUP','issuers',ARGV[1],'COUNT',ARGV[4],'STREAMS',KEYS[1],'>')
 if not res then return {} end
 batch={'0-0',res[1][2]}
else
 batch=redis.call('XAUTOCLAIM',KEYS[1],'issuers',ARGV[1],ARGV[2],ARGV[3],'COUNT',ARGV[4])
end
local out={batch[1]}
for _,r in ipairs(batch[2]) do
 local f={};for i=1,#r[2],2 do f[r[2][i]]=r[2][i+1] end
 table.insert(out,table.concat({r[1],f.claimId,f.campaignId,f.tenantId,f.version,f.acceptedAt},'|'))
end
return out
