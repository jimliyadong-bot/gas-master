package com.gas;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;

/**
 * 启动程序
 * 
 * @author ruoyi
 */
@SpringBootApplication(exclude = { DataSourceAutoConfiguration.class })
public class GasApplication
{
    public static void main(String[] args)
    {
        SpringApplication.run(GasApplication.class, args);
        System.out.println("Gas application started.");
    }
}