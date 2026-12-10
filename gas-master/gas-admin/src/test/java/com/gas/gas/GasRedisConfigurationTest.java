package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import org.apache.shiro.cache.CacheManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.mock.env.MockEnvironment;
import com.gas.common.core.cache.NamedCacheManager;
import com.gas.common.core.cache.SessionRegistry;
import com.gas.framework.config.RedisCacheConfig;
import com.gas.framework.config.RedisProfileEnvironmentPostProcessor;
import com.gas.framework.config.properties.RedisCacheProperties;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;

class GasRedisConfigurationTest
{
    @TempDir Path localAppData;

    @BeforeEach void writeNeutralRedisProfiles() throws IOException
    {
        Path profiles = Files.createDirectories(localAppData.resolve("redis-defaults"));
        for (String profile : new String[] {"dev", "prod"})
        {
            String prefix = "GAS_" + profile.toUpperCase(Locale.ROOT) + "_REDIS_";
            Files.writeString(profiles.resolve("application-" + profile + ".yml"), """
                    spring.data.redis:
                      host: ${%1$sHOST:127.0.0.1}
                      port: ${%1$sPORT:6379}
                      database: ${%1$sDATABASE:0}
                      username: ${%1$sUSERNAME:}
                      password: ${%1$sPASSWORD:}
                      ssl.enabled: ${%1$sSSL_ENABLED:false}
                    """.formatted(prefix));
        }
    }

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

    private MockEnvironment profile(String name)
    {
        return new MockEnvironment().withProperty("spring.profiles.active", name)
                .withProperty("spring.config.location", "classpath:/," + localAppData.resolve("redis-defaults").toUri())
                .withProperty("LOCALAPPDATA", localAppData.toString());
    }

    private DataRedisProperties bindRedis(MockEnvironment env)
    {
        ConfigDataEnvironmentPostProcessor.applyTo(env);
        new RedisProfileEnvironmentPostProcessor().postProcessEnvironment(env, null);
        return Binder.get(env).bind("spring.data.redis", DataRedisProperties.class).get();
    }

    private MockEnvironment editedYaml(String profile, String yaml) throws Exception
    {
        Path directory = Files.createDirectories(localAppData.resolve("profiles"));
        Files.writeString(directory.resolve("application-" + profile + ".yml"), yaml);
        return profile(profile).withProperty("spring.config.additional-location", directory.toUri().toString());
    }

    @ParameterizedTest @ValueSource(strings = {"dev", "prod"})
    void readsEditableProfileYamlAndOverridesOnlyTheNamedField(String name) throws Exception
    {
        var env = editedYaml(name, """
                spring:
                  data:
                    redis:
                      host: %s.example
                      port: 6384
                      database: 4
                      username: yaml-user
                      password: file-value
                      ssl:
                        enabled: true
                """.formatted(name));
        env.setProperty("REDIS_HOST", "obsolete.example");
        env.setProperty("REDIS_PASSWORD", "obsolete-value");
        var file = bindRedis(env);
        assertEquals(name + ".example", file.getHost());
        assertEquals(6384, file.getPort());
        assertEquals(4, file.getDatabase());
        assertEquals("yaml-user", file.getUsername());
        assertEquals("file-value", file.getPassword());
        assertTrue(file.getSsl().isEnabled());

        var override = profile(name).withProperty("spring.config.additional-location",
                localAppData.resolve("profiles").toUri().toString());
        override.setProperty("GAS_" + name.toUpperCase(Locale.ROOT) + "_REDIS_PASSWORD", "override-value");
        var redis = bindRedis(override);
        assertEquals(name + ".example", redis.getHost());
        assertEquals(6384, redis.getPort());
        assertEquals("override-value", redis.getPassword());
    }

    @Test void yamlHostAloneIgnoresSharedPasswordAndDetectsConflictingUrl() throws Exception
    {
        var env = editedYaml("prod", """
                spring:
                  data:
                    redis:
                      host: "${GAS_PROD_REDIS_HOST:yaml.example}"
                """);
        env.setProperty("REDIS_PASSWORD", "obsolete-value");
        var redis = bindRedis(env);
        assertEquals("yaml.example", redis.getHost());
        assertEquals("", redis.getPassword());

        var conflict = profile("prod").withProperty("spring.config.additional-location",
                localAppData.resolve("profiles").toUri().toString());
        conflict.setProperty("spring.data.redis.url", "redis://other.example:6379/0");
        assertThrows(IllegalStateException.class, () -> bindRedis(conflict));
    }

