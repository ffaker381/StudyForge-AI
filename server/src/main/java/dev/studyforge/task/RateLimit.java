package dev.studyforge.task;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
class RateLimit {
    // Charge both buckets or neither. Redis TIME gives all dispatchers one clock.
    private static final DefaultRedisScript<Long> TAKE =
            new DefaultRedisScript<>(
                    """
        local time = redis.call('TIME')
        local now = tonumber(time[1]) * 1000000 + tonumber(time[2])
        local remaining = {}
        for i,key in ipairs(KEYS) do
            local rate = tonumber(ARGV[i])
            local state = redis.call('HMGET', key, 'tokens', 'at')
            local elapsed = math.max(0, now - (tonumber(state[2]) or now))
            local tokens = math.min(rate, (tonumber(state[1]) or rate) + elapsed * rate / 1000000)
            if tokens < 1 then return 0 end
            remaining[i] = tokens - 1
        end
        for i,key in ipairs(KEYS) do
            redis.call('HSET', key, 'tokens', remaining[i], 'at', now)
            redis.call('EXPIRE', key, 5)
        end
        return 1
        """,
                    Long.class);

    private final StringRedisTemplate redis;
    private final String prefix;
    private final int global;
    private final int user;

    RateLimit(
            StringRedisTemplate redis,
            @Value("${studyforge.jobs.namespace}") String namespace,
            @Value("${studyforge.jobs.global-rate}") int global,
            @Value("${studyforge.jobs.user-rate}") int user) {
        if (global < 1 || user < 1)
            throw new IllegalArgumentException("Task rates must be positive");
        this.redis = redis;
        this.prefix = "{" + namespace + "}:rate:";
        this.global = global;
        this.user = user;
    }

    boolean reachable() {
        return "PONG"
                .equals(
                        redis.execute(
                                (org.springframework.data.redis.core.RedisCallback<String>)
                                        c -> c.ping()));
    }

    boolean allow(long owner) {
        return Long.valueOf(1)
                .equals(
                        redis.execute(
                                TAKE,
                                List.of(prefix + "all", prefix + owner),
                                String.valueOf(global),
                                String.valueOf(user)));
    }
}
