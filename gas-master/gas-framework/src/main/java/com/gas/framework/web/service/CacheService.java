package com.gas.framework.web.service;

import java.util.Set;
import java.util.List;
import com.gas.common.exception.ServiceException;
import org.springframework.stereotype.Service;
import com.gas.common.constant.Constants;
import com.gas.common.utils.CacheUtils;

/**
 * 缓存操作处理
 * 
 * @author ruoyi
 */
@Service
public class CacheService
{
    private static final List<String> VISIBLE = List.of(Constants.SYS_DICT_CACHE);

    private void requireVisible(String name)
    {
        if (name == null || !VISIBLE.contains(name)) throw new ServiceException("缓存组不可管理");
    }

    /**
     * 获取所有缓存名称
     * 
     * @return 缓存列表
     */
    public String[] getCacheNames()
    {
        return VISIBLE.toArray(String[]::new);
    }

    /**
     * 根据缓存名称获取所有键名
     * 
     * @param cacheName 缓存名称
     * @return 键名列表
     */
    public Set<String> getCacheKeys(String cacheName)
    {
        requireVisible(cacheName);
        return CacheUtils.getCacheKeys(cacheName);
    }

    /**
     * 根据缓存名称和键名获取内容值
     * 
     * @param cacheName 缓存名称
     * @param cacheKey 键名
     * @return 键值
     */
    public Object getCacheValue(String cacheName, String cacheKey)
    {
        requireVisible(cacheName);
        return CacheUtils.get(cacheName, cacheKey);
    }

    /**
     * 根据名称删除缓存信息
     * 
     * @param cacheName 缓存名称
     */
    public void clearCacheName(String cacheName)
    {
        requireVisible(cacheName);
        CacheUtils.removeAll(cacheName);
    }

    /**
     * 根据名称和键名删除缓存信息
     * 
     * @param cacheName 缓存名称
     * @param cacheKey 键名
     */
    public void clearCacheKey(String cacheName, String cacheKey)
    {
        requireVisible(cacheName);
        CacheUtils.remove(cacheName, cacheKey);
    }

    /**
     * 清理所有缓存
     */
    public void clearAll()
    {
        String[] cacheNames = getCacheNames();
        for (String cacheName : cacheNames)
        {
            CacheUtils.removeAll(cacheName);
        }
    }
}
