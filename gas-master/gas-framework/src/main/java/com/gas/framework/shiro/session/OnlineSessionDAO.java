package com.gas.framework.shiro.session;

import java.io.Serializable;
import java.util.Date;
import java.util.TimerTask;
import java.util.function.Consumer;
import org.apache.shiro.cache.CacheManager;
import org.apache.shiro.session.Session;
import org.apache.shiro.session.InvalidSessionException;
import org.apache.shiro.session.UnknownSessionException;
import org.apache.shiro.session.mgt.ValidatingSession;
import org.apache.shiro.session.mgt.eis.EnterpriseCacheSessionDAO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import com.gas.common.core.session.OnlineSession;
import com.gas.common.enums.OnlineStatus;
import com.gas.framework.manager.AsyncManager;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;
import com.gas.framework.shiro.cache.SessionUpdateConflictException;
import com.gas.framework.shiro.service.SysShiroService;

/** Redis snapshots use optimistic locking; MySQL recovery/sync/deletion share a row lock. */
public class OnlineSessionDAO extends EnterpriseCacheSessionDAO
{
    @Value("${shiro.session.dbSyncPeriod}")
    private int dbSyncPeriod;

    private static final String LAST_SYNC_DB_TIMESTAMP = OnlineSessionDAO.class.getName() + "LAST_SYNC_DB_TIMESTAMP";
    private RedisShiroCacheManager redisSessions;

    @Autowired
    private SysShiroService sysShiroService;

    public OnlineSessionDAO() { super(); }
    public OnlineSessionDAO(long expireTime) { super(); }

    @Override
    public void setCacheManager(CacheManager manager)
    {
        super.setCacheManager(manager);
        redisSessions = manager instanceof RedisShiroCacheManager redis ? redis : null;
    }

    @Override
    public Serializable create(Session session)
    {
        if (redisSessions == null) return super.create(session);
        Serializable id = super.doCreate(session);
        OnlineSession online = (OnlineSession) session;
        // Insert only here, before Shiro exposes the newly generated ID.
        sysShiroService.insertSession(online);
        redisSessions.createSession(online);
        return id;
    }

    @Override
    protected Session doReadSession(Serializable id)
    {
        if (redisSessions != null)
            return sysShiroService.restoreSession(id, session -> {
                if (session instanceof OnlineSession online)
                {
                    try { online.validate(); return redisSessions.restoreSession(online); }
                    catch (InvalidSessionException e) { online.stop(); return online; }
                }
                return session;
            });
        // The inherited in-memory manager is used by the offline restoration tests only.
        Session session = sysShiroService.getSession(id);
        if (session instanceof ValidatingSession validating)
        {
            try { validating.validate(); cache(session, id); }
            catch (InvalidSessionException e) { /* Shiro's invalidation path deletes it. */ }
        }
        return session;
    }

    @Override
    public void update(Session session) throws UnknownSessionException
    {
        if (redisSessions == null) { super.update(session); return; }
        OnlineSession online = (OnlineSession) session;
        if (!online.isValid()) delete(online);
        else redisSessions.updateSession(online);
    }

    /** Retry only the requested field changes, never an obsolete whole-session snapshot. */
    public OnlineSession mutate(Serializable id, Consumer<OnlineSession> mutation)
    {
        for (int attempt = 0; attempt < 16; attempt++)
        {
            OnlineSession latest = (OnlineSession) readSession(id);
            latest.validate();
            mutation.accept(latest);
            try { update(latest); return latest; }
            catch (SessionUpdateConflictException conflict) { /* Reload and reapply the mutation. */ }
        }
        throw new SessionUpdateConflictException();
    }

    private boolean needsSync(OnlineSession session)
    {
        Date last = (Date) session.getAttribute(LAST_SYNC_DB_TIMESTAMP);
        return last == null || session.isAttributeChanged()
                || session.getLastAccessTime().getTime() - last.getTime() >= dbSyncPeriod * 60_000L;
    }

    public void syncToDb(OnlineSession hint)
    {
        if (!needsSync(hint)) return;
        // The request snapshot is only a scheduling hint. Never capture it in queued work.
        Serializable id = hint.getId();
        submitSync(new TimerTask() {
            @Override public void run() { persistCurrentSession(id); }
        });
    }

    protected void submitSync(TimerTask task) { AsyncManager.me().execute(task); }

    private void persistCurrentSession(Serializable id)
    {
        sysShiroService.withSessionLock(id, row -> {
            // Do not recover or insert a session from a delayed persistence job.
            OnlineSession current = redisSessions == null ? (OnlineSession) getActiveSessionsCache().get(id)
                    : (OnlineSession) redisSessions.getCache("shiro-activeSessionCache").get(id);
            if (current == null || current.getUserId() == null || !needsSync(current)) return;
            try { current.validate(); }
            catch (InvalidSessionException expired) { return; }
            current.setAttribute(LAST_SYNC_DB_TIMESTAMP, current.getLastAccessTime());
            current.resetAttributeChanged();
            sysShiroService.updateSession(current, row);
            // A concurrent change must retain its dirty flag; a CAS conflict is not a sync failure.
            sysShiroService.afterCommit(() -> {
                try { update(current); }
                catch (SessionUpdateConflictException | UnknownSessionException changed) { /* Next request resyncs. */ }
            });
        });
    }

    @Override
    public void delete(Session session)
    {
        if (redisSessions == null) { super.delete(session); return; }
        if (session == null) return;
        OnlineSession online = (OnlineSession) session;
        sysShiroService.deleteSession(online, () -> redisSessions.revokeSession(online));
        online.setStatus(OnlineStatus.off_line);
    }

    @Override
    protected void doDelete(Session session)
    {
        if (session == null) return;
        OnlineSession online = (OnlineSession) session;
        online.setStatus(OnlineStatus.off_line);
        sysShiroService.deleteSession(online);
    }
}
