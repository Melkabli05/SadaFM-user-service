-- Increments cached unread counters only if the key already exists in Redis.
-- KEYS: list of notif:unread:{userId} keys; ARGV[1]: TTL in seconds.
local ttl = tonumber(ARGV[1])
local updated = 0
for i = 1, #KEYS do
    if redis.call('EXISTS', KEYS[i]) == 1 then
        redis.call('INCR', KEYS[i])
        redis.call('EXPIRE', KEYS[i], ttl)
        updated = updated + 1
    end
end
return updated
