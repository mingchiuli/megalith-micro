-- The public writer has retired the old epoch and confirmed the Meilisearch task.
-- Publish the next epoch last, so no reader can see a partially updated hash.
if redis.call('exists', KEYS[1]) ~= 0 then return 0 end
if KEYS[3] then
    -- Move the hash in O(1); preserve its deadline and both ranking pointer deadlines.
    if redis.call('exists', KEYS[3]) ~= 0 then
        redis.call('rename', KEYS[3], KEYS[2])
    end
    redis.call('copy', KEYS[4], KEYS[5])
    redis.call('copy', KEYS[6], KEYS[7])
end
redis.call('hset', KEYS[2], unpack(ARGV, 3))
redis.call('pexpire', KEYS[2], ARGV[2], 'NX')
redis.call('set', KEYS[1], ARGV[1])
return 1
