package com.gas.gas;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.mock.env.MockEnvironment;
import com.gas.framework.config.DruidConfig;
import com.gas.framework.config.properties.DruidProperties;
import com.alibaba.druid.pool.DruidDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GasDatabaseProfileTest
{
    @TempDir Path localAppData;
    private static final String MASTER = "spring.datasource.druid.master.";

    private ConfigurableEnvironment load(String profiles, String... settings)
    {
        var env = new MockEnvironment().withProperty("spring.profiles.active", profiles)
                .withProperty("spring.config.location", "classpath:/")
                .withProperty("LOCALAPPDATA", localAppData.toString());
        for (String setting : settings)
        {
            String[] pair = setting.split("=", 2);
            env.setProperty(pair[0], pair[1]);
        }
        try (var context = new GenericApplicationContext())
        {
            context.setEnvironment(env);
            new ConfigDataApplicationContextInitializer().initialize(context);
            return env;
        }
    }

    private void writeDevFile() throws Exception
    {
        Path config = localAppData.resolve("gas/local-backend/local.private.properties");
        Files.createDirectories(config.getParent());
        Files.writeString(config, "GAS_DEV_DB_USERNAME=dev_fixture\nGAS_DEV_DB_PASSWORD=dev_fixture_value\n");
    }

    @Test void devLoadsCommonPoolAndPrivateCredentials() throws Exception
    {
        writeDevFile();
        var env = load("dev", "GAS_DB_URL=jdbc:mysql://example.invalid/production");
        assertTrue(env.matchesProfiles("dev & druid"));
        assertEquals("20", env.getProperty("spring.datasource.druid.maxActive"));
        assertTrue(env.getRequiredProperty(MASTER + "url").startsWith("jdbc:mysql://127.0.0.1:3306/gas_dev?"));
        assertEquals("dev_fixture", env.getProperty(MASTER + "username"));
        assertEquals("dev_fixture_value", env.getProperty(MASTER + "password"));
    }

    @Test void prodLoadsDeploymentSettingsAndIgnoresDevFile() throws Exception
    {
        writeDevFile();
        var env = load("prod", "GAS_DB_URL=jdbc:mysql://db.example/gas", "GAS_DB_USERNAME=prod_fixture",
                "GAS_DB_PASSWORD=prod_fixture_value");
        assertTrue(env.matchesProfiles("prod & druid"));
        assertNull(env.getProperty("GAS_DEV_DB_PASSWORD"));
        assertEquals("gas:prod:cache:v2", env.getProperty("gas.redis.namespace"));
        var pool = mock(DruidProperties.class);
        when(pool.dataSource(any())).thenAnswer(invocation -> invocation.getArgument(0));
        try (var master = (DruidDataSource) new DruidConfig().masterDataSource(pool, env))
        {
            Binder.get(env).bind("spring.datasource.druid.master", Bindable.ofInstance(master));
            assertEquals("jdbc:mysql://db.example/gas", master.getUrl());
            assertEquals("prod_fixture", master.getUsername());
            assertEquals("prod_fixture_value", master.getPassword());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"url", "username", "password"})
    void genericSettingsCannotSubstituteForMissingProductionCredentials(String field)
    {
        String missing = "GAS_DB_" + field.toUpperCase(Locale.ROOT);
        var env = load("prod", "GAS_DB_URL=jdbc:mysql://db.example/gas", "GAS_DB_USERNAME=fixture",
                "GAS_DB_PASSWORD=fixture_value", missing + "=", MASTER + field + "=leftover");
        var error = assertThrows(IllegalStateException.class, () -> new DruidConfig().masterDataSource(null, env));
        assertEquals("缺少数据库配置 " + missing, error.getMessage());
    }

    @ParameterizedTest @ValueSource(strings = {"url", "username", "password"})
    void conflictingExternalSettingsStopProductionStartupWithoutPrintingValues(String field)
    {
        var env = load("prod", "GAS_DB_URL=jdbc:mysql://db.example/gas", "GAS_DB_USERNAME=fixture",
                "GAS_DB_PASSWORD=fixture_value", MASTER + field + "=leftover");
        var error = assertThrows(IllegalStateException.class, () -> new DruidConfig().masterDataSource(null, env));
        assertEquals("生产数据库配置冲突：" + MASTER + field + " 与 GAS_DB_" + field.toUpperCase(Locale.ROOT)
                + " 不一致", error.getMessage());
    }

    @Test void legacyExternalDataSourceMustBeFullySpecified()
    {
        var env = load("druid", MASTER + "url=jdbc:mysql://db.example/legacy", MASTER + "username=fixture");
        var error = assertThrows(IllegalStateException.class, () -> new DruidConfig().masterDataSource(null, env));
        assertEquals("缺少数据库配置 " + MASTER + "password", error.getMessage());
    }

    @Test void rejectsMixedDeploymentProfiles()
    {
        var env = load("dev,prod");
        var error = assertThrows(IllegalStateException.class, () -> new DruidConfig().masterDataSource(null, env));
        assertTrue(error.getMessage().contains("不能同时启用"));
    }
}
