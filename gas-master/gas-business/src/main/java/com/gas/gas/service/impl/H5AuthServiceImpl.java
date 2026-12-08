package com.gas.gas.service.impl;

import java.util.Map;
import org.springframework.stereotype.Service;
import com.gas.common.core.domain.entity.SysUser;
import com.gas.common.exception.ServiceException;
import com.gas.gas.h5.H5User;
import com.gas.gas.identity.H5IdentitySessions;
import com.gas.gas.service.IH5AuthService;

/** Unified H5 account. No backend password/role/department fallback. */
@Service
public class H5AuthServiceImpl implements IH5AuthService {
    private final H5IdentitySessions identities;
    public H5AuthServiceImpl(H5IdentitySessions identities){this.identities=identities;}
    public H5User loginByCode(String code){return H5User.identity(identities.loginByCode(code));}
    @Deprecated public H5User staffBind(H5User current,SysUser ignored){throw new ServiceException("后台账号密码绑定已停用，请验证手机号后联系后台分配工作身份");}
    public H5User bindPhone(H5User user,String phone){return H5User.identity(identities.bindPhone(user,phone));}
    public Map<String,Object> me(H5User user){return identities.profile(user);}
}