    @Test void explicitLoopbackInProfileYamlTakesPrecedenceOverLegacyHost() throws Exception
    {
        var env = editedYaml("prod", "spring:\n  data:\n    redis:\n      host: 127.0.0.1\n");
        env.setProperty("REDIS_HOST", "obsolete.example");
        env.setProperty("REDIS_PASSWORD", "obsolete-value");
        var redis = bindRedis(env);
        assertEquals("127.0.0.1", redis.getHost());
        assertEquals("", redis.getPassword());
    }

    @ParameterizedTest @ValueSource(strings = {"dev", "prod"})
    void activeProfileSelectsItsOwnRedisSettings(String name)
    {
        var env = profile(name);
        env.setProperty("REDIS_HOST", "legacy.example");
        env.setProperty("REDIS_PASSWORD", "legacy-value");
        for (String target : new String[] { "dev", "prod" })
        {
            String prefix = "GAS_" + target.toUpperCase(Locale.ROOT) + "_REDIS_";
            boolean prod = target.equals("prod");
            env.setProperty(prefix + "HOST", target + ".example");
            env.setProperty(prefix + "PORT", prod ? "6381" : "6380");
            env.setProperty(prefix + "DATABASE", prod ? "2" : "1");
            env.setProperty(prefix + "USERNAME", target);
            env.setProperty(prefix + "PASSWORD", target + "-value");
            env.setProperty(prefix + "SSL_ENABLED", String.valueOf(prod));
        }
        var redis = bindRedis(env);
        boolean prod = name.equals("prod");
        assertEquals(name + ".example", redis.getHost());
        assertEquals(prod ? 6381 : 6380, redis.getPort());
        assertEquals(prod ? 2 : 1, redis.getDatabase());
        assertEquals(name, redis.getUsername());
        assertEquals(name + "-value", redis.getPassword());
        assertEquals(prod, redis.getSsl().isEnabled());
        assertEquals(prod ? "gas:prod:cache:v2" : "gas:cache:v2", env.getProperty("gas.redis.namespace"));
    }

    @ParameterizedTest @ValueSource(strings = {"dev", "prod", "druid"})
    void legacySettingsRemainUsable(String name)
    {
        var env = profile(name).withProperty("REDIS_HOST", "existing.example")
                .withProperty("REDIS_PORT", "6382").withProperty("REDIS_DATABASE", "3")
                .withProperty("REDIS_USERNAME", "existing").withProperty("REDIS_PASSWORD", "existing-value")
                .withProperty("REDIS_SSL_ENABLED", "true").withProperty("GAS_REDIS_NAMESPACE", "gas:existing");
        var redis = bindRedis(env);
        assertEquals("existing.example", redis.getHost());
        assertEquals(6382, redis.getPort());
        assertEquals(3, redis.getDatabase());
        assertEquals("existing", redis.getUsername());
        assertEquals("existing-value", redis.getPassword());
        assertTrue(redis.getSsl().isEnabled());
        assertEquals("gas:existing", env.getProperty("gas.redis.namespace"));
    }

