package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.gas.identity.H5Identity;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.h5.H5StationRequests.CreateBatch;
import com.gas.gas.h5.H5StationRequests.CreateReceipt;
import com.gas.gas.h5.H5User;
import com.gas.gas.h5.H5UserContext;
import com.gas.web.controller.h5.H5StationController;
import com.gas.gas.mapper.*;
import com.gas.gas.service.*;
import com.gas.gas.service.impl.*;

/** M1 纯单元测试：不启动 Spring、不加载应用配置、不连接数据库。不能替代 MySQL 并发／回滚验收。 */
class GasStationRefillUnitTest
{
    private final H5User user = H5User.identity(new H5Identity.Principal(21L, 2L, 101L, 31L,
            H5User.ROLE_STATION_ADMIN, true, "station-admin"));
    private IGasShiftService identity;
    private IGasPurchaseBatchService purchases;
    private IInventoryService inventory;
    private GasStationMapper stations;
    private GasBuyerMapper buyers;
    private GasPurchaseBatchMapper batches;
    private GasPurchaseReceiptMapper receipts;
    private GasH5StationWriteRequestMapper requests;
    private H5StationServiceImpl service;
    private ValidatorFactory validation;
    private AtomicReference<GasH5StationWriteRequest> saved;

    @BeforeEach
    void setup()
    {
        identity = mock(IGasShiftService.class); purchases = mock(IGasPurchaseBatchService.class);
        inventory = mock(IInventoryService.class); stations = mock(GasStationMapper.class);
        buyers = mock(GasBuyerMapper.class); batches = mock(GasPurchaseBatchMapper.class);
        receipts = mock(GasPurchaseReceiptMapper.class); requests = mock(GasH5StationWriteRequestMapper.class);
        validation = Validation.buildDefaultValidatorFactory();
        service = new H5StationServiceImpl(identity, purchases, inventory, stations, buyers, batches, receipts,
                mock(GasStationWriteRequestMapper.class), validation.getValidator());
        ReflectionTestUtils.setField(service, "h5Requests", requests);
        when(identity.requireWorkUser(user, true)).thenReturn(user);
        GasStation station = new GasStation(); station.setStationId(31L); station.setBuyerId(41L);
        when(stations.selectStationById(31L)).thenReturn(station);
        GasBuyer buyer = new GasBuyer(); buyer.setBuyerId(41L); buyer.setStatus("0");
        when(buyers.selectBuyerById(41L)).thenReturn(buyer);
        saved = new AtomicReference<>();
        when(requests.claim(any())).thenAnswer(call -> {
            GasH5StationWriteRequest key = call.getArgument(0);
            assertEquals(21L, key.getMemberId()); assertEquals(101L, key.getBindingId());
            assertEquals(2L, key.getAuthVersion()); assertEquals(31L, key.getStationId());
            saved.compareAndSet(null, key); return 1;
        });
        when(requests.selectForUpdate(any())).thenAnswer(call -> saved.get());
        when(requests.complete(any())).thenReturn(1);
    }

    @AfterEach void closeValidation() { validation.close(); H5UserContext.clear(); }

    @Test void rejectsNonAdminBeforeAnyBusinessAccess()
    {
        when(identity.requireWorkUser(user, true)).thenThrow(new ServiceException("仅站管"));
        assertThrows(ServiceException.class, () -> service.overview(user));
        assertThrows(ServiceException.class, () -> service.batches(user, 1, 10, null, null));
        assertThrows(ServiceException.class, () -> service.batchDetail(user, 51L));
        assertThrows(ServiceException.class, () -> service.receipts(user, 51L, 1, 10));
        assertThrows(ServiceException.class, () -> service.createBatch(user, batchInput("100")));
        assertThrows(ServiceException.class, () -> service.receive(user, 51L, receiptInput("10")));
        verifyNoInteractions(requests, purchases, inventory, batches, receipts, stations);
    }

    @Test void rejectsCrossStationDetailAndReceipt()
    {
        GasPurchaseBatch other = batch(99L);
        when(batches.selectBatchById(51L)).thenReturn(other);
        when(batches.selectBatchByIdForUpdate(51L)).thenReturn(other);
        assertThrows(ServiceException.class, () -> service.batchDetail(user, 51L));
        assertThrows(ServiceException.class, () -> service.receipts(user, 51L, 1, 10));
        assertThrows(ServiceException.class, () -> service.receive(user, 51L, receiptInput("10")));
        verify(inventory, never()).receive(any());
    }

