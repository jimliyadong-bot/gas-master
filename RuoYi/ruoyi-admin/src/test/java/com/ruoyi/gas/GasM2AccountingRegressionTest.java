package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;

import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.h5.H5User;
import com.ruoyi.gas.mapper.GasInventoryAccountingMapper;
import com.ruoyi.gas.service.impl.InventoryAccountingV2Service;
import com.ruoyi.gas.service.impl.InventoryReservationV2Service;
import com.ruoyi.gas.mapper.GasOrderMapper;
import com.ruoyi.gas.mapper.GasInventoryLedgerMapper;
import com.ruoyi.gas.mapper.GasInventoryPoolMapper;
import com.ruoyi.gas.mapper.GasOrderLogMapper;
import com.ruoyi.gas.mapper.GasPayTxnMapper;
import com.ruoyi.gas.service.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * R1 defect baseline, not migration/activation. Real local MySQL and service transactions.
 * No ACTIVE fixture, DDL, backfill or real payment channel. Expected values are PRD hand oracles.
 * Each fixture has generated IDs; orphan assertions query captured IDs, never surviving orders.
 */
@EnabledIfEnvironmentVariable(named = "GAS_ALLOW_DB_TESTS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.quartz.auto-startup=false", "spring.quartz.job-store-type=memory",
        "spring.datasource.druid.master.url=jdbc:mysql://127.0.0.1:3306/ry?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
        "gas.h5.mock-mode=true", "spring.datasource.druid.slave.enabled=false", "ruoyi.addressEnabled=false" })
class GasM2AccountingRegressionTest
{
    @org.springframework.test.context.DynamicPropertySource
    static void isolatedTarget(org.springframework.test.context.DynamicPropertyRegistry r) { GasLocalTestTarget.register(r); }
    @Autowired private DataSource datasource;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    private TransactionTemplate tx;
    @Autowired private SqlSessionTemplate sqlSession;
    @Autowired private IInventoryService inventory;
    @Autowired private IH5OrderService orders;
    @Autowired private IH5StaffService staff;
    @Autowired private IGasShiftService shifts;
    @Autowired private GasPayTxnMapper payments;
    @Autowired private GasInventoryLedgerMapper ledger;
    @MockitoSpyBean private GasInventoryPoolMapper pools;
    @MockitoSpyBean private GasOrderLogMapper logs;
    @MockitoSpyBean private InventoryAccountingGate accountingGate;
    @MockitoSpyBean private GasInventoryAccountingMapper accounting;
    @Autowired private InventoryAccountingV2Service v2;
    @Autowired private InventoryReservationV2Service reservationsV2;
    @MockitoSpyBean private GasOrderMapper orderRows;
    @MockitoSpyBean private com.ruoyi.gas.mapper.GasMemberMapper memberRows;
    @MockitoSpyBean private com.ruoyi.gas.mapper.GasPurchaseBatchMapper batchRows;
    @Autowired private IGasPurchaseBatchService batches;
    @Autowired private com.ruoyi.gas.mapper.GasInventoryTraceMapper trace;
    private boolean workersQuiescent = true;
    private final List<Fixture> fixtures = new ArrayList<>();

    @BeforeEach void approvedInactiveTargetOnly() throws Exception
    {
        tx = new TransactionTemplate(transactionManager);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        try (var c = datasource.getConnection()) {
            URI uri = URI.create(c.getMetaData().getURL().substring(5));
            assertEquals("127.0.0.1", uri.getHost());
            assertEquals(3306, uri.getPort());
            GasLocalTestTarget.assertExpected(c);
            assertEquals("LEGACY",GasLocalTestTarget.mode());
        }
        assertEquals(0L, jdbc.queryForObject("select count(*) from gas_inventory_accounting_migration", Long.class),
                "baseline only: no migration or activation may be performed by this test");
        // Only this Spring test context bypasses the activation check; database flag remains absent.
        doNothing().when(accountingGate).requireActive();
    }