    @ParameterizedTest @ValueSource(strings = {"dev", "prod"})
    void settingsFromOnlyTheOtherProfileLeaveLocalDefaultsInPlace(String name)
    {
        String other = name.equals("dev") ? "GAS_PROD_REDIS_" : "GAS_DEV_REDIS_";
        var env = profile(name).withProperty(other + "HOST", "other.example")
                .withProperty(other + "PASSWORD", "other-value");
        var redis = bindRedis(env);
        assertEquals("127.0.0.1", redis.getHost());
        assertEquals(6379, redis.getPort());
        assertEquals(0, redis.getDatabase());
        assertEquals("", redis.getUsername());
        assertEquals("", redis.getPassword());
        assertFalse(redis.getSsl().isEnabled());
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(DataRedisAutoConfiguration.class)
    static class RedisOnly {}

    @ParameterizedTest @ValueSource(strings = {"dev", "prod"})
    void privateFileSelectsOneWholeGroupInTheActualConnectionFactory(String name) throws Exception
    {
        Path file = name.equals("dev") ? localAppData.resolve("gas/local-backend/local.private.properties")
                : localAppData.resolve("prod.private.properties");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "GAS_" + name.toUpperCase(Locale.ROOT) + "_REDIS_HOST=" + name + ".example\n");
        var env = profile(name).withProperty("REDIS_DATABASE", "9").withProperty("REDIS_PORT", "6399")
                .withProperty("REDIS_USERNAME", "legacy").withProperty("REDIS_PASSWORD", "old-value")
                .withProperty("REDIS_SSL_ENABLED", "true");
        if (name.equals("prod")) env.setProperty("spring.config.additional-location", file.toUri().toString());

        SpringApplication app = new SpringApplication(RedisOnly.class);
        app.setEnvironment(env);
        app.setWebApplicationType(WebApplicationType.NONE);
        app.setRegisterShutdownHook(false);
        try (var ctx = app.run())
        {
            var factory = ctx.getBean(LettuceConnectionFactory.class);
            var endpoint = factory.getStandaloneConfiguration();
            assertEquals(name + ".example", endpoint.getHostName());
            assertEquals(6379, endpoint.getPort());
            assertEquals(0, endpoint.getDatabase());
            assertTrue(endpoint.getUsername() == null || endpoint.getUsername().isEmpty());
            assertFalse(endpoint.getPassword().isPresent());
            assertFalse(factory.getClientConfiguration().isUseSsl());
        }
    }

    @Test void explicitEmptyPasswordSelectsTheScopedGroup()
    {
        var redis = bindRedis(profile("dev").withProperty("GAS_DEV_REDIS_PASSWORD", "")
                .withProperty("REDIS_HOST", "legacy.example").withProperty("REDIS_PASSWORD", "old-value"));
        assertEquals("127.0.0.1", redis.getHost());
        assertEquals("", redis.getPassword());
    }

    private MockEnvironment scopedWithUrl(String url)
    {
        return profile("prod").withProperty("GAS_PROD_REDIS_HOST", "prod.example")
                .withProperty("GAS_PROD_REDIS_USERNAME", "acl").withProperty("GAS_PROD_REDIS_DATABASE", "3")
                .withProperty("GAS_PROD_REDIS_PASSWORD", "test:p@ss").withProperty("GAS_PROD_REDIS_SSL_ENABLED", "true")
                .withProperty("spring.data.redis.url", url);
    }

    @ParameterizedTest
    @ValueSource(strings = {"rediss://acl:test%3Ap%40ss@other.example/3", "rediss://acl:test%3Ap%40ss@prod.example:6380/3",
            "rediss://acl:test%3Ap%40ss@prod.example/4", "rediss://other:test%3Ap%40ss@prod.example/3",
            "rediss://acl:other@prod.example/3", "redis://acl:test%3Ap%40ss@prod.example/3"})
    void conflictingUrlFailsBeforeRedisCanConnect(String url)
    {
        var error = assertThrows(IllegalStateException.class, () -> bindRedis(scopedWithUrl(url)));
        assertEquals("spring.data.redis.url 与 GAS_PROD_REDIS_* 配置冲突", error.getMessage());
        assertNull(error.getCause());
    }

    @Test void matchingUrlAndUrlOnlyConfigurationsStillWork()
    {
        var matching = bindRedis(scopedWithUrl("rediss://acl:test%3Ap%40ss@prod.example/3"));
        assertEquals(6379, java.net.URI.create(matching.getUrl()).getPort());
        String legacy = "redis://legacy.example:6380/2";
        assertEquals(legacy, bindRedis(profile("dev").withProperty("spring.data.redis.url", legacy)).getUrl());
    }

    @Test void equivalentIpv6HostAndUrlAreAccepted()
    {
        var redis = bindRedis(profile("dev").withProperty("GAS_DEV_REDIS_HOST", "::1")
                .withProperty("spring.data.redis.url", "redis://[::1]:6379/0"));
        assertEquals("::1", redis.getHost());
    }
}
