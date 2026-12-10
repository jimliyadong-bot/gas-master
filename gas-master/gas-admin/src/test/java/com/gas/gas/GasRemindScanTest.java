package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import com.gas.gas.mapper.GasInventoryAccountingMapper;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.mapper.GasPurchaseReceiptMapper;
import com.gas.gas.mapper.GasInventoryLedgerMapper;
import com.gas.gas.mapper.GasOrderMapper;
import com.gas.gas.service.InventoryAccountingFacts;
import com.gas.gas.service.impl.InventoryAccountingV2Service;
import com.gas.gas.domain.GasInventoryPool;
import com.gas.gas.domain.GasPurchaseReceipt;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.gas.gas.domain.GasRemind;
import com.gas.gas.mapper.GasInventoryPoolMapper;
import com.gas.gas.mapper.GasRemindMapper;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.impl.GasRemindServiceImpl;
import com.gas.gas.sms.ISmsSender;

class GasRemindScanTest {
    @Test void postCommitRemindersHaveAnIndependentCommitBoundary() throws Exception {
        var source = new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource();
        for (String name : List.of("onBatchRemainChanged", "checkPoolAlert")) {
            var method = name.equals("checkPoolAlert") ? GasRemindServiceImpl.class.getMethod(name, Long.class, String.class)
                    : GasRemindServiceImpl.class.getMethod(name, Long.class, String.class, List.class);
            var attribute = source.getTransactionAttribute(method, GasRemindServiceImpl.class);
            assertNotNull(attribute);
            assertEquals(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW, attribute.getPropagationBehavior());
        }
    }

    @Test void backfillReturnsEveryActuallyChangedBatchIncludingTheSupplyBatch() {
        var mapper = mock(GasInventoryAccountingMapper.class);
        var pools = mock(GasInventoryPoolMapper.class);
        var receipts = mock(GasPurchaseReceiptMapper.class);
        var service = new InventoryAccountingV2Service(
                mock(InventoryAccountingGate.class), mapper, pools, receipts,
                mock(GasInventoryLedgerMapper.class), mock(GasOrderMapper.class),
                mock(InventoryAccountingFacts.class));
        var pool = new GasInventoryPool();
        pool.setPoolId(7L); pool.setStationId(10L); pool.setBuyerId(5L); pool.setGasType("CNG");
        when(pools.selectPoolByIdForUpdate(7L)).thenReturn(pool);
        when(mapper.source(70L)).thenReturn(new GasInventoryAccountingMapper.Source(
                70L, 7L, 0L, 50L, "IN", BigDecimal.ONE));
        when(receipts.selectReceiptById(50L)).thenReturn(receipt(50L, 5L));
        var pending = new GasInventoryAccountingMapper.Pending(30L,7L,2,
                BigDecimal.valueOf(3),BigDecimal.valueOf(3),88L);
        when(mapper.lockPending(7L)).thenReturn(List.of(pending)).thenReturn(List.of());
        when(receipts.selectFifoForUpdate(10L, "CNG")).thenReturn(List.of(
                receipt(10L,1L), receipt(11L,1L), receipt(12L,2L), receipt(13L,3L)));
        when(mapper.insertAllocation(anyLong(),anyLong(),anyLong(),any(),anyString(),anyLong(),anyString())).thenReturn(1);
        when(mapper.decreasePending(anyLong(),anyLong(),any())).thenReturn(1);
        when(receipts.addConsumed(anyLong(),any())).thenReturn(1);
        assertEquals(java.util.Set.of(1L,2L,5L),service.allocateAfterSupply(7L,70L,"staff"));
        assertEquals(java.util.Set.of(5L),service.allocateAfterSupply(7L,70L,"staff"));
        verify(receipts, times(1)).selectFifoForUpdate(10L,"CNG");
        verify(receipts, never()).addConsumed(eq(13L), any());
    }

    private GasPurchaseReceipt receipt(long id, long batchId) {
        var row = new GasPurchaseReceipt();
        row.setReceiptId(id); row.setBatchId(batchId); row.setStationId(10L); row.setBuyerId(5L);
        row.setGasType("CNG"); row.setRemain(BigDecimal.ONE);
        return row;
    }

