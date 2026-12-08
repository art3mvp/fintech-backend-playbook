-- Distributed token bucket, executed atomically by Redis (EVALSHA), one hash per key.
-- KEYS[1] = "rl:orders:{accountId}"
-- ARGV[1] = capacity (burst), ARGV[2] = refill tokens per second,
-- ARGV[3] = now in milliseconds (supplied by the caller), ARGV[4] = tokens requested (usually 1)
--
-- Why a script: read-modify-write of (tokens, ts) must be atomic across all pods; a script runs
-- without interleaving, so no WATCH/MULTI retry loop is needed.
-- Trade-off: "now" comes from the app servers, so clock skew between pods slightly distorts the
-- refill. Acceptable for rate limiting (it is a fairness tool, not a ledger). Elapsed time is clamped
-- at 0 so a pod with a slow clock cannot make tokens negative.

local key       = KEYS[1]
local capacity  = tonumber(ARGV[1])
local rate      = tonumber(ARGV[2])
local now       = tonumber(ARGV[3])
local requested = tonumber(ARGV[4])

local state  = redis.call('HMGET', key, 'tokens', 'ts')
local tokens = tonumber(state[1])
local ts     = tonumber(state[2])

if tokens == nil then
  tokens = capacity   -- new key starts full
  ts = now
end

local elapsed = math.max(0, now - ts)
tokens = math.min(capacity, tokens + (elapsed / 1000.0) * rate)

local allowed = 0
local retry_after_ms = 0
if tokens >= requested then
  tokens = tokens - requested
  allowed = 1
else
  retry_after_ms = math.ceil(((requested - tokens) / rate) * 1000)
end

redis.call('HSET', key, 'tokens', tokens, 'ts', now)
-- Expire idle keys: after capacity/rate seconds the bucket would be full anyway, so state is redundant.
redis.call('PEXPIRE', key, math.ceil((capacity / rate) * 1000) + 1000)

-- Return the token count as a string: Redis truncates Lua numbers to integers in replies.
return { allowed, retry_after_ms, tostring(tokens) }
