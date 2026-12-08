-- Token bucket, evaluated atomically inside Redis (a Lua script runs without interleaving other commands).
-- KEYS[1] = bucket key, e.g. "rl:{acct:3f2a...}:orders"   (hash tag keeps the key on one cluster slot)
-- ARGV[1] = capacity (max burst, tokens)
-- ARGV[2] = refill rate in tokens per second
-- ARGV[3] = tokens requested by this call (usually 1)
--
-- Uses the Redis server clock (TIME), not the app clock, so N app instances with skewed clocks agree.
-- Calling TIME inside a script is allowed with effects replication, the default since Redis 5.

local key        = KEYS[1]
local capacity   = tonumber(ARGV[1])
local refill     = tonumber(ARGV[2])
local requested  = tonumber(ARGV[3])

local t          = redis.call('TIME')                      -- { seconds, microseconds }
local now_ms     = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local state      = redis.call('HMGET', key, 'tokens', 'ts')
local tokens     = tonumber(state[1])
local last_ms    = tonumber(state[2])
if tokens == nil then                                       -- first request: start with a full bucket
  tokens  = capacity
  last_ms = now_ms
end

-- Refill proportionally to elapsed time, never above capacity.
local elapsed    = math.max(0, now_ms - last_ms)
tokens           = math.min(capacity, tokens + elapsed * refill / 1000)

local allowed    = 0
local retry_ms   = 0
if tokens >= requested then
  tokens  = tokens - requested
  allowed = 1
else
  retry_ms = math.ceil((requested - tokens) * 1000 / refill) -- time until enough tokens exist
end

redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(now_ms))  -- store as string: keeps fractions
-- Expire idle buckets: time to refill completely, plus a margin. Keeps memory bounded.
redis.call('PEXPIRE', key, math.ceil(capacity * 1000 / refill) + 1000)

-- Lua numbers are truncated to integers in the reply, so return integers explicitly.
return { allowed, math.floor(tokens), retry_ms }