    @Test void createsBatchWithServerStationOperatorAndNoInventoryOrShift()
    {
        when(purchases.insertBatch(any())).thenAnswer(call -> {
            GasPurchaseBatch created = call.getArgument(0);
            assertEquals(31L, created.getStationId());
            assertEquals("h5:21", created.getCreateBy());
            assertNull(created.getBuyerId(), "归属由共用采购服务从站点生成");
            assertNull(created.getPayStatus());
            created.setBatchId(51L);
            return 1;
        });
        when(batches.selectBatchById(51L)).thenReturn(batch(31L));
        assertEquals(51L, service.createBatch(user, batchInput("100")).getBatchId());
        verifyNoInteractions(inventory);
        verify(identity, never()).requireOwnActiveShift(any(), any());
        verify(identity, never()).startShift(any());
    }

    @Test void repeatedCreateReturnsOriginalAndDifferentPayloadIsRejected()
    {
        when(purchases.insertBatch(any())).thenAnswer(call -> { ((GasPurchaseBatch) call.getArgument(0)).setBatchId(51L); return 1; });
        when(batches.selectBatchById(51L)).thenReturn(batch(31L));
        service.createBatch(user, batchInput("100"));
        assertEquals(51L, service.createBatch(user, batchInput("100.00")).getBatchId());
        assertThrows(ServiceException.class, () -> service.createBatch(user, batchInput("101")));
        verify(purchases, times(1)).insertBatch(any());
    }

    @Test void repeatedReceiptReturnsOriginalWithoutSecondInventoryChange()
    {
        when(batches.selectBatchByIdForUpdate(51L)).thenReturn(batch(31L));
        GasPurchaseReceipt persisted = new GasPurchaseReceipt();
        persisted.setReceiptId(61L); persisted.setStationId(31L); persisted.setBatchId(51L);
        when(receipts.selectReceiptById(61L)).thenReturn(persisted);
        when(inventory.receive(any())).thenAnswer(call -> { GasPurchaseReceipt r = call.getArgument(0); r.setReceiptId(61L); return r; });
        assertEquals(61L, service.receive(user, 51L, receiptInput("10")).getReceiptId());
        assertEquals(61L, service.receive(user, 51L, receiptInput("10.00")).getReceiptId());
        assertThrows(ServiceException.class, () -> service.receive(user, 51L, receiptInput("11")));
        verify(inventory, times(1)).receive(any());
    }

    @Test void invalidInputCannotClaimOrWrite()
    {
        assertThrows(ServiceException.class, () -> service.createBatch(user, batchInput("-1")));
        assertThrows(ServiceException.class, () -> service.createBatch(user, batchInput("1.001")));
        assertThrows(ServiceException.class, () -> service.createBatch(user,
                new CreateBatch("valid-key", "OTHER", new Date(), BigDecimal.ONE, BigDecimal.ONE, null)));
        assertThrows(ServiceException.class, () -> service.receive(user, 51L,
                new CreateReceipt("valid-key", BigDecimal.ONE, null, null)));
        verifyNoInteractions(requests, inventory, purchases);
    }

    @Test void rejectsAmountOverflowAndRoundedZero()
    {
        assertThrows(ServiceException.class, () -> service.createBatch(user,
                new CreateBatch("valid-key", "CNG", new Date(), new BigDecimal("999999999999.99"), new BigDecimal("999999.9999"), null)));
        assertThrows(ServiceException.class, () -> service.createBatch(user,
                new CreateBatch("valid-key", "CNG", new Date(), new BigDecimal("0.01"), new BigDecimal("0.0001"), null)));
        verifyNoInteractions(requests, purchases);
    }

