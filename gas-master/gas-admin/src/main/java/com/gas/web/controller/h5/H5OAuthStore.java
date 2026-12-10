package com.gas.web.controller.h5;

import java.time.Duration;
import java.util.List;
import org.apache.commons.codec.digest.DigestUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class H5OAuthStore {
    private static final DefaultRedisScript<String> TAKE = new DefaultRedisScript<>(
            "local v=redis.call('GET',KEYS[1]); if v then redis.call('DEL',KEYS[1]); end; return v", String.class);
    private final StringRedisTemplate redis;
    private final String prefix;

    public H5OAuthStore(StringRedisTemplate redis, @Value("${gas.redis.namespace}") String namespace) {
        this.redis = redis;
        this.prefix = namespace + ":h5-oauth:";
    }

    public void save(String purpose, String code, String proof, String value, long ttlMillis) {
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(purpose, code, proof), value, Duration.ofMillis(ttlMillis))))
            throw new IllegalStateException("One-use ticket could not be stored");
    }

    public String consume(String purpose, String code, String proof) {
        if (code == null || !code.matches("[0-9a-f]{32}") || proof == null || !proof.matches("[0-9a-f]{32}")) return null;
        return redis.execute(TAKE, List.of(key(purpose, code, proof)));
    }

    private String key(String purpose, String code, String proof) {
        return prefix + purpose + ":" + DigestUtils.sha256Hex(code + ":" + proof);
    }
}
