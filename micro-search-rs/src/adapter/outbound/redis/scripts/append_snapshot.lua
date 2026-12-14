-- Publish the generation pointer only with the last complete chunk.
if redis.call('llen', KEYS[1]) ~= tonumber(ARGV[1]) then return 0 end
local length = redis.call('rpush', KEYS[1], unpack(ARGV, 5))
redis.call('pexpire', KEYS[1], ARGV[3])
if length == tonumber(ARGV[2]) then
    redis.call('psetex', KEYS[2], ARGV[3], ARGV[4])
end
return length
