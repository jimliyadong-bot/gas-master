package com.gas.framework.shiro.service;

import java.util.concurrent.atomic.AtomicInteger;
import org.apache.shiro.cache.Cache;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.gas.common.constant.Constants;
import com.gas.common.constant.ShiroConstants;
import com.gas.common.core.domain.entity.SysUser;
import com.gas.common.exception.user.UserPasswordNotMatchException;
import com.gas.common.exception.user.UserPasswordRetryLimitExceedException;
import com.gas.common.utils.MessageUtils;
import com.gas.common.utils.security.Md5Utils;
import com.gas.framework.manager.AsyncManager;
import com.gas.framework.manager.factory.AsyncFactory;
import jakarta.annotation.PostConstruct;

/**
 * 登录密码方法
 * 
 * @author ruoyi
 */
@Component
public class SysPasswordService
{
    @Autowired
    private RedisShiroCacheManager cacheManager;

    private Cache<String, AtomicInteger> loginRecordCache;

    @Value(value = "${user.password.maxRetryCount}")
    private String maxRetryCount;

    @PostConstruct
    public void init()
    {
        loginRecordCache = cacheManager.getCache(ShiroConstants.LOGIN_RECORD_CACHE);
    }

    public void validate(SysUser user, String password)
    {
        String loginName = user.getLoginName();

        long retryCount = cacheManager.incrementLoginAttempts(loginName);
        if (retryCount > Integer.parseInt(maxRetryCount))
        {
            recordLoginFailure(loginName, "user.password.retry.limit.exceed", maxRetryCount);
            throw new UserPasswordRetryLimitExceedException(Integer.valueOf(maxRetryCount).intValue());
        }

        if (!matches(user, password))
        {
            recordLoginFailure(loginName, "user.password.retry.limit.count", retryCount);
            throw new UserPasswordNotMatchException();
        }
        else
        {
            clearLoginRecordCache(loginName);
        }
    }

    public boolean matches(SysUser user, String newPassword)
    {
        return user.getPassword().equals(encryptPassword(user.getLoginName(), newPassword, user.getSalt()));
    }

    protected void recordLoginFailure(String loginName, String messageCode, Object... args)
    {
        AsyncManager.me().execute(AsyncFactory.recordLogininfor(loginName, Constants.LOGIN_FAIL,
                MessageUtils.message(messageCode, args)));
    }

    public void clearLoginRecordCache(String loginName)
    {
        loginRecordCache.remove(loginName);
    }

    public String encryptPassword(String loginName, String password, String salt)
    {
        return Md5Utils.hash(loginName + password + salt);
    }
}
