package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.h5.H5User;
import com.gas.gas.mapper.*;
import com.gas.gas.pay.*;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.service.impl.*;

/** Pure customer-intent orchestration: no actual database transaction, channel or HTTP authentication. */
class GasM4RefundApplicationTest {
    final String key="a".repeat(32);
    final InventoryAccountingGate gate=mock(InventoryAccountingGate.class);
    final GasMemberMapper members=mock(GasMemberMapper.class);
    final GasOrderMapper orders=mock(GasOrderMapper.class);
    final GasPayTxnMapper payments=mock(GasPayTxnMapper.class);
    final GasBuyerMerchantMapper merchants=mock(GasBuyerMerchantMapper.class);
    final GasRefundMapper refunds=mock(GasRefundMapper.class);
    final GasOrderLogMapper logs=mock(GasOrderLogMapper.class);
    final GasRedeemVerificationMapper verifications=mock(GasRedeemVerificationMapper.class);
    final GasDynamicTokenMapper tokens=mock(GasDynamicTokenMapper.class);
    final RefundInventoryCoordinator inventory=mock(RefundInventoryCoordinator.class);
    final FixtureGateway gateway=mock(FixtureGateway.class);
    final PayGatewayRouter router=new PayGatewayRouter();
    final RefundApplicationService service=new RefundApplicationService(gate,members,orders,payments,merchants,router,refunds,logs,verifications,tokens,inventory);
    final H5User user=H5User.member("test-openid",30L,true);
    final GasOrder order=new GasOrder();
    final GasMember member=new GasMember();
    final GasPayTxn payment=new GasPayTxn();
    final GasBuyerMerchant merchant=new GasBuyerMerchant();
    @BeforeEach void setup(){
        TransactionSynchronizationManager.setActualTransactionActive(true);TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        ReflectionTestUtils.setField(service,"identities",mock(com.gas.gas.identity.H5IdentitySessions.class));
        ReflectionTestUtils.setField(router,"lakalaPayGateway",gateway);
        member.setMemberId(30L);member.setStatus("0");member.setPhone("test-bound");when(members.selectMemberById(30L)).thenReturn(member);
        order.setOrderId(1L);order.setOrderNo("ORDER-1");order.setMemberId(30L);order.setBuyerId(10L);order.setStationId(20L);order.setMerchantId(3L);order.setPayAmount(new BigDecimal("88.00"));order.setRefundedAmount(BigDecimal.ZERO);order.setStatus("PAID");when(orders.selectOrderByNoForUpdate("ORDER-1")).thenReturn(order);
        merchant.setMerchantId(3L);merchant.setBuyerId(10L);merchant.setMerchantNo("M-3");merchant.setChannel("LAKALA");merchant.setStatus("0");when(merchants.selectMerchantById(3L)).thenReturn(merchant);
        payment.setOrderId(1L);payment.setMerchantId(3L);payment.setOutTradeNo("PAY-1");payment.setChannelTradeNo("CH-1");payment.setAmount(new BigDecimal("88.00"));PaymentRouteSnapshot.capture(payment,merchant,"REAL");payment.setTxnId(2L);payment.setStatus("SUCCESS");when(payments.selectTxnsByOrderId(1L)).thenReturn(List.of(payment));
        when(refunds.lockOrderHistory(1L)).thenReturn(List.of());when(refunds.insertIntent(any())).thenAnswer(call->{GasRefund row=call.getArgument(0);row.setRefundId(9L);return 1;});when(orders.beginRefund(1L)).thenReturn(1);when(logs.insertLog(any())).thenReturn(1);
    }
    @AfterEach void clear(){try{verifyNoInteractions(gateway);}finally{TransactionSynchronizationManager.clear();}}
    RefundApplicationService.Receipt apply(){return service.applyCustomer(user,"ORDER-1",key,"退款");}
    GasRefund previous(){var r=GasRefund.intent(PaymentRouteSnapshot.refundRequest(payment,merchant,"REAL","RF-OLD","退款"),key,"CUSTOMER",30,30,10,20,"member:30");r.setRefundId(8L);return r;}
    @Test void createsIntentStatusLogAuthorizationRevocationAndInventoryHold(){var receipt=apply();assertEquals("PROCESSING",receipt.status());assertEquals("REFUNDING",receipt.orderStatus());assertEquals(new BigDecimal("88.00"),receipt.amount());assertFalse(receipt.reviewRequired());assertTrue(receipt.refundNo().matches("RF[0-9a-f]{32}"));var sequence=inOrder(refunds,orders,logs,verifications,tokens,inventory);sequence.verify(refunds).insertIntent(any());sequence.verify(orders).beginRefund(1L);sequence.verify(logs).insertLog(argThat(l->"REFUND_REQUEST".equals(l.getAction()) && "MEMBER".equals(l.getOperatorType())));sequence.verify(verifications).invalidateOrder(1L);sequence.verify(tokens).invalidateUnused("REDEEM",1L);sequence.verify(inventory).hold(1L,2L);verify(merchants).selectMerchantById(3L);verify(merchants,never()).selectMerchantByBuyerId(any());}
    @Test void originalActualPaymentAndActorAreServerDerived(){apply();verify(refunds).insertIntent(argThat(r->r.getActorId()==30L && r.getMemberId()==30L && r.getTxnId()==2L && r.getMerchantId()==3L && "CUSTOMER".equals(r.getSource()) && "member:30".equals(r.getOperator()) && r.getPaidAmount().compareTo(new BigDecimal("88.00"))==0 && r.toRequest().refundAmountFen()==8800));}
    @Test void committedIntentReplaysBeforeCheckingPaidStateWithoutRepeatingEffects(){var r=previous();order.setStatus("REFUNDING");when(refunds.lockRequest("CUSTOMER",30L,key)).thenReturn(r);assertEquals("RF-OLD",apply().refundNo());verify(refunds,never()).lockOrderHistory(anyLong());verify(refunds,never()).insertIntent(any());verifyNoInteractions(payments,merchants,logs,verifications,tokens,inventory);}
    @Test void settledRequestReplayIncludesCurrentOrderStatusAndDoesNotReopen(){var r=previous();r.setStatus("FAILED");r.setChannelStatus("FAILED_FINAL");r.setFinalizedAt(LocalDateTime.now());order.setStatus("COMPLETED");when(refunds.lockRequest("CUSTOMER",30L,key)).thenReturn(r);var result=apply();assertEquals("FAILED",result.status());assertEquals("COMPLETED",result.orderStatus());verify(orders,never()).beginRefund(any());verifyNoInteractions(inventory);}
    @Test void heldReplayExposesHoldFlagWithoutNewIntent(){var r=previous();r.setReviewRequired(1);order.setStatus("REFUNDING");when(refunds.lockRequest("CUSTOMER",30L,key)).thenReturn(r);assertTrue(apply().reviewRequired());verify(refunds,never()).insertIntent(any());}
    @Test void keyCannotChangeReason(){when(refunds.lockRequest("CUSTOMER",30L,key)).thenReturn(previous());assertThrows(IllegalArgumentException.class,()->service.applyCustomer(user,"ORDER-1",key,"不同原因"));verify(refunds,never()).lockOrderHistory(anyLong());}
    @Test void crossOrderKeyReuseIsRejectedBeforeLockingHistory(){var r=previous();r.setOrderId(99L);when(refunds.lockRequest("CUSTOMER",30L,key)).thenReturn(r);assertThrows(IllegalArgumentException.class,this::apply);verify(refunds,never()).lockOrderHistory(anyLong());}
    @Test void disabledMemberCannotUseOldJwtOrReplay(){member.setStatus("1");assertThrows(ServiceException.class,this::apply);verifyNoInteractions(refunds);verify(orders,never()).selectOrderByNoForUpdate(any());}
    @Test void unboundMemberCannotApply(){member.setPhone(null);assertThrows(ServiceException.class,this::apply);verifyNoInteractions(refunds);}
    @Test void staffCannotMasqueradeAsCustomer(){assertThrows(ServiceException.class,()->service.applyCustomer(H5User.staff("test",40L,20L,"STAFF"),"ORDER-1",key,"退款"));verifyNoInteractions(members,orders,refunds);}
    @Test void anotherMembersOrderIsRejectedBeforeRequestLookup(){order.setMemberId(99L);assertThrows(ServiceException.class,this::apply);verifyNoInteractions(refunds,payments);}
    @Test void completedOrderCannotStartRefund(){order.setStatus("COMPLETED");assertThrows(ServiceException.class,this::apply);verify(refunds,never()).insertIntent(any());}
    @Test void existingRefundAmountCannotStartAnotherFullRefund(){order.setRefundedAmount(BigDecimal.ONE);assertThrows(ServiceException.class,this::apply);verify(refunds,never()).insertIntent(any());}
    @Test void liveAttemptCannotBeBypassedWithNewKey(){when(refunds.lockOrderHistory(1L)).thenReturn(List.of(previous()));assertThrows(ServiceException.class,this::apply);verifyNoInteractions(payments);}
    @Test void reviewedFailedHistoryStillBlocksNewAttempt(){var r=previous();r.setStatus("FAILED");r.setChannelStatus("FAILED_FINAL");r.setFinalizedAt(LocalDateTime.now());r.setReviewRequired(1);when(refunds.lockOrderHistory(1L)).thenReturn(List.of(r));assertThrows(ServiceException.class,this::apply);verify(refunds,never()).insertIntent(any());}
    @Test void trustedLocallyFinalizedFailureAllowsNewAttempt(){var r=previous();r.setStatus("FAILED");r.setChannelStatus("FAILED_FINAL");r.setFinalizedAt(LocalDateTime.now());when(refunds.lockOrderHistory(1L)).thenReturn(List.of(r));assertNotEquals("RF-OLD",apply().refundNo());}
    @Test void multipleSuccessFactsCannotBeRefundedAutomatically(){when(payments.selectTxnsByOrderId(1L)).thenReturn(List.of(payment,payment));assertThrows(ServiceException.class,this::apply);verify(refunds,never()).insertIntent(any());}
    @Test void historicalPaymentWithoutRouteEvidenceIsNotGuessed(){payment.setMerchantNoSnapshot(null);assertThrows(ServiceException.class,this::apply);verify(refunds,never()).insertIntent(any());}
    @Test void changedMerchantCannotRedirectOriginalRefund(){merchant.setMerchantNo("CHANGED");assertThrows(ServiceException.class,this::apply);verify(refunds,never()).insertIntent(any());}
    @Test void changedGatewayModeCannotTurnMockPaymentIntoRealRefund(){payment.setGatewayModeSnapshot("HISTORICAL");assertThrows(ServiceException.class,this::apply);verify(refunds,never()).insertIntent(any());}
    @Test void insertFailureStopsBeforeOrderTransition(){doReturn(0).when(refunds).insertIntent(any());assertThrows(ServiceException.class,this::apply);verify(orders,never()).beginRefund(any());verifyNoInteractions(logs,inventory);}
    @Test void missingGeneratedKeyIsNotAcceptedAsSavedIntent(){doReturn(1).when(refunds).insertIntent(any());assertThrows(ServiceException.class,this::apply);verify(orders,never()).beginRefund(any());}
    @Test void orderTransitionFailureDoesNotInvalidateCredentials(){when(orders.beginRefund(1L)).thenReturn(0);assertThrows(ServiceException.class,this::apply);verifyNoInteractions(logs,verifications,tokens,inventory);}
    @Test void inventoryHoldFailureEscapesForWholeTransactionRollback(){doThrow(new ServiceException("fixture hold failure")).when(inventory).hold(1L,2L);assertThrows(ServiceException.class,this::apply);}
    @Test void malformedKeyIsRejectedBeforeReadingBusinessData(){assertThrows(ServiceException.class,()->service.applyCustomer(user,"ORDER-1","bad","退款"));verifyNoInteractions(gate,members,orders,refunds);}
    @Test void missingTransactionIsRejected(){TransactionSynchronizationManager.setActualTransactionActive(false);assertThrows(IllegalStateException.class,this::apply);verifyNoInteractions(gate,members,orders,refunds);}
    @Test void merchantLookupXmlUsesOriginalIdNotCurrentBuyer() throws Exception {var c=new Configuration();c.getTypeAliasRegistry().registerAlias("GasBuyerMerchant",GasBuyerMerchant.class);String resource="mapper/gas/GasBuyerMerchantMapper.xml";try(var input=getClass().getClassLoader().getResourceAsStream(resource)){assertNotNull(input);new XMLMapperBuilder(input,c,resource,c.getSqlFragments()).parse();}String sql=c.getMappedStatement(GasBuyerMerchantMapper.class.getName()+".selectMerchantById").getBoundSql(3L).getSql().replaceAll("\\s+"," ").trim();assertTrue(sql.endsWith("where merchant_id = ?"));assertFalse(sql.contains("limit 1"));assertNull(c.getEnvironment());}
}
