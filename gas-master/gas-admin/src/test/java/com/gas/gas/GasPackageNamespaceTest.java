package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.RuoYiApplication;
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
        assertEquals("com.gas", RuoYiApplication.class.getPackageName());
        assertArrayEquals(new String[] { "com.gas.**.mapper" },
                ApplicationConfig.class.getAnnotation(MapperScan.class).value());
        var config = yaml("application.yml");
        assertEquals("com.gas.**.domain", config.getProperty("mybatis.typeAliasesPackage"));
        assertEquals("com.gas.web.controller.tool", config.getProperty("springdoc.group-configs[0].packages-to-scan"));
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
