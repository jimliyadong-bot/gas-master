package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.Map;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.GasApplication;
import com.gas.GasServletInitializer;
import com.gas.common.config.GasConfig;
import com.gas.framework.config.ApplicationConfig;
import com.gas.framework.config.MyBatisConfig;

/** Package migration checks using production resources, without opening a database connection. */
class GasPackageNamespaceTest {
    private Properties yaml(String name) {
        var factory = new YamlPropertiesFactoryBean();
        factory.setResources(new ClassPathResource(name));
        return factory.getObject();
    }

    @Test void bootstrapAndMapperScanShareTheNewPackageRoot() {
        assertEquals("com.gas", GasApplication.class.getPackageName());
        assertArrayEquals(new String[] { "com.gas.**.mapper" },
                ApplicationConfig.class.getAnnotation(MapperScan.class).value());
        var config = yaml("application.yml");
        assertEquals("com.gas.**.domain", config.getProperty("mybatis.typeAliasesPackage"));
        assertEquals("com.gas.web.controller.gas,com.gas.web.controller.h5", config.getProperty("springdoc.group-configs[0].packages-to-scan"));
    }

    @Test void servletDeploymentUsesTheRenamedApplication() {
        var builder = new SpringApplicationBuilder();
        var configured = ReflectionTestUtils.invokeMethod(new GasServletInitializer(), "configure", builder);
        assertSame(builder, configured);
        assertTrue(builder.build().getAllSources().contains(GasApplication.class));
    }

    @Test void renamedConfigurationStillBindsExistingExternalSettings() {
        var config = new GasConfig();
        String previousProfile = GasConfig.getProfile();
        String previousName = GasConfig.getName();
        try {
            var properties = new MapConfigurationPropertySource(Map.of(
                    "ruoyi.profile", "owned-config-probe",
                    "ruoyi.name", "Gas configuration probe"));
            String prefix = GasConfig.class.getAnnotation(ConfigurationProperties.class).prefix();
            assertTrue(new Binder(properties).bind(prefix, Bindable.ofInstance(config)).isBound());
            assertEquals("owned-config-probe", GasConfig.getProfile());
            assertEquals("owned-config-probe/upload", GasConfig.getUploadPath());
            assertEquals("Gas configuration probe", GasConfig.getName());
        } finally {
            config.setProfile(previousProfile);
            config.setName(previousName);
        }
    }

    @Test void allMapperXmlNamespacesAndCrossReferencesResolveWithoutDatabase() throws Exception {
        var properties = yaml("application.yml");
        var environment = new MockEnvironment();
        for (String key : properties.stringPropertyNames()) {
            environment.setProperty(key, properties.getProperty(key));
        }
        var dataSource = mock(DataSource.class);
        var production = new MyBatisConfig();
        ReflectionTestUtils.setField(production, "env", environment);
        var configuration = production.sqlSessionFactory(dataSource).getConfiguration();
        var resources = new PathMatchingResourcePatternResolver()
                .getResources(properties.getProperty("mybatis.mapperLocations"));
        assertTrue(resources.length > 20, "must cover system, generator, scheduler and business mappers");
        var namespacePattern = Pattern.compile("<mapper\\s+namespace=\"([^\"]+)\"");
        for (var resource : resources) {
            var matcher = namespacePattern.matcher(resource.getContentAsString(StandardCharsets.UTF_8));
            assertTrue(matcher.find(), resource.getDescription());
            String namespace = matcher.group(1);
            assertTrue(namespace.startsWith("com.gas."), namespace);
            assertTrue(configuration.hasMapper(Class.forName(namespace)), namespace);
        }
        // Forces MyBatis to resolve pending result maps, statement includes and namespace links.
        var statements = configuration.getMappedStatementNames();
        assertTrue(statements.contains("com.gas.system.mapper.SysUserMapper.selectUserById"));
        assertTrue(statements.contains("com.gas.gas.mapper.GasStaffWorkspaceMapper.ownShift"));
        verify(dataSource, never()).getConnection();
        verify(dataSource, never()).getConnection(anyString(), anyString());
    }

    @Test void generatorDefaultsAndFrameworkImportsRemainLoadable() throws Exception {
        assertEquals("com.gas.system", yaml("generator.yml").getProperty("gen.packageName"));
        var templates = new PathMatchingResourcePatternResolver().getResources("classpath*:vm/java/*.vm");
        assertTrue(templates.length > 0);
        var imports = Pattern.compile("import (com\\.gas\\.[\\w.]+);");
        int checked = 0;
        for (var template : templates) {
            var matcher = imports.matcher(template.getContentAsString(StandardCharsets.UTF_8));
            while (matcher.find()) {
                assertNotNull(Class.forName(matcher.group(1)));
                checked++;
            }
        }
        assertTrue(checked > 0, "must validate concrete imports emitted by generator templates");
    }
}
