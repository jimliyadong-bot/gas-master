package com.gas.framework.shiro.session;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.shiro.session.Session;
import org.apache.shiro.session.mgt.SessionContext;
import org.apache.shiro.session.mgt.SessionFactory;
import org.apache.shiro.web.session.mgt.WebSessionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import com.gas.common.core.session.OnlineSession;
import com.gas.common.utils.IpUtils;
import com.gas.common.utils.StringUtils;
import com.gas.common.utils.http.UserAgentUtils;
import com.gas.system.domain.SysUserOnline;

/**
 * 自定义sessionFactory会话
 * 
 * @author ruoyi
 */
@Component
public class OnlineSessionFactory implements SessionFactory
{
    private static final Logger log = LoggerFactory.getLogger(OnlineSessionFactory.class);

    public Session createSession(SysUserOnline userOnline)
    {
        // 优先从序列化数据恢复完整 Session（包含 principals 认证信息）
        if (userOnline.getSessionData() != null && userOnline.getSessionData().length > 0)
        {
            try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(userOnline.getSessionData())))
            {
                if (userOnline.getSessionData().length > SessionInputFilter.MAX_BYTES) throw new IOException("Stored session exceeds size limit");
                ois.setObjectInputFilter(SessionInputFilter::check);
                Object restored = ois.readObject();
                if (!(restored instanceof OnlineSession))
                {
                    throw new IOException("Stored object is not an OnlineSession");
                }
                OnlineSession onlineSession = (OnlineSession) restored;
                // 确保 sessionId 和 DB 一致
                if (onlineSession.getId() == null)
                {
                    onlineSession.setId(userOnline.getSessionId());
                }
                if (!userOnline.getSessionId().equals(onlineSession.getId())) throw new IOException("Stored session ID mismatch");
                return onlineSession;
            }
            catch (ClassNotFoundException e)
            {
                log.info("Stored session is incompatible with this application version; login required");
            }
            catch (IOException e)
            {
                log.warn("Stored session cannot be restored; login required ({})", e.getClass().getSimpleName());
            }
            // 恢复失败时返回已停止的空会话，交由 Shiro 的失效流程清理，禁止恢复旧认证信息。
            OnlineSession invalidSession = new OnlineSession();
            invalidSession.setId(userOnline.getSessionId());
            invalidSession.stop();
            return invalidSession;
        }
        // 降级：仅用基础字段重建（无认证信息，会触发重新登录）
        OnlineSession onlineSession = userOnline.getSession();
        if (StringUtils.isNotNull(onlineSession) && onlineSession.getId() == null)
        {
            onlineSession.setId(userOnline.getSessionId());
        }
        return onlineSession;
    }
    
    @Override
    public Session createSession(SessionContext initData)
    {
        OnlineSession session = new OnlineSession();
        if (initData != null && initData instanceof WebSessionContext)
        {
            WebSessionContext sessionContext = (WebSessionContext) initData;
            HttpServletRequest request = (HttpServletRequest) sessionContext.getServletRequest();
            if (request != null)
            {
                String userAgent = request.getHeader("User-Agent");
                // 获取客户端操作系统
                String os = UserAgentUtils.getOperatingSystem(userAgent);
                // 获取客户端浏览器
                String browser = UserAgentUtils.getBrowser(userAgent);
                session.setHost(IpUtils.getIpAddr(request));
                session.setBrowser(browser);
                session.setOs(os);
            }
        }
        return session;
    }
}
