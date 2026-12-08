package com.gas.framework.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;
import com.gas.framework.config.properties.RedisCacheProperties;

@Configuration
@EnableConfigurationProperties(RedisCacheProperties.class)
public class RedisCacheConfig
{
    @Bean
    public RedisShiroCacheManager redisShiroCacheManager(StringRedisTemplate redis,
            RedisCacheProperties properties,
            @Value("${shiro.session.expireTime:30}") long sessionMinutes)
    {
        return new RedisShiroCacheManager(redis, properties.getNamespace(),
                sessionMinutes < 0 ? -1 : Math.multiplyExact(sessionMinutes, 60_000),
                properties.getDefaultTtl(), properties.getAuthorizationTtl(), properties.getLoginTtl());
    }
}
