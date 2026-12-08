package com.gas.framework.config.properties;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gas.redis")
public class RedisCacheProperties
{
    private String namespace = "gas:cache:v2";
    private Duration defaultTtl = Duration.ofHours(1);
    private Duration authorizationTtl = Duration.ofMinutes(10);
    private Duration loginTtl = Duration.ofMinutes(10);

    public String getNamespace() { return namespace; }
    public void setNamespace(String namespace) { this.namespace = namespace; }
    public Duration getDefaultTtl() { return defaultTtl; }
    public void setDefaultTtl(Duration defaultTtl) { this.defaultTtl = defaultTtl; }
    public Duration getAuthorizationTtl() { return authorizationTtl; }
    public void setAuthorizationTtl(Duration authorizationTtl) { this.authorizationTtl = authorizationTtl; }
    public Duration getLoginTtl() { return loginTtl; }
    public void setLoginTtl(Duration loginTtl) { this.loginTtl = loginTtl; }
}
