-- Cooldown check, pixel write and sequence number in one atomic step.
-- KEYS: canvas, seq, cooldown    ARGV: pixel index, colour, cooldown in ms
-- Returns {1, seq} when placed, {0, remaining ms} while cooling down.
local cooldown = tonumber(ARGV[3])
if cooldown > 0 and not redis.call('SET', KEYS[3], '1', 'PX', cooldown, 'NX') then
  return {0, redis.call('PTTL', KEYS[3])}
end
redis.call('BITFIELD', KEYS[1], 'SET', 'u4', '#' .. ARGV[1], ARGV[2])
return {1, redis.call('INCR', KEYS[2])}
