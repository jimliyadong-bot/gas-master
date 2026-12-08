package com.gas.common.core.cache;

import org.apache.shiro.cache.CacheManager;

/** Cache groups exposed by the administration cache monitor. */
public interface NamedCacheManager extends CacheManager
{
    String[] getCacheNames();
}
