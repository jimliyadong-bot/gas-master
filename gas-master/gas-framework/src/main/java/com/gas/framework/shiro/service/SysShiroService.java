package com.gas.framework.shiro.service;

import java.io.Serializable;
import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.io.IOException;
import java.util.function.Consumer;
import java.util.function.Function;
import org.apache.shiro.session.Session;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.gas.common.utils.AddressUtils;
import com.gas.common.core.session.OnlineSession;
import com.gas.common.utils.StringUtils;
import com.gas.system.domain.SysUserOnline;
import com.gas.framework.shiro.session.OnlineSessionFactory;
import com.gas.system.service.ISysUserOnlineService;

/**
 * 会话db操作处理
 * 
 * @author ruoyi
 */
@Component
public class SysShiroService
{
    @Autowired
    private ISysUserOnlineService onlineService;

    @Autowired
    private OnlineSessionFactory onlineSessionFactory;

    /**
     * 删除会话
     *
     * @param onlineSession 会话信息
     */
    public void deleteSession(OnlineSession onlineSession)
    {
        onlineService.deleteOnlineById(String.valueOf(onlineSession.getId()));
    }

    /** Fresh IDs are inserted before being exposed to requests. Sync tasks are UPDATE-only. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void insertSession(OnlineSession session)
    {
        onlineService.insertOnline(sessionRow(session));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deleteSession(OnlineSession session, Runnable revokeCache)
    {
        onlineService.selectOnlineByIdForUpdate(session.getId().toString());
        revokeCache.run();
        onlineService.deleteOnlineById(session.getId().toString());
    }

    /** Hold the same database lock through Redis refill, so a late read cannot undo logout. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Session restoreSession(Serializable id, Function<Session, Session> restoreCache)
    {
        SysUserOnline row = onlineService.selectOnlineByIdForUpdate(id.toString());
        return row == null ? null : restoreCache.apply(createSession(row));
    }

    /** Serializes database sync with recovery and deletion across application instances. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void withSessionLock(Serializable id, Consumer<SysUserOnline> action)
    {
        SysUserOnline row = onlineService.selectOnlineByIdForUpdate(id.toString());
        if (row != null && row.getStatus() == com.gas.common.enums.OnlineStatus.on_line) action.accept(row);
    }

    public void updateSession(OnlineSession session, SysUserOnline previous)
    {
        SysUserOnline row = sessionRow(session);
        row.setLoginLocation(previous.getLoginLocation() != null ? previous.getLoginLocation()
                : session.getHost() == null ? "" : AddressUtils.getRealAddressByIP(session.getHost()));
        if (onlineService.updateOnline(row) != 1)
            throw new IllegalStateException("Session disappeared during locked persistence");
    }

    public void afterCommit(Runnable action)
    {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) { action.run(); return; }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { action.run(); }
        });
    }

    private SysUserOnline sessionRow(OnlineSession session)
    {
        SysUserOnline online = new SysUserOnline();
        online.setSessionId(session.getId().toString());
        online.setDeptName(session.getDeptName());
        online.setLoginName(session.getLoginName());
        online.setStartTimestamp(session.getStartTimestamp());
        online.setLastAccessTime(session.getLastAccessTime());
        online.setExpireTime(session.getTimeout());
        online.setIpaddr(session.getHost());
        online.setBrowser(session.getBrowser());
        online.setOs(session.getOs());
        online.setStatus(session.getStatus());
        try
        {
            var bytes = new ByteArrayOutputStream();
            try (var stream = new ObjectOutputStream(bytes)) { stream.writeObject(session); }
            online.setSessionData(bytes.toByteArray());
        }
        catch (IOException e) { throw new IllegalStateException("Cannot persist session", e); }
        return online;
    }

    /**
     * 获取会话信息
     *
     * @param sessionId
     * @return
     */
    public Session getSession(Serializable sessionId)
    {
        SysUserOnline userOnline = onlineService.selectOnlineById(String.valueOf(sessionId));
        return StringUtils.isNull(userOnline) ? null : createSession(userOnline);
    }

    public Session createSession(SysUserOnline userOnline)
    {
        return onlineSessionFactory.createSession(userOnline);
    }
}
