package com.gas.gas.sms;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SmsProperties.class)
public class SmsSenderConfiguration {
    @Bean public ISmsSender smsSender(SmsProperties properties) {
        String mode = properties.getMode();
        if ("AUTO".equals(mode)) mode = "DISABLED";
        if ("DISABLED".equals(mode)) return (phone, template, parameters, biz) -> SmsSendResult.unavailable("H5_BIND_PHONE");
        if ("ALIYUN".equals(mode)) {
            properties.validateAliyun();
            return new AliyunVerificationSmsSender(properties, AliyunSmsTransport.create(properties));
        }
        throw new IllegalStateException("gas.sms.mode must be AUTO, DISABLED or ALIYUN; value omitted");
    }
}