    @Test void traceFiltersScopeExportsAndLaterAllocationPreserveOriginalFact() throws Exception
    {
        Fixture f=fixture(), other=fixture();
        GasOrder order=paid(f,"80"), outside=paid(other,"20");
        var request=new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            tx.executeWithoutResult(status->{
                status.setRollbackOnly();
                long firstShift=shifts.startShift(f.staff()).getShiftId();
                long otherShift=shifts.startShift(other.staff()).getShiftId();
                staff.redeem(f.staff(),verification(f,order),firstShift,bd("120"));
                staff.redeem(other.staff(),verification(other,outside),otherShift,bd("20"));
                GasConsumptionTrace filter=new GasConsumptionTrace();filter.setStationId(f.stationId);filter.setPendingOnly(true);
                var row=trace.selectConsumptions(filter).get(0);
                assertEquals(order.getOrderId(),row.getOrderId());assertEquals("m³",row.getUnit());
                decimal("120",row.getActualQty());decimal("100",row.getAllocatedQty());decimal("20",row.getPendingQty());
                Date occurred=row.getOccurredAt();
                filter.setGasType("LNG");assertTrue(trace.selectConsumptions(filter).isEmpty());filter.setGasType("CNG");
                filter.setAccountingVersion(1);assertTrue(trace.selectConsumptions(filter).isEmpty());filter.setAccountingVersion(2);
                filter.setOrderNo(outside.getOrderNo());assertTrue(trace.selectConsumptions(filter).isEmpty());filter.setOrderNo(order.getOrderNo());
                var access=mock(com.ruoyi.web.controller.gas.GasStationAccess.class);
                when(access.scopedStationId("gas:inventory:list")).thenReturn(f.stationId);
                when(access.scopedStationId("gas:inventory:list","gas:inventory:query")).thenReturn(f.stationId);
                var controller=new com.ruoyi.web.controller.gas.GasInventoryTraceController(trace,access);
                filter.setStationId(other.stationId); // Client filter intersects, never replaces authenticated scope.
                assertEquals(0,controller.list(filter).getRows().size());
                assertEquals(f.stationId,filter.getScopeStationId());
                filter.setStationId(f.stationId);
                assertEquals(1,controller.list(filter).getRows().size());
                assertThrows(com.ruoyi.common.exception.ServiceException.class,()->controller.detail(outside.getOrderId(),new org.springframework.ui.ModelMap()));
                assertThrows(com.ruoyi.common.exception.ServiceException.class,()->controller.exportAllocations(outside.getOrderId(),new org.springframework.mock.web.MockHttpServletResponse()));
                assertEquals(1,controller.allocations(order.getOrderId()).getRows().size());
                assertExportRows(response->controller.export(filter,response),1,order.getOrderNo());
                assertExportRows(response->controller.exportAllocations(order.getOrderId(),response),1,null);
                supply(f,"50");
                assertTrue(trace.selectConsumptions(filter).isEmpty()); // no longer pending
                filter.setPendingOnly(false);
                row=trace.selectConsumptions(filter).get(0);
                decimal("120",row.getActualQty());decimal("120",row.getAllocatedQty());decimal("0",row.getPendingQty());
                assertEquals(occurred,row.getOccurredAt());
                var events=trace.selectAllocations(order.getOrderId(),f.stationId);
                assertEquals(2,events.size());assertEquals("INITIAL",events.get(0).getAllocationKind());assertEquals("RECEIPT",events.get(1).getAllocationKind());
                assertEquals(occurred,events.get(1).getOccurredAt());assertNotNull(events.get(1).getSourceLedgerId());
                assertTrue(trace.selectAllocations(order.getOrderId(),other.stationId).isEmpty());
                assertExportRows(response->controller.exportAllocations(order.getOrderId(),response),2,null);
            });
        } finally { org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes(); }
    }

    private void assertExportRows(java.util.function.Consumer<jakarta.servlet.http.HttpServletResponse> export,int count,String orderNo)
    {
        var response=new org.springframework.mock.web.MockHttpServletResponse();export.accept(response);
        try(var workbook=org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(response.getContentAsByteArray()))) {
            var sheet=workbook.getSheetAt(0);assertEquals(count,sheet.getLastRowNum());
            if(orderNo!=null)assertEquals(orderNo,sheet.getRow(1).getCell(1).getStringCellValue());
        } catch(Exception e) { throw new AssertionError("export workbook verification failed",e); }
    }

    @Test void actualQuartzInvocationRecoversDurableIntentExactlyOnce() throws Exception
    {
        Fixture f=fixture();GasOrder order=unpaid(f,"30");paymentWithIntent(f,order);
        org.junit.jupiter.api.Assumptions.assumeTrue(jdbc.queryForObject(
                "select count(*) from gas_inventory_reserve_task where task_status='PENDING' and order_id<>?",Long.class,order.getOrderId())==0,
                "Quartz acceptance requires no unrelated pending tasks; never process another fixture owner's work");
        String name="M2-quartz-"+UUID.randomUUID();
        var props=new java.util.Properties();
        props.setProperty("org.quartz.scheduler.instanceName",name);
        props.setProperty("org.quartz.scheduler.skipUpdateCheck","true");
        props.setProperty("org.quartz.threadPool.threadCount","1");
        props.setProperty("org.quartz.jobStore.class","org.quartz.simpl.RAMJobStore");
        var scheduler=new org.quartz.impl.StdSchedulerFactory(props).getScheduler();
        var completed=new java.util.concurrent.CountDownLatch(1);
        scheduler.getListenerManager().addJobListener(new org.quartz.listeners.JobListenerSupport(){
            public String getName(){return name;}
            public void jobWasExecuted(org.quartz.JobExecutionContext context,org.quartz.JobExecutionException error){completed.countDown();}
        });
        var job=new com.ruoyi.quartz.domain.SysJob();job.setJobName(name);job.setJobGroup("M2_ACCEPTANCE");
        job.setInvokeTarget("gasOrderTask.recoverReservations()");
        var data=new org.quartz.JobDataMap();data.put(com.ruoyi.common.constant.ScheduleConstants.TASK_PROPERTIES,job);
        workersQuiescent=false;
        try {
            var detail=org.quartz.JobBuilder.newJob(com.ruoyi.quartz.util.QuartzJobExecution.class).withIdentity(name).usingJobData(data).build();
            scheduler.scheduleJob(detail,org.quartz.TriggerBuilder.newTrigger().withIdentity(name).startNow().build());
            scheduler.start();
            assertTrue(completed.await(20,java.util.concurrent.TimeUnit.SECONDS),"real Quartz invocation timed out");
            assertEquals("DONE",taskStatus(order));assertPool(f,"0","30","100");
            assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RESERVE'",Long.class,order.getOrderId()));
            assertEquals(1L,jdbc.queryForObject("select count(*) from sys_job_log where job_name=? and job_group='M2_ACCEPTANCE' and status='0'",Long.class,name));
            assertEquals(0,reservationsV2.recoverDue(100));
        } finally {
            scheduler.shutdown(true);workersQuiescent=true;
            jdbc.update("delete from sys_job_log where job_name=? and job_group='M2_ACCEPTANCE'",name);
        }
    }

    @Test void shortageRedeemRecordsFullConsumptionAndPending()
    {
        Fixture f = fixture();
        GasOrder order = paid(f, "80");
        long shift = shifts.startShift(f.staff()).getShiftId();
        String token = verification(f,order);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            GasOrder done = assertDoesNotThrow(() -> staff.redeem(f.staff(), token, shift, bd("120")),
                    "R1-01: stock shortage cannot reject an authorized paid redemption");
            assertEquals("COMPLETED", done.getStatus());
            assertPool(f, "120", "0", "-20");
            decimal("120", quantity("select actual_qty from gas_inventory_consumption where order_id=?", order.getOrderId()));
            decimal("20", quantity("select pending_qty from gas_inventory_consumption where order_id=?", order.getOrderId()));
            decimal("100", quantity("select coalesce(sum(qty),0) from gas_inventory_allocation where order_id=?", order.getOrderId()));
            decimal("0", quantity("select qty+adjusted-consumed from gas_purchase_receipt where receipt_id=?", f.receiptId));
        });
    }

    @ParameterizedTest @ValueSource(strings = { "20", "30", "40" })
    void consumedOrderHasNoRemainingReservation(String actual)
    {
        Fixture f = fixture();
        GasOrder order = paid(f, "30");
        long shift = shifts.startShift(f.staff()).getShiftId();
        String token = verification(f,order);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            staff.redeem(f.staff(), token, shift, bd(actual));
            assertPool(f, actual, "0", bd("100").subtract(bd(actual)).toPlainString());
            decimal("0", ledger.sumOrderReserved(order.getOrderId(), f.poolId));
        });
    }

    @Test void positiveAdjustmentCanPartiallyCoverPaidReservations()
    {
        Fixture f = fixture();
        GasOrder a = unpaid(f, "80");
        GasOrder b = unpaid(f, "80"); // Creation checks, but does not reserve.
        notify(f, a);
        notify(f, b);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            assertDoesNotThrow(() -> inventory.adjust(f.stationId, "CNG", f.receiptId, bd("10"), "M2 positive recovery", "m2-test"));
            assertPool(f, "0", "160", "110");
            decimal("-50", inventory.selectPoolByStationGas(f.stationId, "CNG").getAvailable());
        });
    }

    @Test void negativeAdjustmentStillProtectsReceiptAndPaidReservations()
    {
        Fixture f = fixture();
        paid(f, "80");
        assertThrows(com.ruoyi.common.exception.ServiceException.class,
                () -> inventory.adjust(f.stationId, "CNG", f.receiptId, bd("-101"), "M2 protection", "m2-test"));
        assertThrows(com.ruoyi.common.exception.ServiceException.class,
                () -> inventory.adjust(f.stationId, "CNG", f.receiptId, bd("-21"), "M2 protection", "m2-test"));
        assertPool(f, "0", "80", "100");
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            inventory.adjust(f.stationId, "CNG", f.receiptId, bd("-20"), "M2 exact boundary", "m2-test");
            assertPool(f, "0", "80", "80");
        });
    }

    @Test void paymentFailureLeavesDurablePendingIntent()
    {
        Fixture f = fixture();
        GasOrder order = unpaid(f, "30");
        AtomicBoolean fail = failReservationOnce(f);
        notify(f, order);
        assertFalse(fail.get(), "fault injection must actually execute");
        assertPaidWithoutReservation(f, order);
        assertEquals(1L, count("gas_inventory_reserve_task", "order_id", order.getOrderId()),
                "R1-02: successful payment must commit one durable recovery task");
        assertEquals("PENDING", jdbc.queryForObject("select task_status from gas_inventory_reserve_task where order_id=?", String.class, order.getOrderId()));
    }

    @Test void replayAfterReservationFailureRecoversExactlyOnce()
    {
        Fixture f = fixture();
        GasOrder order = unpaid(f, "30");
        AtomicBoolean fail = failReservationOnce(f);
        GasPayTxn payment = notify(f, order);
        assertFalse(fail.get());
        assertPaidWithoutReservation(f, order);
        assertEquals("success", callback(payment));
        assertEquals("success", callback(payment));
        decimal("30", quantity("select reserved from gas_inventory_pool where pool_id=?", f.poolId));
        assertEquals(1L, jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RESERVE'", Long.class, order.getOrderId()));
    }

    @Test void injectedFailureAfterLogInsertLeavesNoOrphanByCapturedOrderId()
    {
        Fixture f = fixture();
        List<Long> captured = new ArrayList<>();
        doAnswer(call -> {
            GasOrderLog entry = call.getArgument(0);
            // MyBatis mapper methods are abstract; execute the mapped statement, not callRealMethod().
            int result = sqlSession.insert("com.ruoyi.gas.mapper.GasOrderLogMapper.insertLog", entry);
            if ("CREATE".equals(entry.getAction()) && count("gas_order", "order_id", entry.getOrderId()) == 1) {
                captured.add(entry.getOrderId());
                f.orderIds.add(entry.getOrderId());
                assertEquals(1L, count("gas_order_log", "order_id", entry.getOrderId()));
                throw new IllegalStateException("M2_INJECT_AFTER_CREATE_LOG");
            }
            return result;
        }).when(logs).insertLog(any(GasOrderLog.class));
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> orders.createOrder(f.member(), f.gunId, bd("35"), null, "m2-rollback-" + f.memberId));
        assertEquals("M2_INJECT_AFTER_CREATE_LOG", error.getMessage());
        assertEquals(1, captured.size());
        long orderId = captured.get(0);
        assertEquals(0L, count("gas_order", "order_id", orderId));
        assertEquals(0L, count("gas_order_log", "order_id", orderId));
        assertEquals(0L, count("gas_inventory_ledger", "order_id", orderId));
        assertEquals(0L, count("gas_pay_txn", "order_id", orderId));
        assertPool(f, "0", "0", "100");
    }

    @Test void v2FailsClosedWithoutActiveAndRequiresCallerTransaction()
    {
        Fixture f = fixture();
        GasOrder order = paid(f, "30");
        doCallRealMethod().when(accountingGate).requireActive();
        assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,
                () -> v2.consume(order.getOrderId(), bd("40"), "m2-test"));
        assertThrows(com.ruoyi.common.exception.ServiceException.class,
                () -> tx.executeWithoutResult(status -> v2.consume(order.getOrderId(), bd("40"), "m2-test")));
        assertEquals(0L, count("gas_inventory_consumption", "order_id", order.getOrderId()));
        assertPool(f, "0", "30", "100");
    }

    @ParameterizedTest @ValueSource(strings = { "20", "30", "40", "120" })
    void v2KernelRecordsActualAndEndsOriginalReservation(String actual)
    {
        Fixture f = fixture();
        GasOrder order = paid(f, "30");
        // Test-only substitute: NO ACTIVE row and NO production activation. Real SQL/locks below.
        doNothing().when(accountingGate).requireActive();
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            mapOnlyFixtureReservation(order);
            v2.consume(order.getOrderId(), bd(actual), "m2-test");
            assertPool(f, actual, "0", bd("100").subtract(bd(actual)).toPlainString());
            decimal(actual, quantity("select actual_qty from gas_inventory_consumption where order_id=?", order.getOrderId()));
            decimal(bd(actual).subtract(bd("100")).max(BigDecimal.ZERO).toPlainString(), quantity("select pending_qty from gas_inventory_consumption where order_id=?", order.getOrderId()));
            decimal(bd(actual).min(bd("100")).toPlainString(), quantity("select coalesce(sum(qty),0) from gas_inventory_allocation where order_id=?", order.getOrderId()));
            decimal("0", ledger.sumOrderReserved(order.getOrderId(), f.poolId));
            decimal(bd("100").subtract(bd(actual)).toPlainString(), ledger.sumByPool(f.poolId));
            decimal("30", quantity("select ended_qty from gas_inventory_reservation where order_id=?", order.getOrderId()));
            assertEquals(0L, jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='CONSUME'", Long.class, order.getOrderId()));
            assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> v2.consume(order.getOrderId(), bd(actual), "m2-test"));
        });
    }

    @Test void v2SupplySettlesOldestPendingWithoutSecondDebitOrDateRewrite()
    {
        Fixture f = fixture();
        GasOrder a = unpaid(f,"80"), b = unpaid(f,"80");
        notify(f,a); notify(f,b);
        doNothing().when(accountingGate).requireActive();
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            mapOnlyFixtureReservation(a); mapOnlyFixtureReservation(b);
            v2.consume(a.getOrderId(),bd("120"),"m2-test");
            jdbc.update("update gas_order set status='COMPLETED',actual_volume=120,completed_at=sysdate() where order_id=?",a.getOrderId());
            v2.consume(b.getOrderId(),bd("15"),"m2-test");
            jdbc.update("update gas_order set status='COMPLETED',actual_volume=15,completed_at=sysdate() where order_id=?",b.getOrderId());
            Object occurred = jdbc.queryForObject("select occurred_at from gas_inventory_consumption where order_id=?",Object.class,a.getOrderId());
            long supply = supply(f,"25");
            v2.allocateAfterSupply(f.poolId,supply,"m2-test");
            assertPool(f,"135","0","-10");
            decimal("0",quantity("select pending_qty from gas_inventory_consumption where order_id=?",a.getOrderId()));
            decimal("10",quantity("select pending_qty from gas_inventory_consumption where order_id=?",b.getOrderId()));
            decimal("120",quantity("select sum(qty) from gas_inventory_allocation where order_id=?",a.getOrderId()));
            decimal("5",quantity("select sum(qty) from gas_inventory_allocation where order_id=?",b.getOrderId()));
            assertEquals(occurred,jdbc.queryForObject("select occurred_at from gas_inventory_consumption where order_id=?",Object.class,a.getOrderId()));
            long allocations = count("gas_inventory_allocation","pool_id",f.poolId);
            v2.allocateAfterSupply(f.poolId,supply,"m2-test");
            assertEquals(allocations,count("gas_inventory_allocation","pool_id",f.poolId));
            assertPool(f,"135","0","-10");
        });
    }

    @Test void v2AllocationFaultRollsBackWholeConsumption()
    {
        Fixture f=fixture();
        GasOrder order=paid(f,"30");
        doNothing().when(accountingGate).requireActive();
        doThrow(new IllegalStateException("M2_INJECT_ALLOCATION")).when(accounting)
                .insertAllocation(anyLong(),anyLong(),anyLong(),any(BigDecimal.class),anyString(),anyLong(),anyString());
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            mapOnlyFixtureReservation(order);
            v2.consume(order.getOrderId(),bd("40"),"m2-test");
        }));
        assertPool(f,"0","30","100");
        assertEquals(0L,count("gas_inventory_consumption","order_id",order.getOrderId()));
        assertEquals(0L,count("gas_inventory_allocation","order_id",order.getOrderId()));
        assertEquals(1L,count("gas_inventory_reservation","order_id",order.getOrderId()));
        decimal("0",quantity("select ended_qty from gas_inventory_reservation where order_id=?",order.getOrderId()));
        decimal("0",quantity("select consumed from gas_purchase_receipt where receipt_id=?",f.receiptId));
        assertEquals(0L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type in ('CONSUME_TOTAL','RESERVE_END')",Long.class,order.getOrderId()));
    }

    @Test void v2PaymentAndIntentRollbackTogether()
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30");
        orders.pay(f.member(),order.getOrderNo());
        GasPayTxn p=payments.selectPayingByOrderId(order.getOrderId());
        doNothing().when(accountingGate).requireActive();
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
            recordPaymentIntent(order,p);
            throw new IllegalStateException("M2_INJECT_AFTER_INTENT");
        }));
        assertEquals("WAIT_PAY",jdbc.queryForObject("select status from gas_order where order_id=?",String.class,order.getOrderId()));
        assertEquals("PAYING",jdbc.queryForObject("select status from gas_pay_txn where txn_id=?",String.class,p.getTxnId()));
        assertEquals(0L,count("gas_inventory_reserve_task","order_id",order.getOrderId()));
        assertPool(f,"0","0","100");
    }

    @Test void v2RecoveryFailureIsDurableAndReplayExactlyOnce()
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30");
        doNothing().when(accountingGate).requireActive();
        GasPayTxn p=paymentWithIntent(f,order);
        AtomicBoolean fault=failReservationOnce(f);
        assertFalse(reservationsV2.tryRecover(order.getOrderId()));
        assertFalse(fault.get());
        assertPaidWithoutReservation(f,order);
        assertEquals("PENDING",taskStatus(order));
        assertEquals("RETRYABLE_DB",jdbc.queryForObject("select last_error_code from gas_inventory_reserve_task where order_id=?",String.class,order.getOrderId()));
        assertEquals(1,jdbc.queryForObject("select failure_count from gas_inventory_reserve_task where order_id=?",Integer.class,order.getOrderId()));
        assertNotNull(jdbc.queryForObject("select next_retry_at from gas_inventory_reserve_task where order_id=?",Object.class,order.getOrderId()));
        assertTrue(reservationsV2.tryRecover(order.getOrderId()));
        assertTrue(reservationsV2.tryRecover(order.getOrderId()));
        tx.executeWithoutResult(status -> reservationsV2.recordPaidIntent(order.getOrderId(),p.getTxnId()));
        assertEquals("DONE",taskStatus(order));
        assertPool(f,"0","30","100");
        assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RESERVE'",Long.class,order.getOrderId()));
        assertEquals(1L,count("gas_inventory_reservation","order_id",order.getOrderId()));
    }

    @ParameterizedTest @ValueSource(strings={"REFUNDING","REFUNDED","CLOSED"})
    void v2TerminalOrRefundingNeverCreatesLateReservation(String state)
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30");
        doNothing().when(accountingGate).requireActive();
        paymentWithIntent(f,order);
        jdbc.update("update gas_order set status=? where order_id=?",state,order.getOrderId());
        assertFalse(reservationsV2.tryRecover(order.getOrderId()));
        assertEquals("REFUNDING".equals(state)?"PAUSED":"CANCELLED",taskStatus(order));
        assertPool(f,"0","0","100");
        assertEquals(0L,count("gas_inventory_reservation","order_id",order.getOrderId()));
        assertEquals(0L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RESERVE'",Long.class,order.getOrderId()));
    }

    @Test void v2CompletedOrderDoesNotReReserve()
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30");
        doNothing().when(accountingGate).requireActive();
        paymentWithIntent(f,order);
        assertTrue(reservationsV2.tryRecover(order.getOrderId()));
        tx.executeWithoutResult(status -> {
            v2.consume(order.getOrderId(),bd("40"),"m2-test");
            jdbc.update("update gas_order set status='COMPLETED',actual_volume=40,completed_at=sysdate(),redeem_staff_id=? where order_id=?",f.staffId,order.getOrderId());
        });
        assertFalse(reservationsV2.tryRecover(order.getOrderId()));
        assertPool(f,"40","0","60");
        assertEquals("DONE",taskStatus(order));
        assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RESERVE'",Long.class,order.getOrderId()));
    }

    @Test void v2ConcurrentRecoveryOnlyReservesOnce() throws Exception
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30");
        doNothing().when(accountingGate).requireActive();
        paymentWithIntent(f,order);
        java.util.concurrent.ExecutorService workers=java.util.concurrent.Executors.newFixedThreadPool(2);
        workersQuiescent=false;
        try {
            var a=workers.submit(() -> reservationsV2.tryRecover(order.getOrderId()));
            var b=workers.submit(() -> reservationsV2.tryRecover(order.getOrderId()));
            assertTrue(a.get(20,java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(b.get(20,java.util.concurrent.TimeUnit.SECONDS));
            assertPool(f,"0","30","100");
            assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RESERVE'",Long.class,order.getOrderId()));
        } finally {
            workers.shutdownNow();
            workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(workersQuiescent,"workers must exit before fixture cleanup");
        }
    }

    @Test void differentMembersSameStationRequestGapInterleaving() throws Exception
    {
        Fixture first=fixture(), other=fixture();
        String request="m2-gap-"+UUID.randomUUID();
        var arrived=new java.util.concurrent.CountDownLatch(2);
        var release=new java.util.concurrent.CountDownLatch(1);
        doAnswer(call -> {
            Long member=call.getArgument(0);
            GasOrder found=sqlSession.selectOne("com.ruoyi.gas.mapper.GasOrderMapper.selectOrderByRequestIdForUpdate",Map.of("memberId",member,"requestId",request));
            assertNull(found);
            System.out.println("M2_REQUEST_ISOLATION="+jdbc.queryForObject("select @@transaction_isolation",String.class));
            arrived.countDown();
            assertTrue(release.await(15,java.util.concurrent.TimeUnit.SECONDS));
            return found;
        }).when(orderRows).selectOrderByRequestIdForUpdate(anyLong(),eq(request));
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2);
        workersQuiescent=false;
        try {
            var a=workers.submit(() -> capturedCreate(first,first.member(),request));
            var b=workers.submit(() -> capturedCreate(first,other.member(),request));
            assertTrue(arrived.await(15,java.util.concurrent.TimeUnit.SECONDS),"both missing-key reads must precede pool locking");
            release.countDown();
            Long aId=null,bId=null;
            Throwable failure=null;
            try { aId=a.get(25,java.util.concurrent.TimeUnit.SECONDS).getOrderId(); } catch (Exception e) { failure=e; }
            try { bId=b.get(25,java.util.concurrent.TimeUnit.SECONDS).getOrderId(); } catch (Exception e) { if(failure==null) failure=e; }
            if(failure!=null) throw new AssertionError("controlled request-key interleaving failed",failure);
            assertNotEquals(aId,bId);
            assertEquals(2L,count("gas_order","station_id",first.stationId));
            assertPool(first,"0","0","100");
        } finally {
            release.countDown(); workers.shutdownNow();
            workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(workersQuiescent,"no cleanup while workers remain active");
        }
    }

    @ParameterizedTest @ValueSource(strings={"POOL","TOTAL","PENDING"})
    void corruptPendingStopsSupplyAtomically(String corruption)
    {
        Fixture f=fixture(), other=fixture();
        GasOrder order=redeemed(f,"120");
        assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> tx.executeWithoutResult(status -> {
            if("POOL".equals(corruption)) jdbc.update("update gas_inventory_consumption set pool_id=? where order_id=?",other.poolId,order.getOrderId());
            else if("TOTAL".equals(corruption)) jdbc.update("update gas_inventory_consumption set total_ledger_id=(select min(ledger_id) from gas_inventory_ledger where pool_id=? and biz_type='IN') where order_id=?",f.poolId,order.getOrderId());
            else jdbc.update("update gas_inventory_consumption set pending_qty=19 where order_id=?",order.getOrderId());
            supply("POOL".equals(corruption)?other:f,"10");
        }));
        assertPool(f,"120","0","-20"); assertPool(other,"0","0","100");
        decimal("20",quantity("select pending_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));
        assertEquals(1L,count("gas_purchase_receipt","batch_id",f.batchId));
        assertEquals(1L,count("gas_purchase_receipt","batch_id",other.batchId));
        assertEquals(0L,count("gas_inventory_allocation","pool_id",other.poolId));
    }

    @ParameterizedTest @ValueSource(strings={"END","POOL","ACTUAL"})
    void corruptCompletedFactsPauseRatherThanMarkDone(String corruption)
    {
        Fixture f=fixture(), other=fixture();
        GasOrder order=redeemed(f,"40");
        if("END".equals(corruption)) jdbc.update("update gas_inventory_reservation set end_ledger_id=(select min(ledger_id) from gas_inventory_ledger where pool_id=? and biz_type='IN') where order_id=?",other.poolId,order.getOrderId());
        else if("POOL".equals(corruption)) jdbc.update("update gas_inventory_consumption set pool_id=? where order_id=?",other.poolId,order.getOrderId());
        else jdbc.update("update gas_order set actual_volume=41 where order_id=?",order.getOrderId());
        assertFalse(reservationsV2.tryRecover(order.getOrderId()));
        assertEquals("PAUSED",taskStatus(order));
        assertEquals("INCONSISTENT_FACT",jdbc.queryForObject("select last_error_code from gas_inventory_reserve_task where order_id=?",String.class,order.getOrderId()));
        assertPool(f,"40","0","60"); assertPool(other,"0","0","100");
        // Restore ONLY this corrupt fixture's pool key so generated-pool cleanup remains exact.
        if("POOL".equals(corruption)) jdbc.update("update gas_inventory_consumption set pool_id=? where order_id=?",f.poolId,order.getOrderId());
    }

    @Test void positiveAdjustmentSettlesExistingPendingWithoutSecondConsumption()
    {
        Fixture f=fixture(); GasOrder order=redeemed(f,"120");
        inventory.adjust(f.stationId,"CNG",f.receiptId,bd("10"),"M2 recover pending","m2-test");
        assertPool(f,"120","0","-10");
        decimal("10",quantity("select pending_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));
        inventory.adjust(f.stationId,"CNG",f.receiptId,bd("10"),"M2 recover pending again","m2-test");
        assertPool(f,"120","0","0");
        decimal("0",quantity("select pending_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));
        assertEquals(3L,count("gas_inventory_allocation","order_id",order.getOrderId()));
        assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='CONSUME_TOTAL'",Long.class,order.getOrderId()));
    }

    @ParameterizedTest @ValueSource(strings={"20","30","40"})
    void actualLegacyConsumptionReconciliationAndInvalidState(String actual)
    {
        Fixture f=fixture(), other=fixture(); GasOrder order=paid(f,"30");
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.update("delete from gas_inventory_reservation where order_id=?",order.getOrderId());
            jdbc.update("delete from gas_inventory_reserve_task where order_id=?",order.getOrderId());
            jdbc.update("insert into gas_inventory_ledger(pool_id,receipt_id,order_id,biz_type,qty,operator,create_time) values(?,?,?,'CONSUME',?,'m2-legacy-fixture',sysdate())",f.poolId,f.receiptId,order.getOrderId(),bd(actual));
            if(bd(actual).compareTo(bd("30"))<0) jdbc.update("insert into gas_inventory_ledger(pool_id,receipt_id,order_id,biz_type,qty,operator,create_time) values(?,0,?,'RELEASE',?,'m2-legacy-fixture',sysdate())",f.poolId,order.getOrderId(),bd("30").subtract(bd(actual)));
            jdbc.update("update gas_purchase_receipt set consumed=? where receipt_id=?",bd(actual),f.receiptId);
            jdbc.update("update gas_inventory_pool set consumed=?,reserved=0 where pool_id=?",bd(actual),f.poolId);
            jdbc.update("update gas_order set status='COMPLETED',actual_volume=?,completed_at=sysdate() where order_id=?",bd(actual),order.getOrderId());
            decimal("0",ledger.sumOrderReserved(order.getOrderId(),f.poolId));
            for(long wrongReceipt : List.of(0L,Long.MAX_VALUE,other.receiptId)) {
                jdbc.update("update gas_inventory_ledger set receipt_id=? where order_id=? and biz_type='CONSUME'",wrongReceipt,order.getOrderId());
                sqlSession.clearCache();
                assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> ledger.sumOrderReserved(order.getOrderId(),f.poolId));
            }
            jdbc.update("update gas_inventory_ledger set receipt_id=? where order_id=? and biz_type='CONSUME'",f.receiptId,order.getOrderId());
            jdbc.update("insert into gas_inventory_consumption(order_id,pool_id,accounting_version,actual_qty,pending_qty,total_ledger_id,occurred_at,operator,create_time,update_time) values(?,?,1,?,0,null,sysdate(6),'m2-wrong-pool-fixture',sysdate(6),sysdate(6))",order.getOrderId(),other.poolId,bd(actual));
            sqlSession.clearCache();
            assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> ledger.sumOrderReserved(order.getOrderId(),f.poolId));
            jdbc.update("delete from gas_inventory_consumption where order_id=?",order.getOrderId());
            jdbc.update("update gas_order set status='PAID' where order_id=?",order.getOrderId());
            sqlSession.clearCache(); // JDBC fixture mutations do not invalidate MyBatis's session cache.
            assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> ledger.sumOrderReserved(order.getOrderId(),f.poolId));
            jdbc.update("update gas_order set status='COMPLETED' where order_id=?",order.getOrderId());
            jdbc.update("insert into gas_inventory_ledger(pool_id,receipt_id,order_id,biz_type,qty,operator,create_time) values(?,0,?,'CONSUME_TOTAL',?,'m2-mixed-fixture',sysdate())",f.poolId,order.getOrderId(),bd(actual));
            sqlSession.clearCache();
            assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> ledger.sumOrderReserved(order.getOrderId(),f.poolId));
        });
    }

    private GasOrder redeemed(Fixture f,String actual)
    {
        GasOrder order=paid(f,"30");
        long shift=shifts.startShift(f.staff()).getShiftId();
        staff.redeem(f.staff(),verification(f,order),shift,bd(actual));
        return order;
    }

    @ParameterizedTest @ValueSource(strings={"35","70"})
    void sameMemberRequestSerializesAndRejectsChangedPayload(String secondAmount) throws Exception
    {
        Fixture f=fixture(); String request="m2-same-"+UUID.randomUUID();
        var firstRead=new java.util.concurrent.CountDownLatch(1);
        var secondEntered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        var memberLocks=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(call -> {
            if(memberLocks.incrementAndGet()==2) secondEntered.countDown();
            return sqlSession.selectOne("com.ruoyi.gas.mapper.GasMemberMapper.selectMemberByIdForUpdate",Map.of("memberId",f.memberId));
        }).when(memberRows).selectMemberByIdForUpdate(eq(f.memberId));
        doAnswer(call -> {
            GasOrder found=sqlSession.selectOne("com.ruoyi.gas.mapper.GasOrderMapper.selectOrderByRequestIdForUpdate",Map.of("memberId",f.memberId,"requestId",request));
            if(found==null) { firstRead.countDown(); assertTrue(release.await(15,java.util.concurrent.TimeUnit.SECONDS)); }
            return found;
        }).when(orderRows).selectOrderByRequestIdForUpdate(eq(f.memberId),eq(request));
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2); workersQuiescent=false;
        try {
            var a=workers.submit(() -> capturedCreate(f,f.member(),request));
            assertTrue(firstRead.await(15,java.util.concurrent.TimeUnit.SECONDS));
            var b=workers.submit(() -> orders.createOrder(f.member(),f.gunId,bd(secondAmount),null,request));
            assertTrue(secondEntered.await(15,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> b.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown();
            GasOrder first=a.get(20,java.util.concurrent.TimeUnit.SECONDS);
            if("35".equals(secondAmount)) assertEquals(first.getOrderId(),b.get(20,java.util.concurrent.TimeUnit.SECONDS).getOrderId());
            else {
                var failure=assertThrows(java.util.concurrent.ExecutionException.class, () -> b.get(20,java.util.concurrent.TimeUnit.SECONDS));
                assertInstanceOf(com.ruoyi.common.exception.ServiceException.class,failure.getCause());
            }
            assertEquals(1L,count("gas_order","station_id",f.stationId)); assertPool(f,"0","0","100");
        } finally {
            release.countDown(); workers.shutdownNow(); workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(workersQuiescent);
        }
    }

    @Test void differentOrdersRecoveryMissingReservationInterleaving() throws Exception
    {
        Fixture f=fixture(); GasOrder a=unpaid(f,"80"), b=unpaid(f,"80");
        paymentWithIntent(f,a); paymentWithIntent(f,b);
        var arrived=new java.util.concurrent.CountDownLatch(2);
        var release=new java.util.concurrent.CountDownLatch(1);
        doAnswer(call -> {
            Long id=call.getArgument(0);
            GasInventoryAccountingMapper.Reservation found=sqlSession.selectOne("com.ruoyi.gas.mapper.GasInventoryAccountingMapper.lockReservation",id);
            assertNull(found);
            System.out.println("M2_RECOVERY_ISOLATION="+jdbc.queryForObject("select @@transaction_isolation",String.class));
            arrived.countDown(); assertTrue(release.await(15,java.util.concurrent.TimeUnit.SECONDS)); return found;
        }).when(accounting).lockReservation(anyLong());
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2); workersQuiescent=false;
        try {
            var first=workers.submit(() -> reservationsV2.tryRecover(a.getOrderId()));
            var second=workers.submit(() -> reservationsV2.tryRecover(b.getOrderId()));
            assertTrue(arrived.await(15,java.util.concurrent.TimeUnit.SECONDS)); release.countDown();
            assertTrue(first.get(25,java.util.concurrent.TimeUnit.SECONDS)); assertTrue(second.get(25,java.util.concurrent.TimeUnit.SECONDS));
            assertPool(f,"0","160","100");
            assertEquals(2L,count("gas_inventory_reservation","pool_id",f.poolId));
        } finally {
            release.countDown(); workers.shutdownNow(); workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(workersQuiescent);
        }
    }

    @Test void notifyTaskInsertFailureRollsBackPaymentAndCanRetry()
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30");
        orders.pay(f.member(),order.getOrderNo());
        GasPayTxn payment=payments.selectPayingByOrderId(order.getOrderId());
        doThrow(new IllegalStateException("M2_INJECT_TASK_INSERT")).when(accounting).insertTask(eq(order.getOrderId()),anyLong(),anyLong(),any(BigDecimal.class));
        assertThrows(IllegalStateException.class, () -> callback(payment));
        assertEquals("WAIT_PAY",jdbc.queryForObject("select status from gas_order where order_id=?",String.class,order.getOrderId()));
        assertEquals("PAYING",jdbc.queryForObject("select status from gas_pay_txn where txn_id=?",String.class,payment.getTxnId()));
        assertEquals(0L,count("gas_inventory_reserve_task","order_id",order.getOrderId()));
        assertEquals(0L,jdbc.queryForObject("select count(*) from gas_order_log where order_id=? and action='PAY_NOTIFY'",Long.class,order.getOrderId()));
        assertPool(f,"0","0","100");
        reset(accounting);
        assertEquals("success",callback(payment));
        assertEquals("DONE",taskStatus(order)); assertPool(f,"0","30","100");
    }

    @Test void dueScannerSkipsFutureTaskAndRecoversNullDueDate()
    {
        Fixture f=fixture(); GasOrder due=unpaid(f,"30"), future=unpaid(f,"30");
        paymentWithIntent(f,due); paymentWithIntent(f,future);
        jdbc.update("update gas_inventory_reserve_task set next_retry_at=date_add(sysdate(6),interval 1 hour) where order_id=?",future.getOrderId());
        assertEquals(List.of(due.getOrderId()),accounting.dueTasks(100),"do not run a scanner over unrelated due tasks");
        assertEquals(1,reservationsV2.recoverDue(100));
        assertEquals("DONE",taskStatus(due)); assertEquals("PENDING",taskStatus(future));
        assertPool(f,"0","30","100");
    }

    @Test void terminalReleaseIsFullIdempotentAndDoesNotImplementRefund()
    {
        Fixture f=fixture(); GasOrder order=paid(f,"30");
        assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> inventory.release(order.getOrderId(),f.stationId,"CNG",bd("30"),"m2-test"));
        // State-contract fixture only. No refund endpoint or channel is invoked.
        jdbc.update("update gas_order set status='REFUNDED' where order_id=?",order.getOrderId());
        inventory.release(order.getOrderId(),f.stationId,"CNG",bd("30"),"m2-test");
        inventory.release(order.getOrderId(),f.stationId,"CNG",bd("30"),"m2-test");
        assertThrows(com.ruoyi.common.exception.ServiceException.class, () -> inventory.release(order.getOrderId(),f.stationId,"CNG",bd("1"),"m2-test"));
        assertFalse(reservationsV2.tryRecover(order.getOrderId()));
        assertEquals("CANCELLED",taskStatus(order)); assertPool(f,"0","0","100");
        assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RELEASE'",Long.class,order.getOrderId()));
    }

    @Test void staleFailureReporterDoesNotOverwriteConcurrentDone() throws Exception
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30"); paymentWithIntent(f,order);
        failReservationOnce(f);
        var failedThread=new java.util.concurrent.atomic.AtomicReference<Thread>();
        var firstThreadReads=new java.util.concurrent.atomic.AtomicInteger();
        var reporterReady=new java.util.concurrent.CountDownLatch(1);
        var releaseReporter=new java.util.concurrent.CountDownLatch(1);
        doAnswer(call -> {
            if(Thread.currentThread()==failedThread.get() && firstThreadReads.incrementAndGet()==2) {
                reporterReady.countDown(); assertTrue(releaseReporter.await(15,java.util.concurrent.TimeUnit.SECONDS));
            }
            return sqlSession.selectOne("com.ruoyi.gas.mapper.GasOrderMapper.selectOrderByIdForUpdate",order.getOrderId());
        }).when(orderRows).selectOrderByIdForUpdate(eq(order.getOrderId()));
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2); workersQuiescent=false;
        try {
            var first=workers.submit(() -> { failedThread.set(Thread.currentThread()); return reservationsV2.tryRecover(order.getOrderId()); });
            assertTrue(reporterReady.await(15,java.util.concurrent.TimeUnit.SECONDS),"failed transaction must release order before reporting");
            var second=workers.submit(() -> reservationsV2.tryRecover(order.getOrderId()));
            assertTrue(second.get(20,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("DONE",taskStatus(order)); releaseReporter.countDown();
            assertFalse(first.get(20,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("DONE",taskStatus(order)); assertPool(f,"0","30","100");
            assertEquals(0,jdbc.queryForObject("select failure_count from gas_inventory_reserve_task where order_id=?",Integer.class,order.getOrderId()));
        } finally {
            releaseReporter.countDown(); workers.shutdownNow(); workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(workersQuiescent);
        }
    }

    @Test void selfAndProxyCreationInterleaveAtTheSamePool() throws Exception
    {
        Fixture f=fixture(); long shift=shifts.startShift(f.staff()).getShiftId();
        String token=orders.memberToken(f.member()).getToken();
        var held=new java.util.concurrent.CountDownLatch(1); var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1); var calls=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(call -> {
            int n=calls.incrementAndGet(); if(n==2) entered.countDown();
            GasInventoryPool pool=sqlSession.selectOne("com.ruoyi.gas.mapper.GasInventoryPoolMapper.selectPoolForUpdate",Map.of("stationId",f.stationId,"gasType","CNG"));
            if(n==1) { held.countDown(); assertTrue(release.await(15,java.util.concurrent.TimeUnit.SECONDS)); }
            return pool;
        }).when(pools).selectPoolForUpdate(eq(f.stationId),eq("CNG"));
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2); workersQuiescent=false;
        try {
            var self=workers.submit(() -> capturedCreate(f,f.member(),"m2-mixed-"+UUID.randomUUID()));
            assertTrue(held.await(15,java.util.concurrent.TimeUnit.SECONDS));
            var proxy=workers.submit(() -> {
                GasOrder o=staff.createProxyOrder(f.staff(),token,shift,f.gunId,bd("35"));
                synchronized(f.orderIds) { f.orderIds.add(o.getOrderId()); } return o;
            });
            assertTrue(entered.await(15,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> proxy.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown();
            assertEquals("WAIT_PAY",self.get(20,java.util.concurrent.TimeUnit.SECONDS).getStatus());
            assertEquals("WAIT_CONFIRM",proxy.get(20,java.util.concurrent.TimeUnit.SECONDS).getStatus());
            assertEquals(2L,count("gas_order","station_id",f.stationId)); assertPool(f,"0","0","100");
        } finally { release.countDown(); workers.shutdownNow(); workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS); assertTrue(workersQuiescent); }
    }

    @ParameterizedTest @ValueSource(strings={"CLOSED","REFUNDING","REFUNDED"})
    void terminalTransitionWinsBeforeRecoveryGetsOrderLock(String state) throws Exception
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30"); paymentWithIntent(f,order);
        var held=new java.util.concurrent.CountDownLatch(1); var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            return sqlSession.selectOne("com.ruoyi.gas.mapper.GasOrderMapper.selectOrderByIdForUpdate",order.getOrderId());
        }).when(orderRows).selectOrderByIdForUpdate(eq(order.getOrderId()));
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2); workersQuiescent=false;
        try {
            var transition=workers.submit(() -> tx.executeWithoutResult(status -> {
                jdbc.update("update gas_order set status=? where order_id=?",state,order.getOrderId());
                held.countDown();
                try { assertTrue(release.await(15,java.util.concurrent.TimeUnit.SECONDS)); }
                catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            }));
            assertTrue(held.await(15,java.util.concurrent.TimeUnit.SECONDS));
            var recovery=workers.submit(() -> reservationsV2.tryRecover(order.getOrderId()));
            assertTrue(entered.await(15,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> recovery.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown(); transition.get(20,java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(recovery.get(20,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("REFUNDING".equals(state)?"PAUSED":"CANCELLED",taskStatus(order));
            assertPool(f,"0","0","100"); assertEquals(0L,count("gas_inventory_reservation","order_id",order.getOrderId()));
        } finally { release.countDown(); workers.shutdownNow(); workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS); assertTrue(workersQuiescent); }
    }

    @Test void recoveryWinsBeforeTerminalContractReleasesReservation() throws Exception
    {
        Fixture f=fixture(); GasOrder order=unpaid(f,"30"); paymentWithIntent(f,order);
        var held=new java.util.concurrent.CountDownLatch(1); var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1); var first=new AtomicBoolean(true);
        doAnswer(call -> {
            GasOrder locked=sqlSession.selectOne("com.ruoyi.gas.mapper.GasOrderMapper.selectOrderByIdForUpdate",order.getOrderId());
            if(first.compareAndSet(true,false)) {held.countDown();assertTrue(release.await(15,java.util.concurrent.TimeUnit.SECONDS));}
            return locked;
        }).when(orderRows).selectOrderByIdForUpdate(eq(order.getOrderId()));
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2); workersQuiescent=false;
        try {
            var recovery=workers.submit(() -> reservationsV2.tryRecover(order.getOrderId()));
            assertTrue(held.await(15,java.util.concurrent.TimeUnit.SECONDS));
            var transition=workers.submit(() -> tx.executeWithoutResult(status -> {
                entered.countDown();
                // State/locking contract fixture only, not an implementation of a refund channel.
                jdbc.update("update gas_order set status='REFUNDED' where order_id=?",order.getOrderId());
                inventory.release(order.getOrderId(),f.stationId,"CNG",bd("30"),"m2-terminal-contract");
            }));
            assertTrue(entered.await(15,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> transition.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown(); assertTrue(recovery.get(20,java.util.concurrent.TimeUnit.SECONDS));
            transition.get(20,java.util.concurrent.TimeUnit.SECONDS);
            assertPool(f,"0","0","100");
            decimal("30",quantity("select ended_qty from gas_inventory_reservation where order_id=?",order.getOrderId()));
            assertFalse(reservationsV2.tryRecover(order.getOrderId()));
            assertEquals("CANCELLED",taskStatus(order));
            assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RESERVE'",Long.class,order.getOrderId()));
            assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RELEASE'",Long.class,order.getOrderId()));
        } finally {release.countDown();workers.shutdownNow();workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS);assertTrue(workersQuiescent);}
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void batchShrinkAndSupplyAllocationSerializeAtBatchLock(boolean supplyFirst) throws Exception
    {
        Fixture f=fixture(); GasOrder order=redeemed(f,"120");
        GasPurchaseBatch edit=batches.selectBatchById(f.batchId); edit.setQty(bd("110"));
        var held=new java.util.concurrent.CountDownLatch(1); var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1); var calls=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(call -> {
            int n=calls.incrementAndGet(); if(n==2) entered.countDown();
            GasPurchaseBatch batch=sqlSession.selectOne("com.ruoyi.gas.mapper.GasPurchaseBatchMapper.selectBatchByIdForUpdate",f.batchId);
            if(n==1) { held.countDown(); assertTrue(release.await(15,java.util.concurrent.TimeUnit.SECONDS)); }
            return batch;
        }).when(batchRows).selectBatchByIdForUpdate(eq(f.batchId));
        var workers=java.util.concurrent.Executors.newFixedThreadPool(2); workersQuiescent=false;
        try {
            var first=workers.submit(() -> supplyFirst?supply(f,"25"):(long)batches.updateBatch(edit));
            assertTrue(held.await(15,java.util.concurrent.TimeUnit.SECONDS));
            var second=workers.submit(() -> supplyFirst?(long)batches.updateBatch(edit):supply(f,"25"));
            assertTrue(entered.await(15,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> second.get(200,java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown(); assertTrue(first.get(20,java.util.concurrent.TimeUnit.SECONDS)>0);
            var failure=assertThrows(java.util.concurrent.ExecutionException.class, () -> second.get(20,java.util.concurrent.TimeUnit.SECONDS));
            assertInstanceOf(com.ruoyi.common.exception.ServiceException.class,failure.getCause());
            assertPool(f,"120","0",supplyFirst?"5":"-20");
            decimal(supplyFirst?"0":"20",quantity("select pending_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));
            decimal(supplyFirst?"125":"100",quantity("select sum(qty) from gas_purchase_receipt where batch_id=?",f.batchId));
            decimal(supplyFirst?"200":"110",quantity("select qty from gas_purchase_batch where batch_id=?",f.batchId));
        } finally { release.countDown(); workers.shutdownNow(); workersQuiescent=workers.awaitTermination(30,java.util.concurrent.TimeUnit.SECONDS); assertTrue(workersQuiescent); }
    }

    @Test void positiveAdjustmentAllocationFailureRollsBackEveryProjection()
    {
        Fixture f=fixture(); GasOrder order=redeemed(f,"120"); var injected=new AtomicBoolean();
        doAnswer(call -> {
            int n=sqlSession.update("com.ruoyi.gas.mapper.GasInventoryAccountingMapper.decreasePending",Map.of("orderId",call.<Long>getArgument(0),"poolId",call.<Long>getArgument(1),"qty",call.<BigDecimal>getArgument(2)));
            assertEquals(1,n); decimal("10",quantity("select pending_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));
            injected.set(true); throw new IllegalStateException("M2_INJECT_AFTER_PENDING_DECREASE");
        }).when(accounting).decreasePending(eq(order.getOrderId()),eq(f.poolId),any(BigDecimal.class));
        assertThrows(IllegalStateException.class, () -> inventory.adjust(f.stationId,"CNG",f.receiptId,bd("10"),"M2 rollback","m2-test"));
        assertTrue(injected.get()); assertPool(f,"120","0","-20");
        decimal("20",quantity("select pending_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));
        decimal("0",quantity("select adjusted from gas_purchase_receipt where receipt_id=?",f.receiptId));
        decimal("100",quantity("select consumed from gas_purchase_receipt where receipt_id=?",f.receiptId));
        assertEquals(1L,count("gas_inventory_allocation","order_id",order.getOrderId()));
        assertEquals(0L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where pool_id=? and biz_type='ADJUST'",Long.class,f.poolId));
    }

    @Test void migrationManifestBindsStaffExistenceWithoutReadingCredentials() throws Exception
    {
        Fixture f=fixture();
        var tool=GasLocalTestTarget.readOnlyMigrationTool(datasource);
        var before=tool.inspect();
        assertEquals(1,jdbc.update("delete from sys_user where user_id=?",f.staffId)); // generated fixture ID only
        var after=tool.inspect();
        assertNotEquals(before.manifestSha256(),after.manifestSha256());
        assertEquals(before.counts().get("sys_user")-1,after.counts().get("sys_user"));
        assertEquals(before.pools(),after.pools()); assertNull(after.stage());
    }

    private GasOrder capturedCreate(Fixture owner,H5User member,String request)
    {
        GasOrder result=orders.createOrder(member,owner.gunId,bd("35"),null,request);
        synchronized(owner.orderIds) { if(!owner.orderIds.contains(result.getOrderId())) owner.orderIds.add(result.getOrderId()); }
        return result;
    }

    private GasPayTxn paymentWithIntent(Fixture f,GasOrder order)
    {
        orders.pay(f.member(),order.getOrderNo());
        GasPayTxn p=payments.selectPayingByOrderId(order.getOrderId());
        tx.executeWithoutResult(status -> recordPaymentIntent(order,p));
        return p;
    }
    private void recordPaymentIntent(GasOrder order,GasPayTxn p)
    {
        assertEquals(1,payments.markSuccess(p.getTxnId(),"M2-"+p.getTxnId(),"WECHAT","{}"));
        assertEquals(1,orderRows.markPaid(order.getOrderId(),p.getMerchantId(),"WECHAT"));
        reservationsV2.recordPaidIntent(order.getOrderId(),p.getTxnId());
    }
    private String taskStatus(GasOrder order) { return jdbc.queryForObject("select task_status from gas_inventory_reserve_task where order_id=?",String.class,order.getOrderId()); }

    private void mapOnlyFixtureReservation(GasOrder order)
    {
        // Only this test-generated order, in a rollback transaction. Not historical migration.
        assertTrue(fixtures.stream().anyMatch(f -> f.orderIds.contains(order.getOrderId())));
        // Simulate an imported V1 reservation using ONLY this test-generated reservation, rolled back.
        assertEquals(1,jdbc.update("update gas_inventory_reservation set accounting_version=1 where order_id=? and ended_qty=0",order.getOrderId()));
    }
    private long supply(Fixture f,String qty)
    {
        GasPurchaseReceipt r=new GasPurchaseReceipt(); r.setBatchId(f.batchId); r.setQty(bd(qty)); r.setReceivedAt(new Date()); r.setCreateBy("m2-test");
        long receiptId=inventory.receive(r).getReceiptId();
        return jdbc.queryForObject("select ledger_id from gas_inventory_ledger where receipt_id=? and biz_type='IN'",Long.class,receiptId);
    }

    private AtomicBoolean failReservationOnce(Fixture f)
    {
        AtomicBoolean fail = new AtomicBoolean(true);
        doAnswer(call -> {
            if (fail.getAndSet(false)) throw new IllegalStateException("M2_INJECT_RESERVE_WRITE");
            return sqlSession.update("com.ruoyi.gas.mapper.GasInventoryPoolMapper.addReserved",
                    Map.of("poolId", f.poolId, "qty", call.<BigDecimal>getArgument(1)));
        }).when(pools).addReserved(eq(f.poolId), any(BigDecimal.class));
        return fail;
    }

    private void assertPaidWithoutReservation(Fixture f, GasOrder order)
    {
        assertEquals("PAID", jdbc.queryForObject("select status from gas_order where order_id=?", String.class, order.getOrderId()));
        assertEquals(1L, jdbc.queryForObject("select count(*) from gas_pay_txn where order_id=? and status='SUCCESS'", Long.class, order.getOrderId()));
        decimal("0", quantity("select reserved from gas_inventory_pool where pool_id=?", f.poolId));
        assertEquals(0L, jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='RESERVE'", Long.class, order.getOrderId()), "failed reservation transaction must roll back its ledger");
    }

    private GasOrder unpaid(Fixture f, String qty)
    {
        GasOrder o = orders.createOrder(f.member(), f.gunId, bd(qty).multiply(bd("3.5")), null, UUID.randomUUID().toString());
        f.orderIds.add(o.getOrderId());
        return o;
    }
    private GasOrder paid(Fixture f, String qty) { GasOrder o = unpaid(f, qty); notify(f, o); return o; }
    private GasPayTxn notify(Fixture f, GasOrder o)
    {
        orders.pay(f.member(), o.getOrderNo());
        GasPayTxn payment = payments.selectPayingByOrderId(o.getOrderId());
        assertNotNull(payment);
        assertEquals("success", callback(payment));
        return payment;
    }
    private String callback(GasPayTxn p) { return orders.handleNotify(p.getMerchantId(), p.getOutTradeNo(), "M2-" + p.getTxnId(), "WECHAT", p.getAmount().toPlainString(), "{}"); }

    private Fixture fixture()
    {
        Fixture f = new Fixture();
        fixtures.add(f);
        tx.executeWithoutResult(status -> {
            String tag = "M2R-" + UUID.randomUUID().toString().substring(0, 12);
            f.openid = tag;
            jdbc.update("insert into gas_buyer(buyer_name,status) values(?,'0')", tag); f.buyerId = id();
            jdbc.update("insert into sys_dept(parent_id,ancestors,dept_name,order_num,status,del_flag) values(100,'0,100',?,99,'0','0')", tag); f.deptId = id();
            jdbc.update("insert into gas_station(buyer_id,dept_id,station_code,station_name,qr_token,status) values(?,?,?,?,?,'0')", f.buyerId,f.deptId,tag,tag,UUID.randomUUID().toString()); f.stationId = id();
            jdbc.update("insert into gas_gun(station_id,gun_no,gas_type,status) values(?,1,'CNG','0')", f.stationId); f.gunId = id();
            jdbc.update("insert into gas_gun_price(gun_id,price,effective_from) values(?,3.5,date_sub(sysdate(),interval 1 minute))", f.gunId);
            jdbc.update("insert into gas_buyer_merchant(buyer_id,channel,merchant_no,status) values(?,'LAKALA',?,'0')", f.buyerId,tag);
            jdbc.update("insert into gas_member(openid,phone,phone_bound_at,status) values(?,?,sysdate(),'0')", tag,
                    "139" + String.format("%08d", java.util.concurrent.ThreadLocalRandom.current().nextInt(100000000))); f.memberId = id();
            jdbc.update("insert into sys_user(login_name,user_name,password,status,del_flag,dept_id) values(?,?,'unused','0','0',?)", tag,tag,f.deptId); f.staffId = id();
            jdbc.update("insert into sys_user_role(user_id,role_id) values(?,103)", f.staffId);
            jdbc.update("insert into gas_staff_binding(user_id,openid,station_id,bound_at) values(?,?,?,sysdate())", f.staffId,tag+"-staff",f.stationId);
            jdbc.update("insert into gas_purchase_batch(batch_no,buyer_id,station_id,gas_type,purchase_date,qty,unit_price,amount) values(?,?,?,'CNG',curdate(),200,3,600)",tag,f.buyerId,f.stationId); f.batchId = id();
            GasPurchaseReceipt r = new GasPurchaseReceipt();
            r.setBatchId(f.batchId); r.setQty(bd("100")); r.setReceivedAt(new Date()); r.setCreateBy("m2-test");
            f.receiptId = inventory.receive(r).getReceiptId();
            f.poolId = inventory.selectPoolByStationGas(f.stationId,"CNG").getPoolId();
        });
        return f;
    }

    private String verification(Fixture f,GasOrder order) {
        return (String)staff.inspectRedeemToken(f.staff(),orders.redeemToken(f.member(),order.getOrderNo()).getToken()).get("verificationId");
    }
    private long id() { return jdbc.queryForObject("select last_insert_id()", Long.class); }
    private long count(String table, String key, long id) { return jdbc.queryForObject("select count(*) from " + table + " where " + key + "=?", Long.class,id); }
    private BigDecimal quantity(String sql, long id) { return jdbc.queryForObject(sql,BigDecimal.class,id); }
    private static BigDecimal bd(String v) { return new BigDecimal(v); }
    private static void decimal(String expected, BigDecimal actual) { assertNotNull(actual); assertEquals(0,bd(expected).compareTo(actual), "expected " + expected + " but was " + actual); }
    private void assertPool(Fixture f, String consumed, String reserved, String balance)
    {
        GasInventoryPool p = inventory.selectPoolByStationGas(f.stationId,"CNG");
        decimal(consumed,p.getConsumed()); decimal(reserved,p.getReserved());
        decimal(balance,p.getTotalIn().add(p.getAdjusted()).subtract(p.getConsumed()));
    }

    @AfterEach void cleanupCapturedFixtures()
    {
        assertTrue(workersQuiescent,"refusing fixture cleanup while a worker may still write");
        reset(pools, logs, accountingGate, accounting, orderRows, memberRows, batchRows);
        for (Fixture f : fixtures) {
            tx.executeWithoutResult(status -> {
                for (String table : List.of("gas_inventory_allocation","gas_inventory_consumption","gas_inventory_reservation","gas_inventory_reserve_task"))
                    jdbc.update("delete from " + table + " where pool_id=?", f.poolId);
                for (long orderId : f.orderIds) {
                    jdbc.update("delete from gas_redeem_verification where order_id=?",orderId);
                    jdbc.update("delete from gas_dynamic_token where token_type='REDEEM' and ref_id=?",orderId);
                    jdbc.update("delete from gas_order_log where order_id=?",orderId);
                    jdbc.update("delete from gas_pay_txn where order_id=?",orderId);
                    jdbc.update("delete from gas_order where order_id=?",orderId);
                }
                jdbc.update("delete from gas_dynamic_token where token_type='MEMBER' and ref_id=?",f.memberId);
                jdbc.update("delete from gas_remind where buyer_id=?",f.buyerId);
                jdbc.update("delete from gas_inventory_ledger where pool_id=?",f.poolId);
                jdbc.update("delete from gas_purchase_receipt where batch_id=?",f.batchId);
                jdbc.update("delete from gas_inventory_pool where pool_id=?",f.poolId);
                jdbc.update("delete from gas_purchase_batch where batch_id=?",f.batchId);
                jdbc.update("delete from gas_shift where station_id=?",f.stationId);
                jdbc.update("delete from gas_gun_price where gun_id=?",f.gunId);
                jdbc.update("delete from gas_gun where gun_id=?",f.gunId);
                jdbc.update("delete from gas_staff_binding where user_id=?",f.staffId);
                jdbc.update("delete from sys_user_role where user_id=?",f.staffId);
                jdbc.update("delete from sys_user where user_id=?",f.staffId);
                jdbc.update("delete from gas_buyer_merchant where buyer_id=?",f.buyerId);
                jdbc.update("delete from gas_station where station_id=?",f.stationId);
                jdbc.update("delete from sys_dept where dept_id=?",f.deptId);
                jdbc.update("delete from gas_member where member_id=?",f.memberId);
                jdbc.update("delete from gas_buyer where buyer_id=?",f.buyerId);
            });
            for (long orderId : f.orderIds) {
                assertEquals(0L,count("gas_order","order_id",orderId));
                assertEquals(0L,count("gas_order_log","order_id",orderId));
                assertEquals(0L,count("gas_pay_txn","order_id",orderId));
            }
            assertEquals(0L,count("gas_inventory_ledger","pool_id",f.poolId));
            assertEquals(0L,count("gas_inventory_pool","pool_id",f.poolId));
            assertEquals(0L,count("gas_station","station_id",f.stationId));
            for (String table : List.of("gas_inventory_allocation","gas_inventory_consumption","gas_inventory_reservation","gas_inventory_reserve_task"))
                assertEquals(0L,count(table,"pool_id",f.poolId));
            assertEquals(0L, jdbc.queryForObject("select count(*) from gas_inventory_accounting_migration", Long.class));
        }
    }
    private static final class Fixture
    {
        long buyerId,deptId,stationId,gunId,memberId,staffId,batchId,receiptId,poolId;
        String openid;
        final List<Long> orderIds = new ArrayList<>();
        H5User member() { return H5User.member(openid,memberId,true); }
        H5User staff() { return H5User.staff(openid+"-staff",staffId,stationId,H5User.ROLE_STAFF); }
    }
}
