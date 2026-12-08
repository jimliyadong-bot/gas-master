package com.gas.framework.shiro.cache;

import org.apache.shiro.cache.CacheException;

/** Retry the requested mutation against a fresh snapshot, never replay the old session. */
public class SessionUpdateConflictException extends CacheException
{
    public SessionUpdateConflictException() { super("Session changed concurrently"); }
}
