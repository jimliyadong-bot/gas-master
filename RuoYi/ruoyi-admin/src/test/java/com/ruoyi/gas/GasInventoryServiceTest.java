package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.mapper.GasInventoryLedgerMapper;
import com.ruoyi.gas.mapper.GasPurchaseReceiptMapper;
import com.ruoyi.gas.service.IInventoryService;

/** Inventory-service boundary: persisted valid order/payment fixtures, not invented order IDs.
 * Actual HTTP/staff authentication is covered separately. Generated fixtures are committed for
 * concurrency, then removed only by captured IDs after every worker has stopped.
 */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_DB_TESTS",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={"spring.quartz.auto-startup=false"})
class GasInventoryServiceTest extends M2LocalAccountingTestSupport
{
    @Autowired private IInventoryService inventory;
    @Autowired private GasInventoryLedgerMapper ledger;
    @Autowired private GasPurchaseReceiptMapper receipts;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private TransactionTemplate tx;
    private final List<Fixture> fixtures=new ArrayList<>();
    private boolean workersStopped=true;

    @BeforeEach void transactionScope() {
        tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Test void testFifoCrossBatchConsume() throws Exception {
        Fixture f=fixture("CNG","100");receive(f,f.batch,"100","2026-11-01 08:00:00");
        long second=tx.execute(status->batch(f,"50"));receive(f,second,"50","2026-11-10 08:00:00");
        long order=paid(f,"30",true);consume(f,order,"120","0");
        List<GasPurchaseReceipt> remaining=receipts.selectFifoForUpdate(f.station,f.gas);
        assertEquals(1,remaining.size());decimal("30",remaining.get(0).getRemain());decimal("50",remaining.get(0).getQty());
        GasInventoryPool p=pool(f);decimal("150",p.getTotalIn());decimal("120",p.getConsumed());decimal("0",p.getReserved());
        decimal("30",p.getTotalIn().add(p.getAdjusted()).subtract(p.getConsumed()).subtract(p.getReserved()));
        assertEquals(2L,count("gas_inventory_allocation",order));decimal("0",quantity("select pending_qty from gas_inventory_consumption where order_id=?",order));
    }

    /** Updated confirmed contract: both actual consumptions succeed; receipt stock never goes negative. */
    @Test void testConcurrentNoOverConsume() throws Exception {
        Fixture f=fixture("LNG","100");receive(f,f.batch,"100","2026-11-01 08:00:00");
        long a=paid(f,"30",true),b=paid(f,"30",true);
        var start=new CountDownLatch(2);var workers=Executors.newFixedThreadPool(2);workersStopped=false;
        try {
            List<Future<?>> jobs=new ArrayList<>();
            for(long order:List.of(a,b)) jobs.add(workers.submit(()->{
                start.countDown();assertTrue(start.await(15,TimeUnit.SECONDS));consume(f,order,"60","0");return null;
            }));
            for(Future<?> job:jobs)job.get(30,TimeUnit.SECONDS); // observe commit failures, not counters incremented before commit
            GasInventoryPool p=pool(f);decimal("120",p.getConsumed());decimal("0",p.getReserved());
            decimal("-20",p.getTotalIn().add(p.getAdjusted()).subtract(p.getConsumed()));
            decimal("20",quantity("select sum(pending_qty) from gas_inventory_consumption where pool_id=?",p.getPoolId()));
            decimal("100",quantity("select sum(qty) from gas_inventory_allocation where pool_id=?",p.getPoolId()));
            decimal("0",quantity("select sum(qty+adjusted-consumed) from gas_purchase_receipt where station_id=?",f.station));
            assertEquals(0L,jdbc.queryForObject("select count(*) from gas_purchase_receipt where station_id=? and consumed>qty+adjusted",Long.class,f.station));
            assertEquals(2L,jdbc.queryForObject("select count(*) from gas_order where buyer_id=? and status='COMPLETED'",Long.class,f.buyer));
        } finally {workers.shutdownNow();workersStopped=workers.awaitTermination(30,TimeUnit.SECONDS);assertTrue(workersStopped);}
    }

    @Test void testAdjustThenRecalcByLedger() throws Exception {
        Fixture f=fixture("CNG","200");GasPurchaseReceipt first=receive(f,f.batch,"120","2026-11-01 08:00:00");receive(f,f.batch,"80","2026-11-05 08:00:00");
        long order=paid(f,"30",true);
        inventory.adjust(f.station,f.gas,first.getReceiptId(),bd("10"),"盘盈","junit");
        inventory.adjust(f.station,f.gas,first.getReceiptId(),bd("-5"),"计量误差","junit");
        consume(f,order,"30","30");
        GasInventoryPool p=pool(f);BigDecimal balance=p.getTotalIn().add(p.getAdjusted()).subtract(p.getConsumed());
        decimal("175",balance);decimal("0",p.getReserved());assertEquals(0,ledger.sumByPool(p.getPoolId()).compareTo(balance));
        assertEquals(0L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='CONSUME'",Long.class,order));
        assertEquals(1L,jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type='CONSUME_TOTAL'",Long.class,order));
    }

    @Test void testReleaseExceedsOrderReservedRejected() throws Exception {
        Fixture f=fixture("CNG","200");receive(f,f.batch,"200","2026-11-01 08:00:00");
        long a=paid(f,"30",true),b=paid(f,"70",true),c=paid(f,"50",false);
        assertThrows(ServiceException.class,()->inventory.release(a,f.station,f.gas,bd("30"),"junit"),"nonterminal release must fail");
        jdbc.update("update gas_order set status='REFUNDED' where order_id=?",a); // terminal contract fixture, not a refund implementation
        assertThrows(ServiceException.class,()->inventory.release(a,f.station,f.gas,bd("31"),"junit"));
        decimal("100",pool(f).getReserved());
        inventory.release(a,f.station,f.gas,bd("30"),"junit");decimal("70",pool(f).getReserved());
        jdbc.update("update gas_order set status='CLOSED' where order_id=?",c);
        assertThrows(ServiceException.class,()->inventory.release(c,f.station,f.gas,bd("50"),"junit"));
        decimal("70",pool(f).getReserved());decimal("70",ledger.sumOrderReserved(b,pool(f).getPoolId()));
        assertEquals(0L,count("gas_inventory_reservation",c));
    }

    @Test void testConsumeUsesServerSideReservedQty() throws Exception {
        Fixture f=fixture("CNG","100");receive(f,f.batch,"100","2026-11-01 08:00:00");
        long order=paid(f,"30",true);consume(f,order,"40","1000");
        decimal("0",pool(f).getReserved());decimal("40",pool(f).getConsumed());
        decimal("30",quantity("select ended_qty from gas_inventory_reservation where order_id=?",order));
        long other=paid(f,"30",false);jdbc.update("update gas_order set status='CLOSED' where order_id=?",other);
        assertThrows(ServiceException.class,()->inventory.reserve(other,f.station,f.gas,bd("-1"),"junit"));
        assertThrows(ServiceException.class,()->inventory.release(other,f.station,f.gas,bd("-1"),"junit"));
        decimal("0",pool(f).getReserved());
    }

    @Test void testNegativeAdjustProtectsReservedStock() throws Exception {
        Fixture f=fixture("CNG","100");GasPurchaseReceipt r=receive(f,f.batch,"100","2026-11-01 08:00:00");paid(f,"80",true);
        ServiceException rejected=assertThrows(ServiceException.class,()->inventory.adjust(f.station,f.gas,r.getReceiptId(),bd("-30"),"盘点","junit"));
        assertTrue(rejected.getMessage().contains("有效预占"));decimal("0",pool(f).getAdjusted());decimal("80",pool(f).getReserved());
    }

    private Fixture fixture(String gas,String capacity) {
        Fixture f=new Fixture();f.gas=gas;fixtures.add(f);
        tx.executeWithoutResult(status->{
            String tag="m2-inv-"+UUID.randomUUID().toString().replace("-","").substring(0,20);
            f.buyer=insert("insert into gas_buyer(buyer_name,status) values(?,'0')",tag);
            f.dept=insert("insert into sys_dept(parent_id,ancestors,dept_name,order_num,status,del_flag) values(100,'0,100',?,99,'0','0')",tag);
            f.station=insert("insert into gas_station(station_code,station_name,buyer_id,dept_id,qr_token,status) values(?,?,?,?,?,'0')",tag,tag,f.buyer,f.dept,tag);
            f.gun=insert("insert into gas_gun(station_id,gun_no,gas_type,status) values(?,1,?,'0')",f.station,gas);
            f.member=insert("insert into gas_member(openid,status) values(?,'0')",tag);
            f.staff=insert("insert into sys_user(login_name,user_name,dept_id,status,del_flag) values(?,?,?,'0','0')",tag,tag,f.dept);
            f.merchant=insert("insert into gas_buyer_merchant(buyer_id,channel,merchant_no,status) values(?,'LAKALA',?,'0')",f.buyer,tag);
            f.batch=batch(f,capacity);
        });
        System.out.println("M2 inventory fixture IDs: buyer="+f.buyer+", station="+f.station+", dept="+f.dept+", member="+f.member+", staff="+f.staff);
        return f;
    }
    private long batch(Fixture f,String capacity) {
        return insert("insert into gas_purchase_batch(batch_no,buyer_id,station_id,gas_type,purchase_date,qty,unit_price,amount) values(?,?,?,?,curdate(),?,3,?)",
            "m2b-"+UUID.randomUUID().toString().replace("-","").substring(0,20),f.buyer,f.station,f.gas,bd(capacity),bd(capacity).multiply(bd("3")));
    }
    private GasPurchaseReceipt receive(Fixture f,long batch,String qty,String date) throws Exception {
        GasPurchaseReceipt r=new GasPurchaseReceipt();r.setBatchId(batch);r.setQty(bd(qty));r.setReceivedAt(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").parse(date));r.setCreateBy("junit");return inventory.receive(r);
    }
    private long paid(Fixture f,String estimate,boolean reserve) {
        return tx.execute(status->{
            String no="m2o-"+UUID.randomUUID().toString().replace("-","").substring(0,20);BigDecimal amount=bd(estimate).multiply(bd("3.5"));
            long order=insert("insert into gas_order(order_no,source,status,buyer_id,station_id,gun_id,gun_no,gas_type,member_id,unit_price,order_amount,pay_amount,est_volume,merchant_id,paid_at,create_time) values(?,'SELF','PAID',?,?,?,1,?,?,3.5,?,?,?,?,sysdate(),sysdate())",no,f.buyer,f.station,f.gun,f.gas,f.member,amount,amount,bd(estimate),f.merchant);
            f.orders.add(order);
            long payment=insert("insert into gas_pay_txn(order_id,merchant_id,out_trade_no,amount,status,paid_at,create_time) values(?,?,?,?,'SUCCESS',sysdate(),sysdate())",order,f.merchant,no,amount);
            reservationRecovery.recordPaidIntent(order,payment);
            if(reserve)inventory.reserve(order,f.station,f.gas,bd(estimate),"junit");
            return order;
        });
    }
    private void consume(Fixture f,long order,String actual,String suppliedReservation) {
        tx.executeWithoutResult(status->{
            inventory.consume(order,f.station,f.gas,bd(actual),bd(suppliedReservation),"junit");
            assertEquals(1,jdbc.update("update gas_order set status='COMPLETED',actual_volume=?,redeem_staff_id=?,completed_at=sysdate() where order_id=? and status='PAID'",bd(actual),f.staff,order));
        });
    }
    private long insert(String sql,Object... args) {
        GeneratedKeyHolder key=new GeneratedKeyHolder();
        jdbc.update(c->{var ps=c.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);for(int i=0;i<args.length;i++)ps.setObject(i+1,args[i]);return ps;},key);
        assertNotNull(key.getKey());return key.getKey().longValue();
    }
    private GasInventoryPool pool(Fixture f){return inventory.selectPoolByStationGas(f.station,f.gas);}
    private BigDecimal quantity(String sql,long id){return jdbc.queryForObject(sql,BigDecimal.class,id);}
    private long count(String table,long order){return jdbc.queryForObject("select count(*) from "+table+" where order_id=?",Long.class,order);}
    private static BigDecimal bd(String s){return new BigDecimal(s);}
    private static void decimal(String expected,BigDecimal actual){assertNotNull(actual);assertEquals(0,bd(expected).compareTo(actual));}

    @AfterEach void cleanup() {
        assertTrue(workersStopped,"refuse cleanup while a worker might still write");
        for(Fixture f:fixtures)tx.executeWithoutResult(status->{
            for(long order:f.orders) {
                for(String table:List.of("gas_inventory_allocation","gas_inventory_consumption","gas_inventory_reservation","gas_inventory_reserve_task","gas_order_log","gas_pay_txn"))jdbc.update("delete from "+table+" where order_id=?",order);
                jdbc.update("delete from gas_order where order_id=?",order);
            }
            if(f.buyer>0) {
                jdbc.update("delete from gas_inventory_ledger where pool_id in (select pool_id from gas_inventory_pool where buyer_id=?)",f.buyer);
                for(String table:List.of("gas_remind","gas_purchase_receipt","gas_inventory_pool","gas_purchase_batch","gas_buyer_merchant"))jdbc.update("delete from "+table+" where buyer_id=?",f.buyer);
            }
            if(f.gun>0)jdbc.update("delete from gas_gun where gun_id=?",f.gun);
            if(f.member>0)jdbc.update("delete from gas_member where member_id=?",f.member);
            if(f.staff>0)jdbc.update("delete from sys_user where user_id=?",f.staff);
            if(f.station>0)jdbc.update("delete from gas_station where station_id=?",f.station);
            if(f.buyer>0)jdbc.update("delete from gas_buyer where buyer_id=?",f.buyer);
            if(f.dept>0)jdbc.update("delete from sys_dept where dept_id=?",f.dept);
        });
    }
    private static final class Fixture {
        long buyer,dept,station,gun,member,staff,merchant,batch;String gas;final List<Long> orders=new ArrayList<>();
    }
}
