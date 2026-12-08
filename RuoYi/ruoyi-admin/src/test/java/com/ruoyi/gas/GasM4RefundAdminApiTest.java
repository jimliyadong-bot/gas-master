package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.*;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.session.mgt.SimpleSession;
import org.apache.shiro.util.ThreadContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.service.RefundAdminAuthorizer;
import com.ruoyi.gas.service.impl.*;
import com.ruoyi.web.controller.gas.*;

/** Standalone MVC and actual session guard with mocked Subject/services.
 * Does not execute Shiro filters/advisors, real authentication, Spring transactions or MySQL.
 */
class GasM4RefundAdminApiTest {
    final String key="a".repeat(32);
    final Subject subject=mock(Subject.class);
    final SysUser user=new SysUser();
    final SimpleSession session=new SimpleSession();
    final RefundAdminAuthorizer authorization=mock(RefundAdminAuthorizer.class);
    final RefundAdminSessionGuard sessions=new RefundAdminSessionGuard(authorization);
    final RefundApplicationService applications=mock(RefundApplicationService.class);
    final RefundQueryService queries=mock(RefundQueryService.class);
    final GasRefundController controller=new GasRefundController(sessions,applications,queries);
    final RefundApplicationService.Receipt receipt=new RefundApplicationService.Receipt("RF-ADMIN","PROCESSING","REFUNDING",false,new BigDecimal("88.00"));
    MockMvc mvc;
    @BeforeEach void setup(){
        user.setUserId(40L);session.setId("fixture-admin-api");ThreadContext.bind(subject);
        when(subject.isAuthenticated()).thenReturn(true);when(subject.getPrincipal()).thenReturn(user);when(subject.getSession(false)).thenReturn(session);
        when(authorization.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(40,20L));
        when(applications.applyAdmin("ORDER-1",key,"退款")).thenReturn(receipt);
        mvc=MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new com.ruoyi.framework.web.exception.GlobalExceptionHandler())
            .defaultRequest(get("/").accept(MediaType.APPLICATION_JSON)).build();
    }
    @AfterEach void clear(){ThreadContext.unbindSubject();}
    String body(){return "{\"requestKey\":\""+key+"\",\"reason\":\"退款\"}";}
    String token(){return sessions.issue().csrfToken();}
    @Test void pageHasOnlyExactIdentityOrderAndBasePathWithoutRefundNonce() throws Exception {
        var result=mvc.perform(get("/gas/refund/page").param("orderNo","ORDER-1"))
            .andExpect(view().name("gas/refund/page")).andExpect(model().attribute("refundActorId","40"))
            .andExpect(model().attribute("refundOrderNo","ORDER-1")).andExpect(model().attribute("refundBasePath",""))
            .andExpect(header().string("Cache-Control","no-store")).andReturn();
        assertEquals(java.util.Set.of("refundActorId","refundOrderNo","refundBasePath"),result.getModelAndView().getModel().keySet());
        verify(authorization).requireCurrent();verifyNoInteractions(applications,queries);
    }
    @Test void pageKeepsLargeIdentityAsStringAndAllowsEmptySearch() throws Exception {
        user.setUserId(9007199254740993L);when(authorization.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(9007199254740993L,20L));
        mvc.perform(get("/gas/refund/page")).andExpect(model().attribute("refundActorId","9007199254740993"))
            .andExpect(model().attribute("refundOrderNo",""));
    }
    @Test void pageRejectsInvalidOrderAndCrossOriginWithoutBusinessAccess() throws Exception {
        mvc.perform(get("/gas/refund/page").param("orderNo","<script>" )).andExpect(jsonPath("$.code").value(500));
        mvc.perform(get("/gas/refund/page").header("Origin","https://other.invalid")).andExpect(jsonPath("$.code").value(500));
        verifyNoInteractions(applications,queries);
    }
    @Test void pageRejectsAnonymousAndRevokedPermission() throws Exception {
        when(subject.isAuthenticated()).thenReturn(false);
        mvc.perform(get("/gas/refund/page")).andExpect(jsonPath("$.code").value(500));
        when(subject.isAuthenticated()).thenReturn(true);when(authorization.requireCurrent()).thenThrow(new ServiceException("fixture revoked"));
        mvc.perform(get("/gas/refund/page")).andExpect(jsonPath("$.code").value(500));verifyNoInteractions(applications,queries);
    }
    @Test void contextRequiresFreshPermissionAndIsNotCacheable() throws Exception {
        mvc.perform(get("/gas/refund/context")).andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.actorId").value("40"))
            .andExpect(jsonPath("$.data.csrfToken").isString()).andExpect(header().string("Cache-Control","no-store"))
            .andExpect(header().string("Pragma","no-cache")).andExpect(header().string("X-Content-Type-Options","nosniff"));
        verify(authorization).requireCurrent();verifyNoInteractions(applications,queries);
    }
    @Test void contextIdentityIsAnExactStringBeyondJavascriptSafeInteger() throws Exception {
        user.setUserId(9007199254740993L);when(authorization.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(9007199254740993L,20L));
        mvc.perform(get("/gas/refund/context")).andExpect(jsonPath("$.data.actorId").value("9007199254740993"));
    }
    @Test void anonymousCannotBootstrapEvenWithoutShiroAdviceInThisFixture() throws Exception {
        when(subject.isAuthenticated()).thenReturn(false);mvc.perform(get("/gas/refund/context")).andExpect(jsonPath("$.code").value(500));verifyNoInteractions(authorization,applications,queries);
    }
    @Test void revokedPermissionCannotBootstrapContext() throws Exception {
        when(authorization.requireCurrent()).thenThrow(new ServiceException("fixture revoked"));mvc.perform(get("/gas/refund/context"))
            .andExpect(jsonPath("$.code").value(500)).andExpect(jsonPath("$.data.csrfToken").doesNotExist());verifyNoInteractions(applications,queries);
    }
    @Test void authenticatedExactCommandReachesOnlyAdminIntent() throws Exception {
        mvc.perform(post("/gas/refund/order/ORDER-1").header("X-Refund-Actor","40").header("X-Refund-Context",token())
            .header("Origin","http://localhost").header("Sec-Fetch-Site","same-origin").contentType(MediaType.APPLICATION_JSON).content(body()))
            .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.refundNo").value("RF-ADMIN"))
            .andExpect(jsonPath("$.data.memberId").doesNotExist()).andExpect(jsonPath("$.data.merchantNo").doesNotExist())
            .andExpect(header().string("Cache-Control","no-store"));
        verify(applications).applyAdmin("ORDER-1",key,"退款");verifyNoMoreInteractions(applications);verifyNoInteractions(queries);
    }
    @Test void missingBindingHeadersCannotReachServices() throws Exception {
        mvc.perform(post("/gas/refund/order/ORDER-1").contentType(MediaType.APPLICATION_JSON).content(body())).andExpect(jsonPath("$.code").value(500));
        mvc.perform(get("/gas/refund/order/ORDER-1")).andExpect(jsonPath("$.code").value(500));verifyNoInteractions(applications,queries);
    }
    @Test void staleNonceAfterReauthenticationCannotSubmit() throws Exception {
        String old=token();RefundAdminSessionGuard.invalidateAfterLogin(subject);
        mvc.perform(post("/gas/refund/order/ORDER-1").header("X-Refund-Actor","40").header("X-Refund-Context",old).contentType(MediaType.APPLICATION_JSON).content(body()))
            .andExpect(jsonPath("$.code").value(500));verifyNoInteractions(applications,queries);
    }
    @Test void expectedActorCannotSelectAnotherIdentity() throws Exception {
        String nonce=token();for(String actor:List.of("41","0","+40","040","9223372036854775808"))
            mvc.perform(get("/gas/refund/order/ORDER-1").header("X-Refund-Actor",actor).header("X-Refund-Context",nonce)).andExpect(jsonPath("$.code").value(500));
        verifyNoInteractions(applications,queries);
    }
    @Test void bodyCannotOverrideActorAmountOrChannel() throws Exception {
        String nonce=token();for(String field:List.of("actorId","memberId","source","amount","merchantId","csrfToken"))
            mvc.perform(post("/gas/refund/order/ORDER-1").header("X-Refund-Actor","40").header("X-Refund-Context",nonce).contentType(MediaType.APPLICATION_JSON)
                .content(body().replace("}",",\""+field+"\":1}"))).andExpect(jsonPath("$.code").value(500));
        verifyNoInteractions(applications,queries);
    }
    @Test void commandFieldsMustBeStrings() throws Exception {
        mvc.perform(post("/gas/refund/order/ORDER-1").header("X-Refund-Actor","40").header("X-Refund-Context",token()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"requestKey\":123,\"reason\":true}")).andExpect(jsonPath("$.code").value(500));verifyNoInteractions(applications,queries);
    }
    @Test void formPostIsNotAccepted() throws Exception {
        mvc.perform(post("/gas/refund/order/ORDER-1").contentType(MediaType.APPLICATION_FORM_URLENCODED).param("requestKey",key).param("reason","退款"))
            .andExpect(jsonPath("$.code").value(500));verifyNoInteractions(applications,queries);
    }
    @Test void statusUsesAdminNamespaceServiceAndDoesNotApply() throws Exception {
        when(queries.admin("ORDER-1",key)).thenReturn(new RefundQueryService.AdminSummary("ORDER-1","REFUNDING",new BigDecimal("88.00"),receipt,receipt,false));
        mvc.perform(get("/gas/refund/order/ORDER-1").param("requestKey",key).header("X-Refund-Actor","40").header("X-Refund-Context",token()))
            .andExpect(jsonPath("$.data.requested.refundNo").value("RF-ADMIN")).andExpect(jsonPath("$.data.canApply").value(false)).andExpect(jsonPath("$.data.payAmount").value(88))
            .andExpect(header().string("Cache-Control","no-store"));verify(queries).admin("ORDER-1",key);verifyNoInteractions(applications);
    }
    @Test void crossOriginOrSameSiteOtherOriginCannotBootstrap() throws Exception {
        for(String origin:List.of("null","https://localhost","http://other.invalid","http://localhost:81","http://localhost/path","http://user@localhost","http://localhost?x=1"))
            mvc.perform(get("/gas/refund/context").header("Origin",origin)).andExpect(jsonPath("$.code").value(500));
        for(String site:List.of("cross-site","same-site"))mvc.perform(get("/gas/refund/context").header("Sec-Fetch-Site",site)).andExpect(jsonPath("$.code").value(500));
        verifyNoInteractions(authorization,applications,queries);
    }
    @Test void crossOriginPostIsRejectedEvenWithCorrectNonce() throws Exception {
        mvc.perform(post("/gas/refund/order/ORDER-1").header("X-Refund-Actor","40").header("X-Refund-Context",token()).header("Origin","http://other.invalid")
            .contentType(MediaType.APPLICATION_JSON).content(body())).andExpect(jsonPath("$.code").value(500));verifyNoInteractions(applications,queries);
    }
    @Test void shiroDeclarationsArePresentButNotClaimedAsExecuted() {
        assertNotNull(GasRefundController.class.getAnnotation(org.apache.shiro.authz.annotation.RequiresAuthentication.class));
        assertArrayEquals(new String[]{"gas:refund:apply"},GasRefundController.class.getAnnotation(org.apache.shiro.authz.annotation.RequiresPermissions.class).value());
        assertNull(GasRefundController.class.getAnnotation(com.ruoyi.common.annotation.Anonymous.class));
    }
    GasM4RefundApiTaskTest.QueryFixture queryFixture(){var parent=new GasM4RefundApiTaskTest();var f=parent.new QueryFixture();ReflectionTestUtils.setField(f.service,"adminAuthorizer",authorization);return f;}
    @Test void adminQueryChecksScopeBeforeReadingRefundRows(){var f=queryFixture();f.order.setStationId(99L);assertThrows(ServiceException.class,()->f.service.admin("ORDER-1",key));verifyNoInteractions(f.refunds,f.members);}
    @Test void adminQueryMustAuthorizeBeforeReadingOrder(){var f=queryFixture();when(authorization.requireCurrent()).thenThrow(new ServiceException("fixture revoked"));assertThrows(ServiceException.class,()->f.service.admin("ORDER-1",key));verifyNoInteractions(f.orders,f.refunds,f.members);}
    @Test void missingAuthorizerFailsClosed(){var f=queryFixture();ReflectionTestUtils.setField(f.service,"adminAuthorizer",null);assertThrows(ServiceException.class,()->f.service.admin("ORDER-1",key));verifyNoInteractions(f.orders,f.refunds,f.members);}
    @Test void adminRequestedLookupCannotConsumeCustomerNamespace(){var f=queryFixture();when(f.refunds.findRequest("ADMIN",40,key)).thenReturn(f.row);assertThrows(ServiceException.class,()->f.service.admin("ORDER-1",key));verify(f.refunds).findRequest("ADMIN",40,key);verifyNoInteractions(f.members);}
    @Test void adminQueryCanReadLatestCustomerAttemptWithoutImpersonatingCustomer(){var f=queryFixture();when(f.refunds.latestForOrder(1)).thenReturn(f.row);f.order.setStatus("REFUNDING");var result=f.service.admin("ORDER-1",key);assertNotNull(result.latest());assertNull(result.requested());assertFalse(result.canApply());verifyNoInteractions(f.members);}
    @Test void adminRequestedLookupRequiresMatchingOrderAndActor(){var f=queryFixture();f.row.setSource("ADMIN");f.row.setActorId(40L);when(f.refunds.findRequest("ADMIN",40,key)).thenReturn(f.row);assertNotNull(f.service.admin("ORDER-1",key).requested());f.row.setActorId(41L);assertThrows(ServiceException.class,()->f.service.admin("ORDER-1",key));f.row.setActorId(40L);f.row.setOrderId(99L);assertThrows(ServiceException.class,()->f.service.admin("ORDER-1",key));}
    @Test void adminConfirmationAmountComesFromScopedOrderWithoutMemberImpersonation(){var f=queryFixture();f.order.setPayAmount(new BigDecimal("88.00"));var result=f.service.admin("ORDER-1",null);assertEquals(new BigDecimal("88.00"),result.payAmount());assertNull(result.latest());verifyNoInteractions(f.members);}
    @Test void adminReadUsesIndependentReadOnlyRepeatableReadDeclaration() throws Exception {
        var annotation=RefundQueryService.class.getMethod("admin",String.class,String.class).getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        assertTrue(annotation.readOnly());assertEquals(org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,annotation.propagation());assertEquals(org.springframework.transaction.annotation.Isolation.REPEATABLE_READ,annotation.isolation());
    }
}
