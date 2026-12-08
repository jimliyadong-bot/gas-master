package com.gas.common.core.cache;

import java.util.List;

/** Atomic per-user session queue operations for shared caches. */
public interface SessionRegistry
{
    List<String> registerSession(String loginName, String sessionId, int limit, boolean kickoutAfter);

    void removeSession(String loginName, String sessionId);
}
