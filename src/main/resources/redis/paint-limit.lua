-- May this user, from this address, paint now? Checks both limits before it uses up either one, so a
-- pixel refused by one limit does not count against the other.
-- KEYS: cooldown of the user, limit of the address
-- ARGV: cooldown in ms, interval of the address in ms (0: no limit), burst of the address
-- Returns {0, 0} if so, {1, ms to wait} for the user's cooldown, {2, ms to wait} for the address.
local cooldown, interval, burst = tonumber(ARGV[1]), tonumber(ARGV[2]), tonumber(ARGV[3])

local left = redis.call('PTTL', KEYS[1])
if left > 0 then
  return {1, left}
end

if interval > 0 then
  -- GCRA: a token bucket stored as one number, the time at which the bucket is full again. Redis's own
  -- clock is used, because the clocks of the nodes differ.
  local time = redis.call('TIME')
  local now = time[1] * 1000 + math.floor(time[2] / 1000)
  local full_at = math.max(tonumber(redis.call('GET', KEYS[2]) or 0), now) + interval
  local wait = full_at - now - burst * interval
  if wait > 0 then
    return {2, wait}
  end
  redis.call('SET', KEYS[2], string.format('%d', full_at), 'PX', full_at - now)
end

if cooldown > 0 then
  redis.call('SET', KEYS[1], '1', 'PX', cooldown)
end
return {0, 0}
