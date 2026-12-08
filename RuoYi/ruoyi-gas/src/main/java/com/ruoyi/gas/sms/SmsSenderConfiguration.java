package com.ruoyi.gas.sms;

import java.util.Arrays;
import java.util.Locale;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SmsProperties.class)
public class SmsSenderConfiguration {
    @Bean public ISmsSender smsSender(SmsProperties properties, Environment environment) {
        boolean mock = environment.getProperty("gas.h5.mock-mode", Boolean.class, false);
        boolean prod = Arrays.stream(environment.getActiveProfiles()).anyMatch(p -> p.toLowerCase(Locale.ROOT).contains("prod"));
        if (mock && prod) throw new IllegalStateException("Production profile forbids H5/SMS Mock");
        String mode = properties.getMode();
        if ("AUTO".equals(mode)) mode = mock ? "MOCK" : "DISABLED";
        if ("MOCK".equals(mode)) {
            if (!mock || prod) throw new IllegalStateException("SMS MOCK requires local H5 mock-mode");
            return new LoggingSmsSender();
        }
        if ("DISABLED".equals(mode)) return (phone, template, parameters, biz) -> SmsSendResult.unavailable("H5_BIND_PHONE");
        if ("ALIYUN".equals(mode)) {
            if (mock) throw new IllegalStateException("Real SMS cannot run with H5 mock-mode");
            properties.validateAliyun();
            return new AliyunVerificationSmsSender(properties, AliyunSmsTransport.create(properties));
        }
        throw new IllegalStateException("gas.sms.mode must be AUTO, DISABLED, MOCK or ALIYUN; value omitted");
    }
}
