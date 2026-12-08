package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import org.apache.shiro.cache.CacheManager;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import com.gas.common.core.cache.NamedCacheManager;
import com.gas.common.core.cache.SessionRegistry;
import com.gas.framework.config.RedisCacheConfig;
import com.gas.framework.config.properties.RedisCacheProperties;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;

class GasRedisConfigurationTest
{
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
            .withUserConfiguration(RedisCacheConfig.class)
            .withPropertyValues("spring.data.redis.host=127.0.0.1", "spring.data.redis.port=6379",
                    "gas.redis.namespace=gas:test:configuration", "gas.redis.default-ttl=1h",
                    "gas.redis.authorization-ttl=10m", "gas.redis.login-ttl=10m");

    @Test void bootWiresOneSharedShiroManagerAndBindsDurationsWithoutConnecting()
    {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(1, context.getBeansOfType(CacheManager.class).size());
            var manager = context.getBean(RedisShiroCacheManager.class);
            assertSame(manager, context.getBean(NamedCacheManager.class));
            assertSame(manager, context.getBean(SessionRegistry.class));
            assertEquals(Duration.ofMinutes(10), context.getBean(RedisCacheProperties.class).getLoginTtl());
        });
    }

    @Test void invalidNamespaceFailsConfiguration()
    {
        runner.withPropertyValues("gas.redis.namespace=gas:*").run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Test void nonpositiveCacheTtlFailsConfiguration()
    {
        runner.withPropertyValues("gas.redis.login-ttl=0s").run(context -> assertNotNull(context.getStartupFailure()));
    }
}
