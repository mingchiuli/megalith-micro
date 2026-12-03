for i = 1, #KEYS do
    redis.call('PFADD', KEYS[i], ARGV[1])
    redis.call('EXPIRE', KEYS[i], ARGV[i + 1], 'NX')
end