    @Test void receiptChecksOnlyReturnedBatchesAfterCommitAndSplitsLongAllocations() {
        var h = inventoryHarness("0");
        var reminders = mock(IGasRemindService.class);
        ReflectionTestUtils.setField(h.service, "remindService", reminders);
        var ids = java.util.stream.LongStream.rangeClosed(1,201).boxed().toList();
        when(h.accounting.allocateAfterSupply(71L,81L,"unit")).thenReturn(new java.util.LinkedHashSet<>(ids));
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            h.service.receive(incoming("1"));
            verifyNoInteractions(reminders);
            var callbacks = org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
            assertEquals(1, callbacks.size());
            callbacks.get(0).afterCommit();
            verify(reminders).onBatchRemainChanged(31L, "CNG", ids.subList(0,200));
            verify(reminders).onBatchRemainChanged(31L, "CNG", ids.subList(200,201));
            verify(reminders).checkPoolAlert(31L, "CNG");
            verifyNoMoreInteractions(reminders);
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test void failedReminderPageDoesNotSuppressOtherTouchedBatchesOrPoolAlert() {
        var h = inventoryHarness("0");
        var reminders = mock(IGasRemindService.class);
        ReflectionTestUtils.setField(h.service, "remindService", reminders);
        var ids = java.util.stream.LongStream.rangeClosed(1,201).boxed().toList();
        when(h.accounting.allocateAfterSupply(71L,81L,"unit")).thenReturn(new java.util.LinkedHashSet<>(ids));
        doThrow(new IllegalStateException("fixture")).when(reminders).onBatchRemainChanged(31L,"CNG",ids.subList(0,200));
        h.service.receive(incoming("1"));
        verify(reminders).onBatchRemainChanged(31L,"CNG",List.of(201L));
        verify(reminders).checkPoolAlert(31L,"CNG");
    }

    @Test void negativeAdjustmentTargetsOnlyItsReceiptBatch() {
        var h = inventoryHarness("0");
        var reminders = mock(IGasRemindService.class);
        ReflectionTestUtils.setField(h.service, "remindService", reminders);
        var pool = new GasInventoryPool();
        pool.setPoolId(71L); pool.setTotalIn(BigDecimal.TEN); pool.setConsumed(BigDecimal.ZERO);
        pool.setReserved(BigDecimal.ZERO); pool.setAdjusted(BigDecimal.ZERO);
        when(h.poolMapper.selectPoolForUpdate(31L,"CNG")).thenReturn(pool);
        var receipt = incoming("3");
        receipt.setStationId(31L); receipt.setGasType("CNG"); receipt.setRemain(BigDecimal.TEN);
        when(h.receiptMapper.selectReceiptByIdForUpdate(61L)).thenReturn(receipt);
        h.service.adjust(31L,"CNG",61L,BigDecimal.ONE.negate(),"盘点","unit");
        verify(reminders).onBatchRemainChanged(31L,"CNG",List.of(51L));
        verify(reminders).checkPoolAlert(31L,"CNG");
        verifyNoInteractions(h.accounting);
    }

    @Test void sharedReceiveAllowsExactlyRemainingQuota()
    {
        InventoryHarness h = inventoryHarness("60");
        GasPurchaseReceipt input = incoming("40");
        h.service.receive(input);
        verify(h.poolMapper).addTotalIn(71L, new BigDecimal("40"));
        verify(h.receiptMapper).insertReceipt(input);
        verify(h.ledgerMapper).insertLedger(argThat(l -> "IN".equals(l.getBizType()) && l.getQty().compareTo(new BigDecimal("40")) == 0));
        verify(h.accounting).allocateAfterSupply(71L,81L,"unit");
    }

    @Test void sharedReceiveRejectsOverQuotaBeforeAnyBalanceWrite()
    {
        InventoryHarness h = inventoryHarness("60");
        ServiceException error = assertThrows(ServiceException.class, () -> h.service.receive(incoming("40.01")));
        assertTrue(error.getMessage().contains("另建采购批次"));
        verify(h.receiptMapper, never()).insertReceipt(any());
        verify(h.poolMapper, never()).addTotalIn(anyLong(), any());
        verifyNoInteractions(h.ledgerMapper);
    }

    @Test void salesDoNotRestoreReceiptQuota()
    {
        InventoryHarness h = inventoryHarness("100");
        assertThrows(ServiceException.class, () -> h.service.receive(incoming("0.01")));
        verify(h.receiptMapper).sumReceivedQtyForUpdate(51L);
        verify(h.receiptMapper, never()).sumBatchRemain(anyLong());
        verify(h.receiptMapper, never()).insertReceipt(any());
    }

    @Test void batchCannotShrinkBelowReceivedAmount()
    {
        GasPurchaseBatchServiceImpl edit = new GasPurchaseBatchServiceImpl();
        ReflectionTestUtils.setField(edit, "batchMapper", batches);
        ReflectionTestUtils.setField(edit, "receiptMapper", receipts);
        GasPurchaseBatch existing = batch(31L); existing.setQty(new BigDecimal("100")); existing.setUnitPrice(BigDecimal.ONE);
        when(batches.selectBatchByIdForUpdate(51L)).thenReturn(existing);
        when(receipts.sumReceivedQtyForUpdate(51L)).thenReturn(new BigDecimal("60"));
        GasPurchaseBatch input = new GasPurchaseBatch(); input.setBatchId(51L); input.setQty(new BigDecimal("59.99"));
        assertThrows(ServiceException.class, () -> edit.updateBatch(input));
        verify(batches, never()).updateBatch(any());
    }

    @Test void mybatisRequestMappingParsesWithoutDatabase() throws Exception
    {
        Configuration configuration = new Configuration();
        configuration.getTypeAliasRegistry().registerAlias("GasH5StationWriteRequest", GasH5StationWriteRequest.class);
        String resource = "mapper/gas/GasH5StationWriteRequestMapper.xml";
        try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource))
        {
            assertNotNull(input);
            new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        assertTrue(configuration.hasStatement(GasH5StationWriteRequestMapper.class.getName() + ".claim"));
        assertTrue(configuration.hasStatement(GasH5StationWriteRequestMapper.class.getName() + ".complete"));
    }

