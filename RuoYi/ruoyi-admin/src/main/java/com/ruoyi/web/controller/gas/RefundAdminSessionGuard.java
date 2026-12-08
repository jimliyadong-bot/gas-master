package com.ruoyi.web.controller.gas;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.Objects;
import org.apache.shiro.session.Session;
import org.apache.shiro.authc.AuthenticationException;
import org.apache.shiro.session.SessionException;
import org.apache.shiro.subject.Subject;
import org.springframework.stereotype.Component;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.ShiroUtils;
import com.ruoyi.gas.service.RefundAdminAuthorizer;

/** Session/CSRF binding, NOT refund authorization. Application services must still check fresh permissions.
 * Context is for an authenticated same-origin page only: no logging, URLs, or local-storage persistence.
 * No HTTP endpoint is installed by this component.
 */
@Component
public class RefundAdminSessionGuard {
    private static final String ATTRIBUTE=RefundAdminSessionGuard.class.getName()+".binding";
    private static final String EPOCH=RefundAdminSessionGuard.class.getName()+".epoch";
    // Shared by all guard instances and the static login hook; single-JVM coordination only.
    private static final Object COORDINATOR=new Object();
    private final RefundAdminAuthorizer authorizer;
    public RefundAdminSessionGuard(RefundAdminAuthorizer authorizer){this.authorizer=authorizer;}
    public record Context(@com.fasterxml.jackson.annotation.JsonFormat(shape=com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING) long actorId,String csrfToken) {
        @Override public String toString(){return "RefundAdminContext[redacted]";}
    }
    private record Binding(long actorId,String token,String epoch) implements Serializable {
        private static final long serialVersionUID=1L;
        @Override public String toString(){return "RefundAdminBinding[redacted]";}
    }
    /** Successful re-authentication can reuse a Shiro session ID. Invalidate the old form epoch anyway.
     * Only the session binding is removed; financial retry records are never touched.
     */
    public static void invalidateAfterLogin(Subject subject) {
        try {
            Session session=subject.getSession(false);
            if(session!=null) {
                synchronized(COORDINATOR) {
                    String next=UUID.randomUUID().toString().replace("-","");
                    session.setAttribute(EPOCH,next);
                    session.removeAttribute(ATTRIBUTE);
                    if(!next.equals(epoch(session)) || session.getAttribute(ATTRIBUTE)!=null)
                        throw new IllegalStateException("Session binding invalidation failed");
                }
            }
        } catch(RuntimeException unavailable) {
            try { subject.logout(); } catch(RuntimeException ignored) { /* No raw session diagnostics in the response. */ }
            throw new AuthenticationException("登录后的退款会话校验失败，请重新登录");
        }
    }
    public Context issue() {
        try {
            Subject subject=ShiroUtils.getSubject();
            final Session session;
            final long actorId;
            final Serializable capturedSessionId;
            final String capturedEpoch;
            synchronized(COORDINATOR) {
                require(subject!=null && subject.isAuthenticated() && subject.getPrincipal() instanceof SysUser,"请先登录后台");
                Long id=((SysUser)subject.getPrincipal()).getUserId();
                require(id!=null && id>0,"后台身份不合法");
                actorId=id;
                session=subject.getSession(false);
                require(session!=null,"后台会话已失效，请重新登录");
                capturedSessionId=session.getId();
                capturedEpoch=epoch(session);
            }
            // No session monitor is held during database authorization.
            RefundAdminAuthorizer.Authorization authorization=authorizer.requireCurrent();
            require(authorization!=null && authorization.userId()==actorId,"后台退款授权身份已变化");
            synchronized(COORDINATOR) {
                require(current(actorId)==subject,"后台登录身份已变化，请重新加载");
                Session now=subject.getSession(false);
                require(now!=null && Objects.equals(now.getId(),capturedSessionId),"后台会话已变化，请重新加载");
                require(Objects.equals(capturedEpoch,epoch(session)),"后台认证已变化，请重新加载");
                Object stored=session.getAttribute(ATTRIBUTE);
                if(stored==null) {
                    stored=new Binding(actorId,UUID.randomUUID().toString().replace("-",""),capturedEpoch);
                    session.setAttribute(ATTRIBUTE,stored);
                }
                require(stored instanceof Binding,"退款会话绑定异常，请重新登录");
                Binding binding=(Binding)stored;
                require(valid(binding),"退款会话绑定异常，请重新登录");
                require(binding.actorId()==authorization.userId(),"后台会话身份已变化，请退出后重新登录");
                require(Objects.equals(capturedEpoch,binding.epoch()) && Objects.equals(capturedEpoch,epoch(session)),"后台认证已变化，请重新加载");
                require(binding.equals(session.getAttribute(ATTRIBUTE)),"退款会话绑定未可靠保存，请重新加载");
                return new Context(binding.actorId(),binding.token());
            }
        } catch(SessionException expired) {throw new ServiceException("后台会话已失效，请重新登录");}
    }
    /** expectedActorId is a mismatch guard from the page, never a source of actor authority. */
    public void requireBound(long expectedActorId,String token) {
        require(token!=null && token.matches("[0-9a-f]{32}"),"退款会话校验失败，请重新加载并保留原请求标识");
        try {
          synchronized(COORDINATOR) {
            Subject subject=current(expectedActorId);
            Session session=subject.getSession(false);
            require(session!=null,"后台会话已失效，请重新登录");
            Object stored=session.getAttribute(ATTRIBUTE);
            require(stored instanceof Binding,"退款会话校验失败，请重新加载并保留原请求标识");
            Binding binding=(Binding)stored;
            require(valid(binding),"退款会话绑定异常，请重新登录");
            require(Objects.equals(binding.epoch(),epoch(session)),"后台认证已变化，请重新加载");
            require(binding.actorId()==expectedActorId && MessageDigest.isEqual(binding.token().getBytes(StandardCharsets.US_ASCII),
                    token.getBytes(StandardCharsets.US_ASCII)),"退款会话校验失败，请重新加载并保留原请求标识");
          }
        } catch(SessionException expired) {throw new ServiceException("后台会话已失效，请重新登录");}
    }
    private static String epoch(Session session) {
        Object value=session.getAttribute(EPOCH);
        require(value==null || value instanceof String && ((String)value).matches("[0-9a-f]{32}"),"后台认证代际异常，请重新登录");
        return (String)value;
    }
    private static boolean valid(Binding binding) {
        return binding.actorId()>0 && binding.token()!=null && binding.token().matches("[0-9a-f]{32}");
    }
    private static Subject current(long expectedActorId) {
        Subject subject=ShiroUtils.getSubject();
        require(subject!=null && subject.isAuthenticated(),"请先登录后台");
        require(expectedActorId>0 && subject.getPrincipal() instanceof SysUser,"后台身份不合法");
        SysUser user=(SysUser)subject.getPrincipal();
        require(Long.valueOf(expectedActorId).equals(user.getUserId()),"后台登录身份已变化，请重新加载");
        return subject;
    }
    private static void require(boolean ok,String message){if(!ok)throw new ServiceException(message);}
}
