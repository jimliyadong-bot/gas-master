package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.mapper.*;
import com.gas.gas.mapper.GasInventoryAccountingMapper.*;
import com.gas.gas.service.*;
import com.gas.gas.service.impl.*;

/** Pure orchestration only. Thread-local transaction flags are fixtures, not real commits/rollback/locks. */
class GasM4RefundInventoryTest {
    final InventoryAccountingGate gate=mock(InventoryAccountingGate.class);
    final GasOrderMapper orders=mock(GasOrderMapper.class);
    final GasInventoryAccountingMapper accounting=mock(GasInventoryAccountingMapper.class);
    final GasInventoryPoolMapper pools=mock(GasInventoryPoolMapper.class);
    final GasInventoryLedgerMapper ledgers=mock(GasInventoryLedgerMapper.class);
    final GasOrder order=new GasOrder();
    final GasInventoryPool pool=new GasInventoryPool();
    final InventoryAccountingFacts facts=new InventoryAccountingFacts(accounting,orders);
    final InventoryAccountingV2Service inventory=spy(new InventoryAccountingV2Service(gate,accounting,pools,mock(GasPurchaseReceiptMapper.class),ledgers,orders,facts));
    final RefundInventoryCoordinator bridge=new RefundInventoryCoordinator(gate,orders,accounting,pools,ledgers,facts,inventory);
    static BigDecimal n(String s){return new BigDecimal(s);}
    @BeforeEach void setup(){
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        order.setOrderId(1L);order.setStationId(2L);order.setBuyerId(3L);order.setMerchantId(4L);order.setGasType("CNG");
        order.setOrderAmount(n("100"));order.setUnitPrice(n("2"));order.setEstVolume(n("50"));order.setPayAmount(n("88"));order.setStatus("REFUNDING");
        pool.setPoolId(5L);pool.setStationId(2L);pool.setBuyerId(3L);pool.setGasType("CNG");pool.setReserved(n("60"));
        when(orders.selectOrderByIdForUpdate(1L)).thenReturn(order);when(pools.selectPoolForUpdate(2L,"CNG")).thenReturn(pool);
        when(orders.hasVerifiedPayment(1L)).thenReturn(true);
        when(accounting.lockSuccessfulPayments(1L)).thenReturn(List.of(new Payment(6L,1L,4L,n("88"))));
        task("PENDING");when(accounting.pauseTaskForRefund(1L)).thenReturn(1);when(accounting.resumeTaskAfterRefund(1L)).thenReturn(1);
        when(accounting.taskState(eq(1L),anyString())).thenReturn(1);
        when(accounting.source(100L)).thenReturn(new Source(100L,5L,1L,0L,"RESERVE",n("50")));
        when(ledgers.insertLedger(any())).thenAnswer(call->{GasInventoryLedger row=call.getArgument(0);row.setLedgerId(900L);return 1;});
        when(accounting.releaseReservation(1L,5L,900L)).thenReturn(1);when(pools.addReserved(eq(5L),any())).thenReturn(1);
    }
    @AfterEach void clear(){TransactionSynchronizationManager.clear();}
    void task(String status){when(accounting.lockTask(1L)).thenReturn(new Task(1L,5L,6L,n("50"),status,0));}
    void activeReservation(){task("DONE");when(accounting.lockReservation(1L)).thenReturn(new Reservation(1L,5L,n("50"),n("0"),100L,2,null,null));when(ledgers.countByOrder(1L,"RESERVE")).thenReturn(1);}
    @Test void pendingReservationIsPausedWithRefundProvenance(){bridge.hold(1L,6L);verify(accounting).pauseTaskForRefund(1L);verifyNoInteractions(inventory);verify(pools,never()).addReserved(any(),any());verify(ledgers,never()).insertLedger(any());}
    @Test void existingReservationIsKeptDuringRefund(){activeReservation();bridge.hold(1L,6L);verifyNoInteractions(inventory);verify(accounting,never()).pauseTaskForRefund(any());verify(pools,never()).addReserved(any(),any());}
    @Test void unrelatedPauseIsNotRelabelled(){task("PAUSED");when(accounting.taskErrorCode(1L)).thenReturn("INCONSISTENT_FACT");bridge.hold(1L,6L);verify(accounting,never()).pauseTaskForRefund(any());verify(accounting,never()).taskState(any(),any());}
    @Test void trustedFailureResumesOnlyRefundPausedTask(){order.setStatus("PAID");task("PAUSED");when(accounting.taskErrorCode(1L)).thenReturn("REFUND_HOLD");bridge.resumeAfterFailure(1L,6L);verify(accounting).resumeTaskAfterRefund(1L);verify(ledgers,never()).insertLedger(any());verifyNoInteractions(inventory);}
    @Test void failureDoesNotResumeCorruptionPause(){order.setStatus("PAID");task("PAUSED");when(accounting.taskErrorCode(1L)).thenReturn("INCONSISTENT_FACT");bridge.resumeAfterFailure(1L,6L);verify(accounting,never()).resumeTaskAfterRefund(any());verify(accounting,never()).taskState(any(),any());}
    @Test void failureDoesNotGuessOldUnlabelledPause(){order.setStatus("PAID");task("PAUSED");bridge.resumeAfterFailure(1L,6L);verify(accounting,never()).resumeTaskAfterRefund(any());}
    @Test void failureLeavesAlreadyPendingTaskEligible(){order.setStatus("PAID");bridge.resumeAfterFailure(1L,6L);verify(accounting,never()).resumeTaskAfterRefund(any());verifyNoInteractions(inventory);}
    @Test void successfulRefundBeforeReservationCancelsWithoutInventingRelease(){order.setStatus("REFUNDED");task("PAUSED");bridge.finishSuccess(1L,6L,"refund:1");verify(accounting).taskState(1L,"CANCELLED");verifyNoInteractions(inventory);verify(pools,never()).addReserved(any(),any());verify(ledgers,never()).insertLedger(any());}
    @Test void successReleasesOriginalEstimatedQuantityNotDiscountedPayment(){order.setStatus("REFUNDED");activeReservation();bridge.finishSuccess(1L,6L,"refund:1");verify(inventory).release(1L,n("50"),"refund:1");verify(pools).addReserved(5L,n("-50"));verify(accounting).taskState(1L,"CANCELLED");verify(ledgers).insertLedger(argThat(row->"RELEASE".equals(row.getBizType()) && row.getQty().compareTo(n("50"))==0));}
    @Test void alreadyReleasedReservationIsValidatedWithoutSecondLedger(){order.setStatus("REFUNDED");activeReservation();task("CANCELLED");pool.setReserved(n("10"));when(accounting.lockReservation(1L)).thenReturn(new Reservation(1L,5L,n("50"),n("50"),100L,2,"RELEASE",900L));when(accounting.source(900L)).thenReturn(new Source(900L,5L,1L,0L,"RELEASE",n("50")));when(accounting.released(1L,5L)).thenReturn(n("50"));when(ledgers.countByOrder(1L,"RELEASE")).thenReturn(1);bridge.finishSuccess(1L,6L,"refund:1");verify(ledgers,never()).insertLedger(any());verify(pools,never()).addReserved(any(),any());verify(accounting,never()).taskState(any(),any());}
    @Test void cancelledNoReservationIsIdempotent(){order.setStatus("REFUNDED");task("CANCELLED");bridge.finishSuccess(1L,6L,"refund:1");verify(accounting,never()).taskState(any(),any());verifyNoInteractions(inventory);}
    @Test void missingReservationWithOrphanReserveLedgerCannotPretendNothingWasReserved(){order.setStatus("REFUNDED");when(ledgers.countByOrder(1L,"RESERVE")).thenReturn(1);assertThrows(ServiceException.class,()->bridge.finishSuccess(1L,6L,"refund:1"));verifyNoInteractions(inventory);verify(accounting,never()).taskState(any(),any());}
    @Test void existingConsumptionBlocksRefundAccounting(){order.setStatus("REFUNDED");when(accounting.countConsumption(1L)).thenReturn(1);assertThrows(ServiceException.class,()->bridge.finishSuccess(1L,6L,"refund:1"));verifyNoInteractions(inventory);}
    @Test void completedOrderCannotEnterRefundBridge(){order.setStatus("COMPLETED");assertThrows(ServiceException.class,()->bridge.hold(1L,6L));verify(accounting,never()).lockSuccessfulPayments(any());}
    @Test void wrongPaymentCannotReleaseReservation(){order.setStatus("REFUNDED");assertThrows(ServiceException.class,()->bridge.finishSuccess(1L,7L,"refund:1"));verifyNoInteractions(inventory);}
    @Test void multipleSuccessfulPaymentsFailClosed(){when(accounting.lockSuccessfulPayments(1L)).thenReturn(List.of(new Payment(6L,1L,4L,n("88")),new Payment(7L,1L,4L,n("88"))));assertThrows(ServiceException.class,()->bridge.hold(1L,6L));}
    @Test void crossStationPoolCannotBeUsed(){pool.setStationId(99L);assertThrows(ServiceException.class,()->bridge.hold(1L,6L));verify(accounting,never()).pauseTaskForRefund(any());}
    @Test void corruptedExpectedQuantityIsNotCorrected(){order.setEstVolume(n("44"));assertThrows(ServiceException.class,()->bridge.hold(1L,6L));verify(accounting,never()).pauseTaskForRefund(any());}
    @Test void doneTaskWithoutReservationIsNotSilentlyPaused(){task("DONE");assertThrows(ServiceException.class,()->bridge.hold(1L,6L));verify(accounting,never()).pauseTaskForRefund(any());}
    @Test void endedReservationCannotReturnToPaid(){order.setStatus("PAID");activeReservation();when(accounting.lockReservation(1L)).thenReturn(new Reservation(1L,5L,n("50"),n("50"),100L,2,"RELEASE",900L));assertThrows(ServiceException.class,()->bridge.resumeAfterFailure(1L,6L));}
    @Test void zeroRowPauseIsAnErrorNotSuccess(){when(accounting.pauseTaskForRefund(1L)).thenReturn(0);assertThrows(ServiceException.class,()->bridge.hold(1L,6L));}
    @Test void zeroRowResumeIsAnErrorNotSuccess(){order.setStatus("PAID");task("PAUSED");when(accounting.taskErrorCode(1L)).thenReturn("REFUND_HOLD");when(accounting.resumeTaskAfterRefund(1L)).thenReturn(0);assertThrows(ServiceException.class,()->bridge.resumeAfterFailure(1L,6L));}
    @Test void missingTransactionIsRejectedBeforeDatabaseAccess(){TransactionSynchronizationManager.setActualTransactionActive(false);assertThrows(IllegalStateException.class,()->bridge.hold(1L,6L));verifyNoInteractions(orders,accounting,pools,gate);}
    @Test void wrongIsolationIsRejectedBeforeDatabaseAccess(){TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);assertThrows(IllegalStateException.class,()->bridge.hold(1L,6L));verifyNoInteractions(orders,accounting,pools,gate);}
    @Test void pauseSqlCannotOverwriteAnUnrelatedPausedCause(){var c=new org.apache.ibatis.session.Configuration();c.addMapper(GasInventoryAccountingMapper.class);var sql=c.getMappedStatement(GasInventoryAccountingMapper.class.getName()+".pauseTaskForRefund").getBoundSql(1L).getSql();assertTrue(sql.contains("last_error_code='REFUND_HOLD'"));assertTrue(sql.endsWith("where order_id=? and task_status='PENDING'"));assertNull(c.getEnvironment());}
    @Test void resumeSqlRequiresBothPauseStateAndRefundProvenance(){var c=new org.apache.ibatis.session.Configuration();c.addMapper(GasInventoryAccountingMapper.class);var sql=c.getMappedStatement(GasInventoryAccountingMapper.class.getName()+".resumeTaskAfterRefund").getBoundSql(1L).getSql();assertTrue(sql.endsWith("where order_id=? and task_status='PAUSED' and last_error_code='REFUND_HOLD'"));assertNull(c.getEnvironment());}
    InventoryReservationV2Service recovery(){return new InventoryReservationV2Service(gate,accounting,orders,pools,ledgers,mock(PlatformTransactionManager.class),facts);}
    @Test void recoveryAndRefundHoldRejectUnverifiedSuccessfulRows() {
        when(orders.hasVerifiedPayment(1L)).thenReturn(false);
        assertThrows(ServiceException.class, () -> bridge.hold(1L,6L));
        order.setStatus("PAID");
        assertThrows(RuntimeException.class, () -> recovery().recoverInTransaction(1L));
        verify(accounting, never()).insertReservation(any(),any(),any(),any());
        verify(ledgers, never()).insertLedger(any());
        verifyNoInteractions(pools);
    }

    @Test void delayedM2RecoveryTagsPendingRefundHoldWithoutReserving(){recovery().recoverInTransaction(1L);verify(accounting).pauseTaskForRefund(1L);verify(accounting,never()).taskState(1L,"PAUSED");verify(ledgers,never()).insertLedger(any());}
    @Test void delayedM2RecoveryDoesNotEraseExistingRefundPauseMarker(){task("PAUSED");recovery().recoverInTransaction(1L);verify(accounting,never()).taskState(any(),any());verify(accounting,never()).pauseTaskForRefund(any());verify(ledgers,never()).insertLedger(any());}
}
