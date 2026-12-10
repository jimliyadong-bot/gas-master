package com.gas.common.core.cache;

import java.util.List;

/** Atomic per-user session queue operations for shared caches. */
public interface SessionRegistry
{
    List<String> registerSession(String loginName, String sessionId, int limit, boolean kickoutAfter);

    /** Removes one ID from the user's queue; anonymous (null/blank login) is a no-op.
     * This does not delete or revoke the session itself. */
    void removeSession(String loginName, String sessionId);
}