    @Test void evaluatesOnlyTouchedBatchesWithOneBalanceReadAndPreservesThresholdRounding() {
        var reminders = mock(GasRemindMapper.class);
        var service = new GasRemindServiceImpl();
        var config = mock(IGasConfigService.class);
        ReflectionTestUtils.setField(service, "remindMapper", reminders);
        ReflectionTestUtils.setField(service, "configService", config);
        when(config.selectConfigValue(anyString(), anyString())).thenAnswer(call -> call.getArgument(1));
        var ids = List.of(1L, 2L, 3L, 4L, 5L);
        when(reminders.selectBatchBalances(10L, "CNG", ids)).thenReturn(List.of(
            balance(1, "0", false, false), balance(2, "2.01", false, false),
            balance(3, "2.02", false, false), balance(4, "0", true, false), balance(5, "1", false, true)));
        service.onBatchRemainChanged(10L, "CNG", ids);
        verify(reminders).selectBatchBalances(10L, "CNG", ids);
        var saved = ArgumentCaptor.forClass(GasRemind.class);
        verify(reminders, times(2)).insertRemind(saved.capture());
        assertEquals(List.of("BATCH_EMPTY", "BATCH_NEAR_EMPTY"),
                saved.getAllValues().stream().map(GasRemind::getRemindType).toList());
        assertEquals(List.of(1L, 2L), saved.getAllValues().stream().map(GasRemind::getBatchId).toList());
        verifyNoMoreInteractions(reminders);
    }

    private GasRemindMapper.BatchBalance balance(long id, String remain, boolean empty, boolean near) {
        return new GasRemindMapper.BatchBalance(id, "fixture", 10L, 5L, new BigDecimal("10.04"),
                new BigDecimal(remain), new BigDecimal("20"), empty, near);
    }

    @Test void advancesPastIneligiblePageAndSkipsDispatchWhenDisabled() {
        var reminders = mock(GasRemindMapper.class);
        var pools = mock(GasInventoryPoolMapper.class);
        var config = mock(IGasConfigService.class);
        var tx = mock(PlatformTransactionManager.class);
        var service = new GasRemindServiceImpl();
        ReflectionTestUtils.setField(service, "remindMapper", reminders);
        ReflectionTestUtils.setField(service, "poolMapper", pools);
        ReflectionTestUtils.setField(service, "smsSender", mock(ISmsSender.class));
        ReflectionTestUtils.setField(service, "configService", config);
        ReflectionTestUtils.setField(service, "transactionTemplate", new TransactionTemplate(tx));
        var whenEmpty = Date.from(Instant.now().minus(20, ChronoUnit.DAYS));
        when(pools.selectAlertPage(0)).thenReturn(List.of());
        when(reminders.selectInvoicePage(0)).thenReturn(List.of(new GasRemindMapper.InvoiceCandidate(
                8L, "a", 3L, 5L, whenEmpty, BigDecimal.ONE, 7, 3, 1, BigDecimal.ONE,BigDecimal.TEN,true,false)));
        when(reminders.selectInvoicePage(8)).thenReturn(List.of(new GasRemindMapper.InvoiceCandidate(
                12L, "b", 3L, 5L, whenEmpty, BigDecimal.ZERO, 7, 3, 2, BigDecimal.ONE,BigDecimal.TEN,true,false)));
        when(reminders.selectInvoicePage(12)).thenReturn(List.of(
                new GasRemindMapper.InvoiceCandidate(13L,"no-receipts",3L,5L,null,BigDecimal.ZERO,7,3,1,
                        BigDecimal.TEN,BigDecimal.TEN,false,false),
                new GasRemindMapper.InvoiceCandidate(14L,"missed-empty",3L,5L,null,BigDecimal.ZERO,7,3,1,
                        BigDecimal.TEN,BigDecimal.TEN,true,false)));
        when(reminders.selectInvoicePage(14)).thenReturn(List.of());
        when(config.selectConfigValue(anyString(), anyString())).thenAnswer(call -> call.getArgument(1));
        service.scanDaily();
        var saved = ArgumentCaptor.forClass(GasRemind.class);
        verify(reminders,times(2)).insertRemind(saved.capture());
        assertEquals(List.of(12L,14L),saved.getAllValues().stream().map(GasRemind::getBatchId).toList());
        assertEquals(List.of("BATCH_UNINVOICED","BATCH_EMPTY"),saved.getAllValues().stream().map(GasRemind::getRemindType).toList());
        assertEquals(2, saved.getAllValues().get(0).getSeq());
        verify(reminders).selectInvoicePage(14);
        verify(reminders).selectInvoicePage(12);
        verify(reminders, never()).selectPendingPage(anyLong());
    }
}
