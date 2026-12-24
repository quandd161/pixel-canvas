-- Replaces the checkpoint unless the stored one is as new or newer: all nodes save theirs.
-- KEYS: pixels, offset    ARGV: pixels, offset
if tonumber(ARGV[2]) <= tonumber(redis.call('GET', KEYS[2]) or '-1') then
  return 0
end
redis.call('MSET', KEYS[1], ARGV[1], KEYS[2], ARGV[2])
return 1
