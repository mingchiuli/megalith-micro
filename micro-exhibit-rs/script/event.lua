-- Redis serializes both the revision check and the matching state transition.
local owner = redis.call('GET', KEYS[6])
-- Older rebuilders cannot protect concurrent updates to their staging bitmap.
if owner and string.sub(owner, 1, 3) ~= 'v2:' then return 0 end
local revision = ARGV[1]
local previous = redis.call('GET', KEYS[1])
if previous and (#previous > #revision or (#previous == #revision and previous >= revision)) then return 1 end
local operation = ARGV[2]
if operation == '3' or (operation == '2' and ARGV[4] == '0') then redis.call('DEL', KEYS[4]) end
if operation == '3' then redis.call('ZREM', KEYS[5], ARGV[3]) end
local present = operation == '3' and 0 or 1
if owner then
    redis.call('SETBIT', KEYS[7], ARGV[3], present)
    redis.call('SADD', KEYS[8], ARGV[3])
    redis.call('PEXPIREAT', KEYS[8], redis.call('PEXPIRETIME', KEYS[6]))
elseif redis.call('EXISTS', KEYS[2], KEYS[3]) == 2 then
    redis.call('SETBIT', KEYS[2], ARGV[3], present)
else
    redis.call('DEL', KEYS[3])
end
redis.call('SET', KEYS[1], revision, 'EX', 2592000)
return 1
