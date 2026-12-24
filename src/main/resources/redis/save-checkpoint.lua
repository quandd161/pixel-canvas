-- Replaces the checkpoint unless the stored one is as new or newer: all nodes save theirs.
-- KEYS: checkpoint    ARGV: offset, pixels, heat
if tonumber(ARGV[1]) <= tonumber(redis.call('HGET', KEYS[1], 'offset') or '-1') then
  return 0
end
redis.call('HSET', KEYS[1], 'offset', ARGV[1], 'pixels', ARGV[2], 'heat', ARGV[3])
return 1
