package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;
import org.junit.jupiter.api.*;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.session.mgt.SimpleSession;
import org.apache.shiro.util.ThreadContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import com.gas.common.constant.ShiroConstants;
import com.gas.common.core.domain.entity.SysUser;
import com.gas.common.exception.ServiceException;
import com.gas.framework.shiro.web.filter.csrf.CsrfValidateFilter;
import com.gas.gas.service.RefundAdminAuthorizer;
import com.gas.web.controller.gas.RefundAdminSessionGuard;

/** Actual legacy filter decision + actual refund guard, but mocked Subject/in-memory session.
 * Not the complete deployed Shiro chain or a real authentication/cookie integration.
 */
class GasM4RefundCsrfCompatibilityTest {
    static class Filter extends CsrfValidateFilter {
        boolean allow(MockHttpServletRequest request) throws Exception {
            return isAccessAllowed(request,new MockHttpServletResponse(),null);
        }
    }
    final Subject subject=mock(Subject.class);
    final SimpleSession session=new SimpleSession();
    final RefundAdminAuthorizer authorizer=mock(RefundAdminAuthorizer.class);
    final RefundAdminSessionGuard guard=new RefundAdminSessionGuard(authorizer);
    final Filter filter=new Filter();
    RefundAdminSessionGuard.Context context;
    @BeforeEach void setup(){
        SysUser user=new SysUser();user.setUserId(40L);session.setId("fixture-csrf-session");
        session.setAttribute(ShiroConstants.CSRF_TOKEN,"fixture-framework-token");
        when(subject.isAuthenticated()).thenReturn(true);when(subject.getPrincipal()).thenReturn(user);
        when(subject.getSession()).thenReturn(session);when(subject.getSession(false)).thenReturn(session);ThreadContext.bind(subject);
        when(authorizer.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(40,20L));
        filter.setCsrfWhites(List.of());context=guard.issue();
    }
    @AfterEach void clear(){ThreadContext.unbindSubject();}
    MockHttpServletRequest post(){var request=new MockHttpServletRequest("POST","/gas/refund/order/ORDER-1");request.setServletPath("/gas/refund/order/ORDER-1");return request;}
    @Test void writeMethodsRequireTheExactSessionToken() throws Exception {
        for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
            var request = post();
            request.setMethod(method);
            assertFalse(filter.allow(request));
            request.addHeader(ShiroConstants.X_CSRF_TOKEN,"FIXTURE-FRAMEWORK-TOKEN");
            assertFalse(filter.allow(request));
            request.removeHeader(ShiroConstants.X_CSRF_TOKEN);
            request.addHeader(ShiroConstants.X_CSRF_TOKEN,"fixture-framework-token");
            assertTrue(filter.allow(request));
        }
    }
    @Test void refundBindingDoesNotReplaceFrameworkCsrf() throws Exception {
        var request=post();request.addHeader("X-Refund-Actor","40");request.addHeader("X-Refund-Context",context.csrfToken());
        guard.requireBound(40,context.csrfToken());assertFalse(filter.allow(request));
        request.addHeader(ShiroConstants.X_CSRF_TOKEN,context.csrfToken());assertFalse(filter.allow(request));
    }
    @Test void frameworkCsrfDoesNotReplaceRefundBinding() throws Exception {
        var request=post();request.addHeader(ShiroConstants.X_CSRF_TOKEN,"fixture-framework-token");assertTrue(filter.allow(request));
        assertThrows(ServiceException.class,()->guard.requireBound(40,null));
    }
    @Test void bothChecksAcceptTheirOwnTokens() throws Exception {
        var request=post();request.addHeader(ShiroConstants.X_CSRF_TOKEN,"fixture-framework-token");
        assertTrue(filter.allow(request));guard.requireBound(40,context.csrfToken());
    }
    @Test void changedFrameworkTokenRejectsOldPageEvenWithValidRefundBinding() throws Exception {
        var request=post();request.addHeader(ShiroConstants.X_CSRF_TOKEN,"fixture-framework-token");
        session.setAttribute(ShiroConstants.CSRF_TOKEN,"fixture-new-framework-token");
        assertFalse(filter.allow(request));guard.requireBound(40,context.csrfToken());
    }
}
