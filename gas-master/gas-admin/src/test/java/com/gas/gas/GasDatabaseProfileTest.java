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
        try (var master = bindMaster(env))
        {
            assertEquals("jdbc:mysql://db.example/gas", master.getUrl());
            assertEquals("prod_fixture", master.getUsername());
            assertEquals("prod_fixture_value", master.getPassword());
        }
    }

    private DruidDataSource bindMaster(ConfigurableEnvironment env)
    {
        var pool = mock(DruidProperties.class);
        when(pool.dataSource(any())).thenAnswer(invocation -> invocation.getArgument(0));
        var master = (DruidDataSource) new DruidConfig().masterDataSource(pool, env);
        Binder.get(env).bind("spring.datasource.druid.master", Bindable.ofInstance(master));
        return master;
    }

    private String productionYaml() throws Exception
    {
        Files.writeString(localAppData.resolve("application-prod.yml"), """
                spring:
                  datasource:
                    druid:
                      master:
                        url: ${GAS_DB_URL:jdbc:mysql://yaml.example/gas}
                        username: ${GAS_DB_USERNAME:yaml-user}
                        password: ${GAS_DB_PASSWORD:yaml-value}
                """);
        return "spring.config.additional-location=" + localAppData.toUri();
    }

    @Test void prodBindsFromYamlWithoutDeploymentVariables() throws Exception
    {
        try (var master = bindMaster(load("prod", productionYaml())))
        {
            assertEquals("jdbc:mysql://yaml.example/gas", master.getUrl());
            assertEquals("yaml-user", master.getUsername());
            assertEquals("yaml-value", master.getPassword());
        }
    }

    @Test void prodOverridesOnlyTheProvidedField() throws Exception
    {
        try (var master = bindMaster(load("prod", productionYaml(), "GAS_DB_PASSWORD=deployment-value")))
        {
            assertEquals("jdbc:mysql://yaml.example/gas", master.getUrl());
            assertEquals("yaml-user", master.getUsername());
            assertEquals("deployment-value", master.getPassword());
        }
    }

    @ParameterizedTest @ValueSource(strings = {"url", "username", "password"})
    void prodRejectsGenericOverridesConflictingWithYaml(String field) throws Exception
    {
        var env = load("prod", productionYaml(), MASTER + field + "=leftover");
        var error = assertThrows(IllegalStateException.class, () -> new DruidConfig().masterDataSource(null, env));
        assertEquals("生产数据库配置冲突：" + MASTER + field + " 与 application-prod.yml 不一致", error.getMessage());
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

    @Test void productionDefaultsKeepCredentialsAndDocumentationPrivate()
    {
        var env = load("prod");
        assertEquals("", env.getProperty(MASTER + "username"));
        assertEquals("", env.getProperty(MASTER + "password"));
        assertEquals("", env.getProperty("spring.data.redis.password"));
        assertEquals("", env.getProperty("shiro.cookie.cipherKey"));
        assertEquals("", env.getProperty("spring.datasource.druid.statViewServlet.login-password"));
        assertEquals("false", env.getProperty("spring.datasource.druid.statViewServlet.enabled"));
        assertEquals("false", env.getProperty("springdoc.api-docs.enabled"));
        assertEquals("false", env.getProperty("springdoc.swagger-ui.enabled"));
        assertEquals("true", env.getProperty("spring.thymeleaf.cache"));
        assertEquals("true", env.getProperty("csrf.enabled"));
        assertTrue(env.getRequiredProperty("ruoyi.profile").startsWith("/"));
        assertTrue(env.getRequiredProperty("gas.wx.callback-url").startsWith("https://"));
        assertEquals("", load("dev").getProperty(MASTER + "password"));
    }

    @ParameterizedTest @ValueSource(strings = {"gas_dev","gas_rehearsal",""})
    void productionChecksTheActualDatabaseBeforePublishingDataSource(String catalog) throws Exception
    {
        var master = mock(javax.sql.DataSource.class);
        var connection = mock(java.sql.Connection.class);
        var statement = mock(java.sql.Statement.class);
        var rows = mock(java.sql.ResultSet.class);
        when(master.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("select database()")).thenReturn(rows);
        when(rows.next()).thenReturn(true);
        when(rows.getString(1)).thenReturn(catalog);
        var env = load("prod");
        var slaves = new org.springframework.beans.factory.support.DefaultListableBeanFactory()
                .getBeanProvider(javax.sql.DataSource.class);
        var config = new DruidConfig();
        assertThrows(IllegalStateException.class, () -> config.dataSource(master, slaves, env));
        verify(connection).close();
        when(rows.getString(1)).thenReturn("gas_business");
        assertNotNull(config.dataSource(master, slaves, env));
    }
}
