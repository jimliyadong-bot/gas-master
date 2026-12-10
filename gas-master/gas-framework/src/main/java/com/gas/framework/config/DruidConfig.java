package com.gas.framework.config;

import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;
import com.alibaba.druid.pool.DruidDataSource;
import com.alibaba.druid.spring.boot4.autoconfigure.DruidDataSourceBuilder;
import com.alibaba.druid.spring.boot4.autoconfigure.properties.DruidStatProperties;
import com.alibaba.druid.util.Utils;
import com.gas.common.enums.DataSourceType;
import com.gas.framework.config.properties.DruidProperties;
import com.gas.framework.datasource.DynamicDataSource;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;

/**
 * druid 配置多数据源
 * 
 * @author ruoyi
 */
@Configuration
public class DruidConfig
{
    @Bean
    @ConfigurationProperties("spring.datasource.druid.master")
    public DataSource masterDataSource(DruidProperties druidProperties, Environment environment)
    {
        validateMasterSettings(environment);
        DruidDataSource dataSource = DruidDataSourceBuilder.create().build();
        return druidProperties.dataSource(dataSource);
    }

    private static void validateMasterSettings(Environment environment)
    {
        boolean dev = environment.matchesProfiles("dev");
        boolean prod = environment.matchesProfiles("prod");
        String prefix = "spring.datasource.druid.master.";
        if (dev && prod)
        {
            throw new IllegalStateException("数据库环境 dev 和 prod 不能同时启用");
        }
        if (!dev && !prod && !StringUtils.hasText(environment.getProperty(prefix + "url")))
        {
            throw new IllegalStateException("请选择数据库环境：SPRING_PROFILES_ACTIVE=dev 或 prod");
        }
        for (String field : new String[] { "url", "username", "password" })
        {
            String property = prefix + field;
            String value = environment.getProperty(property);
            String suffix = field.toUpperCase(Locale.ROOT);
            if (prod)
            {
                String variable = "GAS_DB_" + suffix;
                String expected = environment.getProperty(variable);
                String source = variable;
                if (expected == null)
                {
                    String yaml = ProfileYaml.rawValue(environment, "prod", property, null);
                    expected = yaml == null ? null : environment.resolveRequiredPlaceholders(yaml);
                    source = "application-prod.yml";
                }
                if (!StringUtils.hasText(expected))
                {
                    String missing = source.equals(variable) ? variable : property + "（application-prod.yml 或 " + variable + "）";
                    throw new IllegalStateException("缺少数据库配置 " + missing);
                }
                if (!expected.equals(value))
                {
                    throw new IllegalStateException("生产数据库配置冲突：" + property + " 与 " + source + " 不一致");
                }
            }
            else if (!StringUtils.hasText(value))
            {
                throw new IllegalStateException("缺少数据库配置 " + (dev ? "GAS_DEV_DB_" + suffix : property));
            }
        }
    }

    @Bean
    @ConfigurationProperties("spring.datasource.druid.slave")
    @ConditionalOnProperty(prefix = "spring.datasource.druid.slave", name = "enabled", havingValue = "true")
    public DataSource slaveDataSource(DruidProperties druidProperties)
    {
        DruidDataSource dataSource = DruidDataSourceBuilder.create().build();
        return druidProperties.dataSource(dataSource);
    }

    @Bean(name = "dynamicDataSource")
    @Primary
    public DynamicDataSource dataSource(@Qualifier("masterDataSource") DataSource master,
            @Qualifier("slaveDataSource") ObjectProvider<DataSource> slaveProvider, Environment environment) throws SQLException
    {
        DataSource slave = slaveProvider.getIfAvailable();
        if (environment.matchesProfiles("prod"))
        {
            requireBusinessCatalog(master);
            if (slave != null) requireBusinessCatalog(slave);
        }
        Map<Object, Object> dataSources = new HashMap<>();
        dataSources.put(DataSourceType.MASTER.name(), master);
        if (slave != null) dataSources.put(DataSourceType.SLAVE.name(), slave);
        return new DynamicDataSource(master, dataSources);
    }

    private static void requireBusinessCatalog(DataSource source) throws SQLException
    {
        try (var connection = source.getConnection();
                var statement = connection.createStatement();
                var rows = statement.executeQuery("select database()"))
        {
            String catalog = rows.next() ? rows.getString(1) : null;
            if (!StringUtils.hasText(catalog) || "gas_dev".equalsIgnoreCase(catalog) || "gas_rehearsal".equalsIgnoreCase(catalog))
            {
                throw new IllegalStateException("生产环境必须连接正式业务库，请检查数据库配置");
            }
        }
    }

    /**
     * 去除监控页面底部的广告
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.druid.statViewServlet.enabled", havingValue = "true")
    public FilterRegistrationBean removeDruidFilterRegistrationBean(DruidStatProperties properties)
    {
        // 获取web监控页面的参数
        DruidStatProperties.StatViewServlet config = properties.getStatViewServlet();
        if (!StringUtils.hasText(config.getLoginUsername()) || !StringUtils.hasText(config.getLoginPassword()))
        {
            throw new IllegalStateException("启用 Druid 监控时必须配置独立的监控账号和密码");
        }
        // 提取common.js的配置路径
        String pattern = config.getUrlPattern() != null ? config.getUrlPattern() : "/druid/*";
        String commonJsPattern = pattern.replaceAll("\\*", "js/common.js");
        final String filePath = "support/http/resources/js/common.js";
        // 创建filter进行过滤
        Filter filter = new Filter()
        {
            @Override
            public void init(jakarta.servlet.FilterConfig filterConfig) throws ServletException
            {
            }

            @Override
            public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                    throws IOException, ServletException
            {
                chain.doFilter(request, response);
                // 重置缓冲区，响应头不会被重置
                response.resetBuffer();
                // 获取common.js
                String text = Utils.readFromResource(filePath);
                // 正则替换banner, 除去底部的广告信息
                text = text.replaceAll("<a.*?banner\"></a><br/>", "");
                text = text.replaceAll("powered.*?shrek.wang</a>", "");
                response.getWriter().write(text);
            }

            @Override
            public void destroy()
            {
            }
        };
        FilterRegistrationBean registrationBean = new FilterRegistrationBean();
        registrationBean.setFilter(filter);
        registrationBean.addUrlPatterns(commonJsPattern);
        return registrationBean;
    }
}
