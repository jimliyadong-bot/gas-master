package com.gas.framework.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** Select the entire Redis connection after both profile and private config files are loaded. */
public class RedisProfileEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered
{
    private static final Map<String, String> DEFAULTS = Map.of(
            "host", "127.0.0.1", "port", "6379", "database", "0",
            "username", "", "password", "", "ssl.enabled", "false");

    @Override
    public int getOrder()
    {
        return ConfigDataEnvironmentPostProcessor.ORDER + 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application)
    {
        boolean dev = env.matchesProfiles("dev");
        boolean prod = env.matchesProfiles("prod");
        if (dev && prod) return; // DruidConfig already rejects simultaneous dev and prod.
        if (!dev && !prod)
        {
            // Existing installations with only druid and an externally configured data source.
            Map<String, Object> legacy = new LinkedHashMap<>();
            DEFAULTS.forEach((field, fallback) -> legacy.put("spring.data.redis." + field,
                    "${REDIS_" + variableSuffix(field) + ":" + fallback + "}"));
            env.getPropertySources().addLast(new MapPropertySource("gasRedisLegacyDefaults", legacy));
            return;
        }

        String profile = dev ? "dev" : "prod";
        String prefix = "GAS_" + profile.toUpperCase(Locale.ROOT) + "_REDIS_";
        Map<String, Object> connection = new LinkedHashMap<>();
        Map<String, Object> legacyAliases = new LinkedHashMap<>();
        boolean configured = false;
        for (var field : DEFAULTS.entrySet())
        {
            String property = "spring.data.redis." + field.getKey();
            String suffix = variableSuffix(field.getKey());
            String name = prefix + suffix;
            String template = "${" + name + ":" + field.getValue() + "}";
            String yaml = ProfileYaml.rawValue(env, profile, property, template);
            String value = env.getProperty(name);
            // A YAML edit (even an explicit empty password) or a scoped override selects the whole group.
            configured |= value != null || !template.equals(yaml);
            connection.put(property, value != null ? value : env.resolveRequiredPlaceholders(yaml));
            String legacyName = "REDIS_" + suffix;
            if (env.containsProperty(legacyName)) legacyAliases.put(name, "${" + legacyName + "}");
        }
        if (!configured)
        {
            if (!legacyAliases.isEmpty())
                env.getPropertySources().addLast(new MapPropertySource("gasRedisLegacyAliases", legacyAliases));
            return;
        }

        env.getPropertySources().addFirst(new MapPropertySource("gasRedisProfile", connection));
        var settings = Binder.get(env).bind("spring.data.redis", DataRedisProperties.class).get();
        if (settings.getUrl() != null)
        {
            URI url = parseUrl(settings.getUrl());
            if (!matches(url, settings))
                throw new IllegalStateException("spring.data.redis.url 与 " + prefix + "* 配置冲突");
            // Pass an explicit port to Boot for an equivalent URL that omitted the Redis default.
            connection.put("spring.data.redis.url", url.toASCIIString());
        }
    }

    private static String variableSuffix(String field)
    {
        return field.replace('.', '_').toUpperCase(Locale.ROOT);
    }

    /** Parse without exposing a URL (which may contain credentials) in a startup exception. */
    public static URI parseUrl(String value)
    {
        try
        {
            URI uri = new URI(value);
            if (("redis".equals(uri.getScheme()) || "rediss".equals(uri.getScheme())) && uri.getHost() != null)
            {
                if (uri.getPort() >= 0) return uri;
                return new URI(uri.getScheme(), uri.getUserInfo(), uri.getHost(), 6379,
                        uri.getPath(), uri.getQuery(), uri.getFragment());
            }
        }
        catch (URISyntaxException ignored)
        {
            // The parser's exception message contains the raw URL.
        }
        throw new IllegalStateException("spring.data.redis.url 格式无效");
    }

    private static boolean matches(URI url, DataRedisProperties settings)
    {
        String credentials = url.getUserInfo() == null ? "" : url.getUserInfo();
        int separator = credentials.indexOf(':');
        String username = separator < 0 ? "" : credentials.substring(0, separator);
        String password = credentials.substring(separator + 1);
        String path = url.getPath();
        try
        {
            int database = path.isEmpty() || path.equals("/") ? 0 : Integer.parseInt(path.substring(1));
            String host = settings.getHost();
            boolean sameHost = url.getHost().equalsIgnoreCase(host) || url.getHost().equalsIgnoreCase("[" + host + "]");
            return sameHost
                    && url.getPort() == settings.getPort() && database == settings.getDatabase()
                    && username.equals(settings.getUsername()) && password.equals(settings.getPassword())
                    && "rediss".equals(url.getScheme()) == settings.getSsl().isEnabled();
        }
        catch (NumberFormatException ignored)
        {
            throw new IllegalStateException("spring.data.redis.url 的库编号无效");
        }
    }
}
