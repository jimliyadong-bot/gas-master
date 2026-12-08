package com.gas;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.core.env.Environment;

/**
 * 启动程序
 * 
 * @author ruoyi
 */
@SpringBootApplication(exclude = { DataSourceAutoConfiguration.class })
public class GasApplication
{
    private static final Logger log = LoggerFactory.getLogger(GasApplication.class);

    public static void main(String[] args)
    {
        Environment env = SpringApplication.run(GasApplication.class, args).getEnvironment();
        String port = env.getProperty("local.server.port", env.getProperty("server.port", "8080"));
        String contextPath = env.getProperty("server.servlet.context-path", "");
        if ("/".equals(contextPath))
        {
            contextPath = "";
        }
        String protocol = env.getProperty("server.ssl.enabled", Boolean.class, false) ? "https" : "http";
        log.info("Gas 启动成功，本地访问地址：{}://localhost:{}{}", protocol, port, contextPath);
    }
}
