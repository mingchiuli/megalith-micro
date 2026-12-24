local username = redis.call('GET', KEYS[1])
if not username or username ~= ARGV[1] then
  return 0
end
local deadline = redis.call('PEXPIRETIME', KEYS[1])
if deadline <= 0 then return 0 end
redis.call('DEL', KEYS[1])
return deadline
