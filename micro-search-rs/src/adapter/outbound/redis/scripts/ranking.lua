-- Keep current cursors stable until the original deadline. A staged pointer belongs
-- only to this public epoch, and RENAME preserves its absolute expiry.
local current = redis.call('get', KEYS[1])
local staged = redis.call('get', KEYS[2])
if not current and staged then
    redis.call('rename', KEYS[2], KEYS[1])
    current = staged
    staged = nil
end
if not current then return nil end
return {current, staged and -1 or redis.call('pttl', KEYS[1])}
