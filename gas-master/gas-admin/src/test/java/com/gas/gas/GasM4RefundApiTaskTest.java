package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.math.BigDecimal;
import java.util.*;
import com.auth0.jwt.exceptions.JWTVerificationException;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.h5.*;
import com.gas.gas.identity.H5Identity.Principal;
import com.gas.gas.identity.H5IdentityTokens;
import com.gas.gas.identity.H5IdentitySessions;
import com.gas.gas.mapper.*;
import com.gas.gas.pay.RefundRequest;
import com.gas.gas.service.impl.*;
import com.gas.gas.service.impl.RefundDispatchTransactions.Failure;
import com.gas.gas.service.impl.RefundSettlementService.Outcome;
import com.gas.gas.task.GasRefundTask;
import com.gas.web.controller.h5.H5RefundController;

/** Standalone MVC/interceptor with mocked token verification + pure query/task tests.
 * Not a live HTTP server, real JWT/Shiro filter chain, Spring transaction or database integration.
 */
class GasM4RefundApiTaskTest {
    final String key="a".repeat(32);
    final Principal principal = new Principal(30, 1, null, null, H5User.ROLE_MEMBER, true, "");
    final H5User user = H5User.identity(principal);
    final RefundApplicationService applications=mock(RefundApplicationService.class);
    final RefundQueryService queries=mock(RefundQueryService.class);
    final H5RefundController controller=new H5RefundController(applications,queries);
    final H5IdentityTokens identityTokens = mock(H5IdentityTokens.class);
    MockMvc mvc;
    final RefundApplicationService.Receipt receipt=new RefundApplicationService.Receipt("RF-1","PROCESSING","REFUNDING",false,new BigDecimal("88.00"));
    @BeforeEach void setup(){H5UserContext.clear();TransactionSynchronizationManager.clear();var auth=new H5AuthInterceptor();ReflectionTestUtils.setField(auth,"identityTokens",identityTokens);when(identityTokens.authenticate("test-token")).thenReturn(principal);mvc=MockMvcBuilders.standaloneSetup(controller,new com.gas.web.controller.h5.H5OrderController()).addInterceptors(auth).build();when(applications.applyCustomer(argThat(u -> u != null && u.isIdentityV1() && u.isMember() && user.getMemberId().equals(u.getMemberId())),eq("ORDER-1"),eq(key),eq("退款"))).thenReturn(receipt);}
    @AfterEach void clear(){H5UserContext.clear();TransactionSynchronizationManager.clear();}
    String body(){return "{\"requestKey\":\""+key+"\",\"reason\":\"退款\"}";}
    @Test void missingBearerCannotReachApplication() throws Exception {mvc.perform(post("/api/h5/c/order/ORDER-1/refund").contentType(MediaType.APPLICATION_JSON).content(body())).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));verifyNoInteractions(applications,queries);}
    @Test void invalidBearerCannotReachReadApi() throws Exception {when(identityTokens.authenticate("bad")).thenThrow(new JWTVerificationException("fixture invalid"));mvc.perform(get("/api/h5/c/order/ORDER-1/refund").header("Authorization","Bearer bad")).andExpect(status().isUnauthorized());verifyNoInteractions(applications,queries);}
    @Test void validBodyUsesOnlyServerContextIdentityAndReturnsMinimalReceipt() throws Exception {mvc.perform(post("/api/h5/c/order/ORDER-1/refund").header("Authorization","Bearer test-token").contentType(MediaType.APPLICATION_JSON).content(body())).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.refundNo").value("RF-1")).andExpect(jsonPath("$.data.orderStatus").value("REFUNDING")).andExpect(jsonPath("$.data.merchantNo").doesNotExist()).andExpect(jsonPath("$.data.actorId").doesNotExist()).andExpect(jsonPath("$.data.secretRef").doesNotExist());verify(applications).applyCustomer(argThat(u -> u != null && u.isIdentityV1() && u.isMember() && user.getMemberId().equals(u.getMemberId())),eq("ORDER-1"),eq(key),eq("退款"));assertNull(H5UserContext.get());}
    @Test void bodyCannotSupplyIdentityOrAmount() throws Exception {for(String field:List.of("memberId","amount","merchantId","source")){mvc.perform(post("/api/h5/c/order/ORDER-1/refund").header("Authorization","Bearer test-token").contentType(MediaType.APPLICATION_JSON).content(body().replace("}",",\""+field+"\":1}"))).andExpect(jsonPath("$.code").value(500));}verifyNoInteractions(applications);}
    @Test void nonStringCommandFieldsAreRejected() throws Exception {mvc.perform(post("/api/h5/c/order/ORDER-1/refund").header("Authorization","Bearer test-token").contentType(MediaType.APPLICATION_JSON).content("{\"requestKey\":123,\"reason\":true}")).andExpect(jsonPath("$.code").value(500));verifyNoInteractions(applications);}
    @Test void statusApiPassesOptionalExactKeyWithoutDispatching() throws Exception {when(queries.customer(argThat(u -> u != null && user.getMemberId().equals(u.getMemberId())),eq("ORDER-1"),eq(key))).thenReturn(new RefundQueryService.Summary("ORDER-1","REFUNDING",receipt,receipt,false));mvc.perform(get("/api/h5/c/order/ORDER-1/refund").param("requestKey",key).header("Authorization","Bearer test-token")).andExpect(jsonPath("$.data.requested.refundNo").value("RF-1")).andExpect(jsonPath("$.data.canApply").value(false));verifyNoInteractions(applications);assertNull(H5UserContext.get());}
    @Test void directCallStillRequiresAuthenticatedContext(){assertThrows(ServiceException.class,()->controller.apply("ORDER-1",Map.of("requestKey",key,"reason","退款")));verifyNoInteractions(applications);}

    class QueryFixture {
        final GasMemberMapper members=mock(GasMemberMapper.class);final GasOrderMapper orders=mock(GasOrderMapper.class);final GasRefundMapper refunds=mock(GasRefundMapper.class);
        final RefundQueryService service=new RefundQueryService(members,orders,refunds);final GasMember member=new GasMember();final GasOrder order=new GasOrder();
        final GasRefund row=GasRefund.intent(new RefundRequest("RF-1",1,2,3,"M-3","PAY-1","CH-1",8800,8800,"CNY","退款"),key,"CUSTOMER",30,30,10,20,"member:30");
        QueryFixture(){ReflectionTestUtils.setField(service,"identities",mock(H5IdentitySessions.class));member.setMemberId(30L);member.setStatus("0");member.setPhone("test-bound");when(members.selectMemberById(30L)).thenReturn(member);order.setOrderId(1L);order.setOrderNo("ORDER-1");order.setMemberId(30L);order.setBuyerId(10L);order.setStationId(20L);order.setStatus("PAID");order.setRefundedAmount(BigDecimal.ZERO);when(orders.selectOrderByNo("ORDER-1")).thenReturn(order);row.setRefundId(9L);}
    }
    @Test void queryRejectsOtherMembersOrderBeforeReadingRefunds(){var f=new QueryFixture();f.order.setMemberId(99L);assertThrows(ServiceException.class,()->f.service.customer(user,"ORDER-1",null));verifyNoInteractions(f.refunds);}
    @Test void queryReloadsDisabledMemberInsteadOfTrustingToken(){var f=new QueryFixture();f.member.setStatus("1");assertThrows(ServiceException.class,()->f.service.customer(user,"ORDER-1",null));verifyNoInteractions(f.orders,f.refunds);}
    @Test void queryDoesNotTreatMissingKeyAsPermissionToReplaceAnInflightRequest(){var f=new QueryFixture();f.order.setStatus("REFUNDING");when(f.refunds.latestForOrder(1)).thenReturn(f.row);var result=f.service.customer(user,"ORDER-1",key);assertNull(result.requested());assertNotNull(result.latest());assertFalse(result.canApply());}
    @Test void keyLookupIsScopedToAuthenticatedActor(){var f=new QueryFixture();when(f.refunds.findRequest("CUSTOMER",30,key)).thenReturn(f.row);assertEquals("RF-1",f.service.customer(user,"ORDER-1",key).requested().refundNo());verify(f.refunds).findRequest("CUSTOMER",30,key);}
    @Test void crossOrderRequestedRecordCannotLeak(){var f=new QueryFixture();f.row.setOrderId(99L);when(f.refunds.findRequest("CUSTOMER",30,key)).thenReturn(f.row);assertThrows(ServiceException.class,()->f.service.customer(user,"ORDER-1",key));}
    @Test void holdAnywhereInHistoryBlocksUiApplyHint(){var f=new QueryFixture();when(f.refunds.blockingForOrder(1)).thenReturn(1);assertFalse(f.service.customer(user,"ORDER-1",null).canApply());}
    @Test void heldAndCurrentOrderStatusAreBothExposed(){var f=new QueryFixture();f.row.setReviewRequired(1);f.row.setStatus("FAILED");f.order.setStatus("REFUNDING");when(f.refunds.latestForOrder(1)).thenReturn(f.row);var result=f.service.customer(user,"ORDER-1",null);assertTrue(result.latest().reviewRequired());assertEquals("REFUNDING",result.orderStatus());assertFalse(result.canApply());}
    @Test void queryUsesReadCommittedForLiveIdentityCheck(){var a=RefundQueryService.class.getAnnotation(org.springframework.transaction.annotation.Transactional.class);assertFalse(a.readOnly());assertEquals(org.springframework.transaction.annotation.Isolation.READ_COMMITTED,a.isolation());}

    @Test void taskDistinguishesClaimsFromMoneyAndContinuesAfterAnItemFailure(){var refunds=mock(GasRefundMapper.class);var dispatcher=mock(RefundDispatcher.class);var task=new GasRefundTask(refunds,dispatcher);when(refunds.dueIds()).thenReturn(List.of(1L,2L,3L,4L));when(dispatcher.dispatch(1)).thenReturn(new RefundDispatcher.Result(false,null,null));when(dispatcher.dispatch(2)).thenReturn(new RefundDispatcher.Result(true,Outcome.PROCESSING,null));when(dispatcher.dispatch(3)).thenThrow(new ServiceException("fixture metadata failure"));when(dispatcher.dispatch(4)).thenReturn(new RefundDispatcher.Result(true,null,Failure.TRANSPORT_UNCERTAIN));assertEquals(new GasRefundTask.Batch(4,2,2),task.retry());verify(dispatcher).dispatch(4);}
    @Test void scanFailureDoesNotPretendJobSucceededOrExposeRawError(){var refunds=mock(GasRefundMapper.class);var dispatcher=mock(RefundDispatcher.class);when(refunds.dueIds()).thenThrow(new IllegalStateException("fixture sensitive transport text"));var failure=assertThrows(ServiceException.class,()->new GasRefundTask(refunds,dispatcher).retry());assertEquals("退款补偿扫描暂不可用，未派发",failure.getMessage());assertNull(failure.getCause());verifyNoInteractions(dispatcher);}
    @Test void taskRejectsOuterTransactionBeforeScanning(){var refunds=mock(GasRefundMapper.class);var dispatcher=mock(RefundDispatcher.class);TransactionSynchronizationManager.setActualTransactionActive(true);assertThrows(IllegalStateException.class,()->new GasRefundTask(refunds,dispatcher).retry());verifyNoInteractions(refunds,dispatcher);}
    @Test void taskDoesNotInstallOrEnableItself(){assertNull(GasRefundTask.class.getDeclaredMethods()[0].getAnnotation(org.springframework.scheduling.annotation.Scheduled.class));for(var method:GasRefundTask.class.getDeclaredMethods())assertNull(method.getAnnotation(org.springframework.scheduling.annotation.Scheduled.class));}
}
