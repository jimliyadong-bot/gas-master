package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.pay.*;
import com.ruoyi.gas.pay.RefundResult.Status;
import com.ruoyi.gas.service.IGasCouponService;
import com.ruoyi.gas.service.impl.*;
import com.ruoyi.gas.service.impl.RefundSettlementService.Outcome;

/** Pure orchestration. Mocks/thread flags do not demonstrate physical commit, rollback or concurrent exclusion. */
class GasM4RefundSettlementTest {
    final GasRefundMapper refunds=mock(GasRefundMapper.class);
    final GasOrderMapper orders=mock(GasOrderMapper.class);
    final GasPayTxnMapper payments=mock(GasPayTxnMapper.class);
    final GasOrderLogMapper logs=mock(GasOrderLogMapper.class);
    final GasRedeemVerificationMapper verifications=mock(GasRedeemVerificationMapper.class);
    final GasDynamicTokenMapper tokens=mock(GasDynamicTokenMapper.class);
    final GasCouponMapper coupons=mock(GasCouponMapper.class);
    final IGasCouponService couponService=mock(IGasCouponService.class);
    final RefundInventoryCoordinator inventory=mock(RefundInventoryCoordinator.class);
    final RefundSettlementService service=new RefundSettlementService(refunds,orders,payments,logs,verifications,tokens,coupons,couponService,inventory);
    final RefundRequest request=new RefundRequest("RF-1",1,2,3,"M-3","PAY-1","CH-1",8800,8800,"CNY","退款");
    final GasRefund row=GasRefund.intent(request,"a".repeat(32),"CUSTOMER",30,30,10,20,"member:30");
    final GasOrder order=new GasOrder();
    final GasPayTxn payment=new GasPayTxn();
    @BeforeEach void setup(){
        TransactionSynchronizationManager.setActualTransactionActive(true);TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        row.setRefundId(9L);when(refunds.find(9L)).thenReturn(row);when(refunds.lock(9L)).thenReturn(row);
        order.setOrderId(1L);order.setMemberId(30L);order.setBuyerId(10L);order.setStationId(20L);order.setMerchantId(3L);order.setPayAmount(new BigDecimal("88.00"));order.setRefundedAmount(BigDecimal.ZERO);order.setStatus("REFUNDING");
        when(orders.selectOrderByIdForUpdate(1L)).thenReturn(order);
        payment.setTxnId(2L);payment.setOrderId(1L);payment.setMerchantId(3L);payment.setStatus("SUCCESS");payment.setAmount(new BigDecimal("88.00"));payment.setOutTradeNo("PAY-1");payment.setChannelTradeNo("CH-1");
        payment.setMerchantNoSnapshot("M-3");payment.setMerchantChannelSnapshot("LAKALA");payment.setCurrencySnapshot("CNY");payment.setGatewayModeSnapshot("MOCK");when(payments.selectTxnsByOrderId(1L)).thenReturn(List.of(payment));
        when(refunds.recordObservation(anyLong(),anyLong(),anyString(),nullable(String.class))).thenReturn(1);
        when(refunds.appendEvent(anyString(),eq(9L),eq(1L),anyString(),anyString(),nullable(String.class),nullable(String.class))).thenReturn(1);
        when(refunds.finalizeSuccess(anyLong(),anyLong())).thenReturn(1);when(refunds.finalizeFailure(anyLong(),anyLong())).thenReturn(1);when(refunds.holdOrder(1L)).thenReturn(1);
        when(orders.finishRefund(eq(1L),any())).thenReturn(1);when(orders.restoreAfterRefundFailure(1L)).thenReturn(1);when(orders.holdPaidForRefundConflict(1L)).thenReturn(1);when(logs.insertLog(any())).thenReturn(1);
    }
    @AfterEach void clear(){TransactionSynchronizationManager.clear();}
    RefundResult result(Status status,String receipt){return new RefundResult(request,status,receipt);}
    void channel(Status status){row.setChannelStatus(status.name());row.setChannelRefundNo(status==Status.SUCCESS?"RCPT-1":null);}
    void finalized(String status){row.setStatus(status);row.setFinalizedAt(LocalDateTime.of(2026,1,1,0,0));channel("SUCCESS".equals(status)?Status.SUCCESS:Status.FAILED_FINAL);if("SUCCESS".equals(status))row.setRefundedAt(row.getFinalizedAt());}
    GasCoupon coupon(){order.setCouponId(7L);var c=new GasCoupon();c.setCouponId(7L);c.setMemberId(30L);c.setBuyerId(10L);c.setUsedOrderId(1L);c.setStatus("USED");c.setExpireAt(new Date(0));when(coupons.selectCouponByIdForUpdate(7L)).thenReturn(c);when(couponService.release(7L,1L)).thenReturn(1);return c;}
    @Test void observationPersistsEvidenceButDoesNotSettleResources(){assertEquals(Outcome.READY,service.observe(9L,result(Status.SUCCESS,"RCPT-1")));verify(refunds).recordObservation(9L,0L,"SUCCESS","RCPT-1");verifyNoInteractions(inventory,couponService,logs);verify(orders,never()).finishRefund(any(),any());}
    @Test void unknownIsNotFailureAndDoesNotRestorePaid(){assertEquals(Outcome.PROCESSING,service.observe(9L,result(Status.UNKNOWN,null)));verify(orders,never()).restoreAfterRefundFailure(any());verifyNoInteractions(inventory);}
    @Test void rawUnknownWithReceiptPreservesProcessingWhileLearningEvidence(){channel(Status.PROCESSING);assertEquals(Outcome.PROCESSING,service.observe(9L,result(Status.UNKNOWN,"RCPT-1")));verify(refunds).recordObservation(9L,0L,"PROCESSING","RCPT-1");}
    @Test void settledFailureStillLearnsMissingReceipt(){finalized("FAILED");order.setStatus("PAID");assertEquals(Outcome.FAILED,service.observe(9L,result(Status.FAILED_FINAL,"RCPT-1")));verify(refunds).recordObservation(9L,0L,"FAILED_FINAL","RCPT-1");verify(orders,never()).restoreAfterRefundFailure(any());}
    @Test void conflictingLateSuccessFreezesPaidAndPreservesEvidenceWithoutThrowing(){finalized("FAILED");order.setStatus("PAID");assertEquals(Outcome.HELD,service.observe(9L,result(Status.SUCCESS,"RCPT-1")));verify(refunds).appendEvent(anyString(),eq(9L),eq(1L),eq("CONFLICT"),eq("SUCCESS"),eq("RCPT-1"),eq("EVIDENCE_CONFLICT"));verify(refunds).holdOrder(1L);verify(orders).holdPaidForRefundConflict(1L);verify(logs).insertLog(argThat(l->"PAID".equals(l.getFromStatus()) && "REFUNDING".equals(l.getToStatus())));verify(verifications).invalidateOrder(1L);verify(tokens).invalidateUnused("REDEEM",1L);verifyNoInteractions(inventory,couponService);}
    @Test void conflictingReceiptNeverOverwritesStoredReceipt(){channel(Status.SUCCESS);assertEquals(Outcome.HELD,service.observe(9L,result(Status.SUCCESS,"RCPT-2")));verify(refunds,never()).recordObservation(anyLong(),anyLong(),anyString(),any());assertEquals("RCPT-1",row.getChannelRefundNo());}
    @Test void conflictNeverRewindsCompletedOrder(){finalized("FAILED");order.setStatus("COMPLETED");assertEquals(Outcome.HELD,service.observe(9L,result(Status.SUCCESS,"RCPT-1")));verify(orders,never()).holdPaidForRefundConflict(any());verifyNoInteractions(inventory,couponService);}
    @Test void unrelatedRequestIsRejectedBeforeAuditOrMutation(){var other=new RefundRequest("RF-2",1,2,3,"M-3","PAY-1","CH-1",8800,8800,"CNY","退款");assertThrows(IllegalArgumentException.class,()->service.observe(9L,new RefundResult(other,Status.SUCCESS,"RCPT-1")));verify(refunds,never()).appendEvent(any(),anyLong(),anyLong(),any(),any(),any(),any());}
    @Test void zeroObservationUpdateCannotPretendSuccess(){when(refunds.recordObservation(anyLong(),anyLong(),anyString(),nullable(String.class))).thenReturn(0);assertThrows(ServiceException.class,()->service.observe(9L,result(Status.SUCCESS,"RCPT-1")));verifyNoInteractions(inventory);}
    @Test void evidenceInsertFailurePropagatesRatherThanReportingObserved(){when(refunds.appendEvent(anyString(),eq(9L),eq(1L),anyString(),anyString(),nullable(String.class),nullable(String.class))).thenReturn(0);assertThrows(ServiceException.class,()->service.observe(9L,result(Status.SUCCESS,"RCPT-1")));verify(refunds,never()).recordObservation(anyLong(),anyLong(),anyString(),any());}
    @Test void successSettlesOrderInventoryCouponLogAndAuthorization(){channel(Status.SUCCESS);coupon();assertEquals(Outcome.SUCCESS,service.settle(9L));var sequence=inOrder(orders,inventory,couponService,logs,verifications,tokens,refunds);sequence.verify(orders).finishRefund(1L,new BigDecimal("88.00"));sequence.verify(inventory).finishSuccess(1L,2L,"refund:9");sequence.verify(couponService).release(7L,1L);sequence.verify(logs).insertLog(any());sequence.verify(verifications).invalidateOrder(1L);sequence.verify(tokens).invalidateUnused("REDEEM",1L);sequence.verify(refunds).finalizeSuccess(9L,0L);}
    @Test void failureRestoresPaidAndTaskButDoesNotReturnCoupon(){channel(Status.FAILED_FINAL);order.setCouponId(7L);assertEquals(Outcome.FAILED,service.settle(9L));verify(orders).restoreAfterRefundFailure(1L);verify(inventory).resumeAfterFailure(1L,2L);verifyNoInteractions(coupons,couponService);verify(logs).insertLog(argThat(l->"REFUND_FAILED".equals(l.getAction()) && "PAID".equals(l.getToStatus())));verify(verifications).invalidateOrder(1L);verify(tokens).invalidateUnused("REDEEM",1L);verify(refunds).finalizeFailure(9L,0L);}
    @Test void processingDoesNotReleaseAnything(){channel(Status.PROCESSING);assertEquals(Outcome.PROCESSING,service.settle(9L));verifyNoInteractions(payments,inventory,coupons,couponService,logs);}
    @Test void duplicateSuccessDoesNotReleaseCouponThatMayNowBelongToAnotherOrder(){finalized("SUCCESS");order.setStatus("REFUNDED");order.setRefundedAmount(new BigDecimal("88.00"));order.setCouponId(7L);assertEquals(Outcome.SUCCESS,service.settle(9L));verifyNoInteractions(inventory,coupons,couponService,logs);verify(refunds,never()).finalizeSuccess(anyLong(),anyLong());}
    @Test void oldFailedAttemptCannotReopenOrderAfterLaterRedemption(){finalized("FAILED");order.setStatus("COMPLETED");assertEquals(Outcome.FAILED,service.settle(9L));verifyNoInteractions(inventory,couponService,logs);verify(orders,never()).restoreAfterRefundFailure(any());}
    @Test void heldAttemptDoesNotSettleEvenWithChannelSuccess(){channel(Status.SUCCESS);row.setReviewRequired(1);assertEquals(Outcome.HELD,service.settle(9L));verifyNoInteractions(inventory,couponService);verify(refunds,never()).finalizeSuccess(anyLong(),anyLong());}
    @Test void orderStateConflictKeepsChannelEvidenceButDoesNotRelease(){channel(Status.SUCCESS);order.setStatus("COMPLETED");assertEquals(Outcome.HELD,service.settle(9L));verify(refunds).holdOrder(1L);verifyNoInteractions(inventory,couponService);verify(orders,never()).finishRefund(any(),any());}
    @Test void zeroOrderTransitionPreventsAllResourceEffects(){channel(Status.SUCCESS);when(orders.finishRefund(eq(1L),any())).thenReturn(0);assertThrows(ServiceException.class,()->service.settle(9L));verifyNoInteractions(inventory,couponService,logs);}
    @Test void inventoryFailurePropagatesAndCannotReleaseRefundSlot(){channel(Status.SUCCESS);doThrow(new ServiceException("fixture inventory failure")).when(inventory).finishSuccess(1L,2L,"refund:9");assertThrows(ServiceException.class,()->service.settle(9L));verifyNoInteractions(couponService,logs);verify(refunds,never()).finalizeSuccess(anyLong(),anyLong());}
    @Test void couponOwnershipMismatchCannotReleaseAnotherMembersCoupon(){channel(Status.SUCCESS);coupon().setMemberId(99L);assertThrows(ServiceException.class,()->service.settle(9L));verifyNoInteractions(couponService);verify(refunds,never()).finalizeSuccess(anyLong(),anyLong());}
    @Test void zeroCouponReleasePropagates(){channel(Status.SUCCESS);coupon();when(couponService.release(7L,1L)).thenReturn(0);assertThrows(ServiceException.class,()->service.settle(9L));verify(refunds,never()).finalizeSuccess(anyLong(),anyLong());}
    @Test void logFailurePropagatesAndDoesNotFinalize(){channel(Status.FAILED_FINAL);when(logs.insertLog(any())).thenReturn(0);assertThrows(ServiceException.class,()->service.settle(9L));verify(refunds,never()).finalizeFailure(anyLong(),anyLong());}
    @Test void finalCasFailureIsNotReportedAsSettled(){channel(Status.SUCCESS);when(refunds.finalizeSuccess(9L,0L)).thenReturn(0);assertThrows(ServiceException.class,()->service.settle(9L));}
    @Test void observationRevisionIncrementIsUsedByLaterSettlement(){service.observe(9L,result(Status.SUCCESS,"RCPT-1"));assertEquals(1L,row.getRevision());assertEquals(Outcome.SUCCESS,service.settle(9L));verify(refunds).finalizeSuccess(9L,1L);}
    @Test void duplicateSuccessfulPaymentsBlockSettlement(){channel(Status.SUCCESS);when(payments.selectTxnsByOrderId(1L)).thenReturn(List.of(payment,payment));assertThrows(ServiceException.class,()->service.settle(9L));verify(orders,never()).finishRefund(any(),any());}
    @Test void mutatedOriginalPaymentSnapshotBlocksSettlement(){channel(Status.SUCCESS);payment.setMerchantNoSnapshot("DIFFERENT");assertThrows(ServiceException.class,()->service.settle(9L));verifyNoInteractions(inventory,couponService);}
    @Test void inconsistentPaidOrderWithNonzeroRefundStillFreezesWithoutMoneyChanges(){finalized("SUCCESS");order.setStatus("PAID");order.setRefundedAmount(new BigDecimal("88.00"));assertEquals(Outcome.HELD,service.settle(9L));verify(orders).holdPaidForRefundConflict(1L);verifyNoInteractions(inventory,couponService);}
    @Test void refundedStatusWithWrongRefundTotalIsNotReturnedAsSuccessfulReceipt(){finalized("SUCCESS");order.setStatus("REFUNDED");assertEquals(Outcome.HELD,service.settle(9L));verify(refunds).holdOrder(1L);verifyNoInteractions(inventory,couponService);}
    @Test void missingTransactionFailsBeforeLookup(){TransactionSynchronizationManager.setActualTransactionActive(false);assertThrows(IllegalStateException.class,()->service.settle(9L));verifyNoInteractions(refunds,orders);}
    @Test void springContractDeclaresIndependentRcTransactions(){var annotation=RefundSettlementService.class.getAnnotation(Transactional.class);assertEquals(Propagation.REQUIRES_NEW,annotation.propagation());assertEquals(Isolation.READ_COMMITTED,annotation.isolation());assertTrue(Arrays.asList(annotation.rollbackFor()).contains(Exception.class));}
    @Test void couponReleaseUsesOneStatementStableExpiryInstant() throws Exception {
        var c=new Configuration();c.getTypeAliasRegistry().registerAlias("GasCoupon",GasCoupon.class);String resource="mapper/gas/GasCouponMapper.xml";
        try(var input=getClass().getClassLoader().getResourceAsStream(resource)){assertNotNull(input);new XMLMapperBuilder(input,c,resource,c.getSqlFragments()).parse();}
        String sql=c.getMappedStatement(GasCouponMapper.class.getName()+".release").getBoundSql(Map.of()).getSql().replaceAll("\\s+"," ");
        assertEquals(3,sql.split("now\\(\\)",-1).length-1);assertFalse(sql.contains("sysdate"));assertTrue(sql.contains("then 'UNUSED' else 'EXPIRED'"));assertTrue(sql.contains("else used_order_id end"));assertTrue(sql.contains("used_order_id=? and status='USED'"));assertNull(c.getEnvironment());
    }
}
