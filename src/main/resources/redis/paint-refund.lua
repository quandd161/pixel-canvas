-- Undoes paint-limit.lua for a pixel that could not be painted.
-- KEYS: cooldown of the user, limit of the address    ARGV: interval of the address in ms
redis.call('DEL', KEYS[1])
local full_at = redis.call('GET', KEYS[2])
if full_at then
  redis.call('SET', KEYS[2], string.format('%d', full_at - ARGV[1]), 'KEEPTTL')
end
return 0
