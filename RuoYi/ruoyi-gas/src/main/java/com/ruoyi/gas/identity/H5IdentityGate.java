package com.ruoyi.gas.identity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static com.ruoyi.gas.identity.H5Identity.require;

/** Fail closed before touching missing tables. U5 activates only after U3 business compatibility. */
@Component
public class H5IdentityGate {
    private final H5IdentityRepository repository;
    private final boolean enabled;
    public H5IdentityGate(H5IdentityRepository repository,@Value("${gas.h5.identity-v1.enabled:false}") boolean enabled) {
        this.repository=repository;this.enabled=enabled;
    }
    public void active() {
        require(enabled,"H5用户管理尚未完成切换，请等待身份改造部署");
        require(repository.activeMigration(),"H5身份切换未激活，禁止使用新身份服务");
    }
}
