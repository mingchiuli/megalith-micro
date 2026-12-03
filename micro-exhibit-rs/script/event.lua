-- Compare decimal strings without losing precision on 64-bit revisions.
local revision = ARGV[1]
local previous = redis.call('GET', KEYS[1])
if previous and (#previous > #revision or (#previous == #revision and previous >= revision)) then return end
if ARGV[2] == '3' or (ARGV[2] == '2' and ARGV[3] == '0') then redis.call('DEL', KEYS[2]) end
redis.call('SET', KEYS[1], revision, 'EX', 2592000)