    @Test void controllerMarksBusinessRejectionForThisAttemptAndRequestOnly()
    {
        IH5StationService target = mock(IH5StationService.class);
        H5StationController controller = new H5StationController(target);
        H5UserContext.set(user);
        CreateBatch batch = batchInput("100");
        CreateReceipt receipt = receiptInput("10");
        when(target.createBatch(user, batch)).thenThrow(new ServiceException("采购金额不合法"));
        when(target.receive(user, 51L, receipt)).thenThrow(new ServiceException("累计到货不能超过采购数量"));
        var batchError = controller.create(batch);
        var receiptError = controller.receive(51L, receipt);
        assertEquals(500, batchError.get("code"));
        assertEquals(true, batchError.get("stationWriteAttemptRejected"));
        assertEquals(batch.requestId(), batchError.get("requestId"));
        assertEquals(true, receiptError.get("stationWriteAttemptRejected"));
        assertEquals(receipt.requestId(), receiptError.get("requestId"));
    }

    @Test void controllerDoesNotAcknowledgeDatabaseOrCommitFailuresAsRejections()
    {
        IH5StationService target = mock(IH5StationService.class);
        H5StationController controller = new H5StationController(target);
        H5UserContext.set(user);
        when(target.createBatch(eq(user), any())).thenThrow(new IllegalStateException("模拟未知提交结果"));
        when(target.receive(eq(user), eq(51L), any())).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("模拟查库失败"));
        assertThrows(IllegalStateException.class, () -> controller.create(batchInput("100")));
        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                () -> controller.receive(51L, receiptInput("10")));
    }

    @Test void controllerValidationRejectionCarriesRequestIdWithoutCallingService() throws Exception
    {
        IH5StationService target = mock(IH5StationService.class);
        H5StationController controller = new H5StationController(target);
        CreateBatch input = batchInput("-1");
        var errors = new org.springframework.validation.BeanPropertyBindingResult(input, "input");
        errors.rejectValue("qty", "invalid", "数量必须大于0");
        var parameter = new org.springframework.core.MethodParameter(
                H5StationController.class.getMethod("create", CreateBatch.class), 0);
        var response = controller.invalidWrite(new org.springframework.web.bind.MethodArgumentNotValidException(parameter, errors));
        assertEquals(500, response.get("code"));
        assertEquals(true, response.get("stationWriteAttemptRejected"));
        assertEquals(input.requestId(), response.get("requestId"));
        verifyNoInteractions(target);
    }

    @Test void controllerSuccessKeepsExistingResponseContract()
    {
        IH5StationService target = mock(IH5StationService.class);
        H5StationController controller = new H5StationController(target);
        H5UserContext.set(user);
        GasPurchaseBatch result = batch(31L);
        when(target.createBatch(eq(user), any())).thenReturn(result);
        var response = controller.create(batchInput("100"));
        assertEquals(0, response.get("code"));
        assertSame(result, response.get("data"));
        assertFalse(response.containsKey("stationWriteAttemptRejected"));
    }

    private CreateBatch batchInput(String qty)
    {
        return new CreateBatch("unit-batch-0001", "CNG", new Date(1700000000000L), new BigDecimal(qty), new BigDecimal("3.0000"), "备注");
    }
    private CreateReceipt receiptInput(String qty)
    {
        return new CreateReceipt("unit-receipt-0001", new BigDecimal(qty), new Date(1700000000000L), "备注");
    }
    private GasPurchaseBatch batch(Long stationId)
    {
        GasPurchaseBatch batch = new GasPurchaseBatch(); batch.setBatchId(51L); batch.setStationId(stationId);
        batch.setBuyerId(41L); batch.setGasType("CNG"); batch.setQty(new BigDecimal("100"));
        return batch;
    }
    private GasPurchaseReceipt incoming(String qty)
    {
        GasPurchaseReceipt receipt = new GasPurchaseReceipt(); receipt.setBatchId(51L);
        receipt.setQty(new BigDecimal(qty)); receipt.setReceivedAt(new Date()); receipt.setCreateBy("unit");
        return receipt;
    }
    @Test void inactiveAccountingRejectsReceiveBeforeAnyBusinessAccess()
    {
        InventoryHarness h=inventoryHarness("0");
        doThrow(new ServiceException("inactive")).when(h.gate).requireActive();
        assertThrows(ServiceException.class,()->h.service.receive(incoming("10")));
        verifyNoInteractions(batches,h.poolMapper,h.receiptMapper,h.ledgerMapper,h.accounting);
    }
    private record InventoryHarness(InventoryServiceImpl service, GasInventoryPoolMapper poolMapper,
            GasPurchaseReceiptMapper receiptMapper, GasInventoryLedgerMapper ledgerMapper,
            InventoryAccountingV2Service accounting,InventoryAccountingGate gate) { }
    private InventoryHarness inventoryHarness(String received)
    {
        InventoryServiceImpl core = new InventoryServiceImpl();
        GasInventoryPoolMapper pools = mock(GasInventoryPoolMapper.class);
        GasPurchaseReceiptMapper rs = mock(GasPurchaseReceiptMapper.class);
        GasInventoryLedgerMapper ledger = mock(GasInventoryLedgerMapper.class);
        InventoryAccountingGate gate=mock(InventoryAccountingGate.class);
        InventoryAccountingV2Service accounting=mock(InventoryAccountingV2Service.class);
        ReflectionTestUtils.setField(core,"accountingGate",gate);
        ReflectionTestUtils.setField(core,"accountingV2",accounting);
        ReflectionTestUtils.setField(core,"accountingMapper",mock(GasInventoryAccountingMapper.class));
        ReflectionTestUtils.setField(core,"remindService",mock(IGasRemindService.class));
        when(ledger.insertLedger(any())).thenAnswer(call->{GasInventoryLedger row=call.getArgument(0);row.setLedgerId(81L);return 1;});
        ReflectionTestUtils.setField(core, "batchMapper", batches); ReflectionTestUtils.setField(core, "poolMapper", pools);
        ReflectionTestUtils.setField(core, "receiptMapper", rs); ReflectionTestUtils.setField(core, "ledgerMapper", ledger);
        when(batches.selectBatchByIdForUpdate(51L)).thenReturn(batch(31L));
        GasInventoryPool pool = new GasInventoryPool(); pool.setPoolId(71L); pool.setBuyerId(41L);
        when(pools.selectPoolForUpdate(31L, "CNG")).thenReturn(pool);
        when(rs.sumReceivedQtyForUpdate(51L)).thenReturn(new BigDecimal(received));
        when(rs.insertReceipt(any())).thenAnswer(call -> { ((GasPurchaseReceipt) call.getArgument(0)).setReceiptId(61L); return 1; });
        return new InventoryHarness(core, pools, rs, ledger,accounting,gate);
    }
}
