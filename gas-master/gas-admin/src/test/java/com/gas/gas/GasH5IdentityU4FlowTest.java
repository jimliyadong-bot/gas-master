package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import com.fasterxml.jackson.databind.*;
import com.gas.framework.shiro.service.SysPasswordService;
import com.gas.gas.mapper.*;
import com.gas.gas.pay.*;
import com.gas.gas.service.*;
import com.gas.gas.service.impl.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** U4 adaptation of the ten M1-M4 ACTIVE scenarios to real V1 OAuth/mobile/admin binding.
 * Every application table is owned and rewritten; original M2 ACTIVE is read-only.
 * Explicit localhost ACTIVE acceptance. No legacy gate bypass, formal business DDL, global dispatch or real channel.
 * New generated station/buyer/user/member scopes only. All fixture inserts commit atomically;
 * cleanup is scoped to captured IDs, never prefixes or pre-existing business/accounting records.
 * Test-created refund permissions belong ONLY to the generated role/user and are removed afterward.
 */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_H5_IDENTITY_U4",matches="true")
@org.springframework.context.annotation.Import({H5IdentityU4Configuration.class, FixtureGateway.class, OwnedChannelFixtures.class})
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(classes=com.gas.GasApplication.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "gas.h5.identity-v1.enabled=true","server.address=127.0.0.1","spring.quartz.auto-startup=false","spring.quartz.job-store-type=memory",
    "spring.datasource.druid.master.url=jdbc:mysql://127.0.0.1:3306/ry?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
    "spring.datasource.druid.slave.enabled=false","ruoyi.addressEnabled=false",
    "shiro.user.captchaEnabled=false","csrf.enabled=true","logging.level.com.gas=INFO"})
class GasH5IdentityU4FlowTest {
    @LocalServerPort int port;
    @Autowired DataSource datasource;
    @Autowired H5IdentityU4Fixture owned;
    @Autowired org.apache.ibatis.session.SqlSessionFactory sqlSessions;
    private HttpClient adminHttp; private String adminCsrf, adminLogin, adminPassword; private long identityAdmin;
    private final Map<Long,String> personas=new HashMap<>();
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired InventoryAccountingGate gate;
    @Autowired SysPasswordService passwords;
    @Autowired RefundDispatcher dispatcher;
    @Autowired RefundSettlementService settlement;
    @Autowired GasRefundMapper refunds;
    @Autowired GasBuyerMerchantMapper merchants;
    @Autowired FixtureGateway provider;
    @Autowired OwnedChannelFixtures.Inbox smsInbox;
    @Autowired com.gas.gas.service.IH5OrderService testedOrders;
    @Autowired com.gas.gas.mapper.GasPayTxnMapper testedPayments;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean InventoryReservationV2Service recovery;
    private final ObjectMapper json=new ObjectMapper();
    private final HttpClient http=HttpClient.newBuilder().cookieHandler(new java.net.CookieManager()).connectTimeout(Duration.ofSeconds(5)).build();
    private final List<Fixture> fixtures=new ArrayList<>();
    private final Set<String> openids=new LinkedHashSet<>(), phones=new LinkedHashSet<>();
    private final Map<String,Integer> expectedAudits=new HashMap<>();
    private Map<String,Object> activeBefore;
    private boolean browserStopped=true;
    private record Consumer(long id,String token) { }
    private record Order(long id,String no,Consumer customer) { }
    private static class Fixture {
        long buyer,station,dept,gun,merchant,manager,staff;
        Long role,menu; String tag,login,password,staffLogin,staffPassword,managerJwt,staffJwt;
        long shift;
    }

    @BeforeEach void guard() throws Exception {
        try(var c=datasource.getConnection()) {
            URI uri=URI.create(c.getMetaData().getURL().substring(5));
            assertEquals("127.0.0.1",uri.getHost());assertEquals(3306,uri.getPort());assertEquals("/ry",uri.getPath());assertEquals("ry",c.getCatalog());
        }
        assertSame(owned.source,datasource);assertSame(owned.source,jdbc.getDataSource());
        assertSame(owned.source,sqlSessions.getConfiguration().getEnvironment().getDataSource());
        assertTrue(owned.owner.startsWith("u4_"));assertTrue(owned.tables.contains("sys_user"));
        assertFalse(org.mockito.Mockito.mockingDetails(gate).isMock());gate.requireActive();
        activeBefore=jdbc.queryForMap("select * from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2'");
        assertEquals("ACTIVE",activeBefore.get("stage"));
        setupIdentityAdmin();
        assertEquals(2,jdbc.queryForObject("select count(*) from sys_role where role_key in ('gas_station_admin','gas_staff') and status='0' and del_flag='0'",Integer.class));
    }

    @Test void m1RealOauthBindingReceiptReplayAndSameBuyerStationIsolation() throws Exception {
        Fixture a=fixture(null),b=fixture(a.buyer);
        loginStaff(a);loginStaff(b);
        long batch=batch(a,"100");
        long first=receive(a,batch,"60","first-receipt");
        assertEquals(first,receive(a,batch,"60","first-receipt"));
        reject(post("/api/h5/m/batches/"+batch+"/receipts",a.managerJwt,receipt("first-receipt","59")));
        reject(post("/api/h5/m/batches/"+batch+"/receipts",b.managerJwt,receipt("cross-station","1")));
        reject(post("/api/h5/m/batches/"+batch+"/receipts",a.staffJwt,receipt("wrong-role","1")));
        reject(get("/api/h5/m/batches/"+batch,b.managerJwt));
        receive(a,batch,"40","last-receipt");
        reject(post("/api/h5/m/batches/"+batch+"/receipts",a.managerJwt,receipt("over-receipt","0.01")));
        number("100","select total_in from gas_inventory_pool where station_id=?",a.station);
        assertEquals(2,count("select count(*) from gas_purchase_receipt where station_id=?",a.station));
        assertEquals(0,count("select count(*) from gas_inventory_pool where station_id=?",b.station));
        System.out.println("ACTIVE_FLOW: M1_OAUTH_BIND_RECEIVE_REPLAY_CROSS_STATION_PASS");
    }

    @Test void paymentReservationRealVerificationFifoPendingAndReplenishment() throws Exception {
        Fixture f=fixture(null);loginStaff(f);
        long batch=batch(f,"200"),r1=receive(f,batch,"40","fifo-first"),r2=receive(f,batch,"60","fifo-second");
        Consumer member=consumer();long coupon=coupon(f,member);
        Order order=paid(f,member,"280.00",coupon);
        number("260","select pay_amount from gas_order where order_id=?",order.id);
        number("80","select reserved_qty from gas_inventory_reservation where order_id=?",order.id);
        number("80","select reserved from gas_inventory_pool where station_id=?",f.station);
        String proof=inspect(f,order);
        Map<String,Object> command=redeemCommand(f,proof,"120");
        ok(post("/api/h5/s/redeem",f.staffJwt,command));ok(post("/api/h5/s/redeem",f.staffJwt,command));
        reject(post("/api/h5/s/redeem",f.staffJwt,redeemCommand(f,proof,"119")));
        assertEquals("COMPLETED",state(order));
        number("120","select consumed from gas_inventory_pool where station_id=?",f.station);
        number("0","select reserved from gas_inventory_pool where station_id=?",f.station);
        number("20","select pending_qty from gas_inventory_consumption where order_id=?",order.id);
        number("-20","select total_in+adjusted-consumed-reserved from gas_inventory_pool where station_id=?",f.station);
        number("40","select qty from gas_inventory_allocation where order_id=? and receipt_id=?",order.id,r1);
        number("60","select qty from gas_inventory_allocation where order_id=? and receipt_id=?",order.id,r2);
        receive(f,batch,"50","fifo-replenish");
        number("0","select pending_qty from gas_inventory_consumption where order_id=?",order.id);
        number("30","select total_in+adjusted-consumed-reserved from gas_inventory_pool where station_id=?",f.station);
        assertEquals(1,count("select count(*) from gas_inventory_ledger where order_ref=? and biz_type='CONSUME_TOTAL'",order.id));
        assertEquals(0,count("select count(*) from gas_purchase_receipt where station_id=? and qty+adjusted-consumed<0",f.station));
        reject(post(refundPath(order),member.token,Map.of("requestKey",key(),"reason","已核销不能退款")));
        System.out.println("ACTIVE_FLOW: M2_PAYMENT_M3_REDEEM_FIFO_PENDING_REPLENISH_PASS");
    }

    @Test void customerConcurrentRefundReplaySuccessReleasesOnceAndInvalidatesProof() throws Exception {
        Fixture f=stocked();Consumer member=consumer(),other=consumer();long coupon=coupon(f,member);
        Order order=paid(f,member,"280.00",coupon);String proof=inspect(f,order);
        String key=key();Map<String,Object> command=Map.of("requestKey",key,"reason","本地闭环退款");
        reject(post(refundPath(order),other.token,command));
        var workers=Executors.newFixedThreadPool(2);
        try {
            var results=workers.invokeAll(List.<Callable<JsonNode>>of(()->post(refundPath(order),member.token,command),()->post(refundPath(order),member.token,command)));
            for(var result:results)ok(result.get(30,TimeUnit.SECONDS));
        } finally {workers.shutdownNow();assertTrue(workers.awaitTermination(10,TimeUnit.SECONDS));}
        assertEquals(1,count("select count(*) from gas_refund where order_id=?",order.id));
        reject(post(refundPath(order),member.token,Map.of("requestKey",key,"reason","换了原因")));
        assertEquals("REFUNDING",state(order));number("80","select reserved from gas_inventory_pool where station_id=?",f.station);
        reject(post("/api/h5/s/redeem",f.staffJwt,redeemCommand(f,proof,"80")));
        reject(get("/api/h5/c/order/"+order.no+"/token",member.token));
        long refund=refundId(order);assertNotNull(dispatcher.dispatch(refund).outcome());
        assertEquals("PROCESSING",refunds.find(refund).getChannelStatus());assertEquals("REFUNDING",state(order));
        finish(refund,RefundResult.Status.SUCCESS);
        assertEquals("REFUNDED",state(order));number("260","select refunded_amount from gas_order where order_id=?",order.id);
        number("0","select reserved from gas_inventory_pool where station_id=?",f.station);
        assertEquals("UNUSED",text("select status from gas_coupon where coupon_id=?",coupon));
        assertEquals(1,count("select count(*) from gas_inventory_ledger where order_ref=? and biz_type='RELEASE'",order.id));
        assertEquals(RefundSettlementService.Outcome.SUCCESS,settlement.settle(refund));
        ok(post(refundPath(order),member.token,command));
        assertEquals(1,count("select count(*) from gas_inventory_ledger where order_ref=? and biz_type='RELEASE'",order.id));
        assertEquals(0,count("select count(*) from gas_inventory_consumption where order_id=?",order.id));
        System.out.println("ACTIVE_FLOW: M4_CONCURRENT_APPLY_PROCESSING_SUCCESS_RELEASE_COUPON_PROOF_PASS");
    }

    @Test void finalFailureKeepsReservationCouponAndRequiresFreshProof() throws Exception {
        Fixture f=stocked();Consumer member=consumer();long coupon=coupon(f,member);
        Order order=paid(f,member,"280.00",coupon);String old=inspect(f,order);
        ok(post(refundPath(order),member.token,Map.of("requestKey",key(),"reason","测试明确未退")));
        long refund=refundId(order);dispatcher.dispatch(refund);finish(refund,RefundResult.Status.FAILED_FINAL);
        assertEquals("PAID",state(order));assertEquals("FAILED",refunds.find(refund).getStatus());
        number("80","select reserved from gas_inventory_pool where station_id=?",f.station);
        assertEquals("USED",text("select status from gas_coupon where coupon_id=?",coupon));
        reject(post("/api/h5/s/redeem",f.staffJwt,redeemCommand(f,old,"80")));
        String fresh=inspect(f,order);assertFalse(old.equals(fresh),"refund failure must not revive proof");
        ok(post("/api/h5/s/redeem",f.staffJwt,redeemCommand(f,fresh,"80")));
        assertEquals("COMPLETED",state(order));
        assertEquals(0,count("select count(*) from gas_inventory_ledger where order_ref=? and biz_type='RELEASE'",order.id));
        System.out.println("ACTIVE_FLOW: M4_FAILED_FINAL_PAID_FRESH_PROOF_REDEEM_PASS");
    }

    @Test void failedAttemptCanBeRetriedAndExpiredCouponIsNotExtended() throws Exception {
        Fixture f=stocked();Consumer member=consumer();long coupon=coupon(f,member);
        Order order=paid(f,member,"280.00",coupon);
        ok(post(refundPath(order),member.token,Map.of("requestKey",key(),"reason","第一次失败")));
        long first=refundId(order);dispatcher.dispatch(first);finish(first,RefundResult.Status.FAILED_FINAL);
        String next=key();ok(post(refundPath(order),member.token,Map.of("requestKey",next,"reason","确认最终失败后新尝试")));
        long second=refundId(order);assertNotEquals(first,second);
        // Time fixture only; never fabricate a channel/order/accounting result.
        jdbc.update("update gas_coupon set expire_at=date_sub(now(),interval 1 minute) where coupon_id=? and member_id=?",coupon,member.id);
        Object expiry=jdbc.queryForObject("select expire_at from gas_coupon where coupon_id=?",Object.class,coupon);
        dispatcher.dispatch(second);finish(second,RefundResult.Status.SUCCESS);
        assertEquals("REFUNDED",state(order));assertEquals("EXPIRED",text("select status from gas_coupon where coupon_id=?",coupon));
        assertEquals(expiry,jdbc.queryForObject("select expire_at from gas_coupon where coupon_id=?",Object.class,coupon));
        assertEquals(1,count("select count(*) from gas_refund where order_id=? and status='SUCCESS'",order.id));
        assertEquals(1,count("select count(*) from gas_inventory_ledger where order_ref=? and biz_type='RELEASE'",order.id));
        System.out.println("ACTIVE_FLOW: M4_NEW_ATTEMPT_EXPIRED_COUPON_NOT_EXTENDED_PASS");
    }

    @Test void realAdminBrowserCookieDoubleCsrfScopeAndRefundPage() throws Exception {
        Fixture f=stocked(),other=stocked();Consumer member=consumer();
        Order order=paid(f,member,"35",null),foreign=paid(other,member,"35",null);
        grantFixtureRefundOnly(f);
        browser(Map.of("mode","admin","backend",base(),"login",f.login,"password",f.password,
                "deniedLogin",f.staffLogin,"deniedPassword",f.staffPassword,"orderNo",order.no,"foreignOrderNo",foreign.no));
        long refund=refundId(order);assertEquals("ADMIN",refunds.find(refund).getSource());
        assertEquals(f.manager,refunds.find(refund).getActorId());assertEquals(member.id,refunds.find(refund).getMemberId());
        assertEquals(0,count("select count(*) from gas_refund where order_id=?",foreign.id));
        dispatcher.dispatch(refund);finish(refund,RefundResult.Status.SUCCESS);
        assertEquals("REFUNDED",state(order));assertEquals("PAID",state(foreign));
        System.out.println("ACTIVE_FLOW: ADMIN_REAL_BROWSER_COOKIE_SHIRO_DUAL_CSRF_SCOPE_PASS");
    }

    @Test void realH5BrowserRefundPersistedAcrossReload() throws Exception {
        Fixture f=stocked();Consumer member=consumer();Order order=paid(f,member,"35",null);
        browser(Map.of("mode","h5","backend",base(),"token",member.token,"orderNo",order.no));
        assertEquals(1,count("select count(*) from gas_refund where order_id=?",order.id));
        long refund=refundId(order);dispatcher.dispatch(refund);finish(refund,RefundResult.Status.SUCCESS);
        assertEquals("REFUNDED",state(order));
        System.out.println("ACTIVE_FLOW: H5_REAL_BROWSER_REFUND_PERSISTENCE_PASS");
    }

    @Test void pendingReservationRefundFailureResumesAndSuccessCancelsWithoutFakeRelease() throws Exception {
        Fixture f=stocked();Consumer member=consumer();
        Order first=created(f,member,"280",null),second=created(f,member,"280",null);
        pay(first);
        // Already-paid facts may exceed available inventory; insufficiency does NOT imply recovery failure.
        // Inject only this owned order's post-commit recovery outage, retaining real paid/task transactions.
        org.mockito.Mockito.doThrow(new IllegalStateException("OWNED_FIXTURE_RECOVERY_OUTAGE")).when(recovery).tryRecover(second.id);
        try {pay(second);} finally {org.mockito.Mockito.doCallRealMethod().when(recovery).tryRecover(second.id);}
        number("80","select reserved from gas_inventory_pool where station_id=?",f.station);
        assertEquals("PENDING",text("select task_status from gas_inventory_reserve_task where order_id=?",second.id));
        assertEquals(0,count("select count(*) from gas_inventory_reservation where order_id=?",second.id));
        ok(post(refundPath(second),member.token,Map.of("requestKey",key(),"reason","未预占退款测试")));
        assertEquals("PAUSED",text("select task_status from gas_inventory_reserve_task where order_id=?",second.id));
        assertEquals("REFUND_HOLD",text("select last_error_code from gas_inventory_reserve_task where order_id=?",second.id));
        long failed=refundId(second);dispatcher.dispatch(failed);finish(failed,RefundResult.Status.FAILED_FINAL);
        assertEquals("PENDING",text("select task_status from gas_inventory_reserve_task where order_id=?",second.id));
        ok(post(refundPath(second),member.token,Map.of("requestKey",key(),"reason","未预占成功退款")));
        long success=refundId(second);dispatcher.dispatch(success);finish(success,RefundResult.Status.SUCCESS);
        assertEquals("CANCELLED",text("select task_status from gas_inventory_reserve_task where order_id=?",second.id));
        assertEquals(0,count("select count(*) from gas_inventory_ledger where order_ref=? and biz_type='RELEASE'",second.id));
        number("80","select reserved from gas_inventory_pool where station_id=?",f.station);
        assertEquals("PAID",state(first));
        System.out.println("ACTIVE_FLOW: M4_PENDING_HOLD_RESUME_CANCEL_NO_FAKE_RELEASE_PASS");
    }

    @Test void concurrentRedeemAndRefundHaveOnlyOneWinner() throws Exception {
        Fixture f=stocked();Consumer member=consumer();var workers=Executors.newFixedThreadPool(2);
        try {
            for(int i=0;i<4;i++) {
                Order order=paid(f,member,"35",null);String proof=inspect(f,order);var barrier=new CyclicBarrier(2);
                var calls=workers.invokeAll(List.<Callable<JsonNode>>of(
                    ()->{barrier.await(10,TimeUnit.SECONDS);return post(refundPath(order),member.token,Map.of("requestKey",key(),"reason","退款核销并发"));},
                    ()->{barrier.await(10,TimeUnit.SECONDS);return post("/api/h5/s/redeem",f.staffJwt,redeemCommand(f,proof,"10"));}));
                int successes=0;for(var result:calls){JsonNode body=result.get(30,TimeUnit.SECONDS);assertTrue(body.has("code"));if(body.path("code").asInt()==0)successes++;}
                assertEquals(1,successes);String state=state(order);
                if("REFUNDING".equals(state)) {
                    assertEquals(0,count("select count(*) from gas_inventory_consumption where order_id=?",order.id));
                    long refund=refundId(order);dispatcher.dispatch(refund);finish(refund,RefundResult.Status.SUCCESS);
                } else {assertEquals("COMPLETED",state);assertEquals(0,count("select count(*) from gas_refund where order_id=?",order.id));}
            }
        } finally {workers.shutdownNow();assertTrue(workers.awaitTermination(10,TimeUnit.SECONDS));}
        number("0","select reserved from gas_inventory_pool where station_id=?",f.station);
        System.out.println("ACTIVE_FLOW: M3_M4_CONCURRENT_REDEEM_REFUND_SINGLE_WINNER_PASS");
    }

    @Test void realStaffBrowserDecodesQrRecoversProofAndCompletesOnce() throws Exception {
        Fixture f=stocked();Consumer member=consumer();Order order=paid(f,member,"35",null);
        browser(Map.of("mode","redeem","backend",base(),"token",member.token,"staffToken",f.staffJwt,"orderNo",order.no));
        assertEquals("COMPLETED",state(order));number("12","select actual_qty from gas_inventory_consumption where order_id=?",order.id);
        number("0","select reserved from gas_inventory_pool where station_id=?",f.station);
        assertEquals(1,count("select count(*) from gas_inventory_ledger where order_ref=? and biz_type='CONSUME_TOTAL'",order.id));
        System.out.println("ACTIVE_FLOW: M3_REAL_STAFF_BROWSER_QR_RECOVERY_ACTUAL_VOLUME_PASS");
    }

    @Test void realThreeIdentityBrowserManagerReceiptAndAdminBinding()throws Exception {
        Fixture f=fixture(null);loginStaff(f);Consumer member=consumer();
        browser(Map.of("mode","identity","backend",base(),"managerToken",f.managerJwt,"staffToken",f.staffJwt,"consumerToken",member.token,"memberId",Long.toString(member.id),"stationId",Long.toString(f.station),"login",adminLogin,"password",adminPassword,"phone","199"+String.format("%08d",member.id)));
        number("10","select total_in from gas_inventory_pool where station_id=?",f.station);
        assertEquals(1,count("select count(*) from gas_purchase_receipt where station_id=?",f.station));
        assertEquals("STAFF",text("select role_code from gas_h5_identity_binding where active_member_id=?",member.id));
        reject(get("/api/h5/c/me",member.token));
        assertEquals("STAFF",ok(get("/api/h5/c/me",login(personas.get(member.id)).token)).path("data").path("role").asText());
        System.out.println("U4_REAL_THREE_PERSONAS_MANAGER_RECEIPT_ADMIN_BIND_PASS");
    }

    @Test void h5AdminFreshScopeAndWorkRevocationRemainSeparateFromBackendAccount()throws Exception {
        Fixture f=fixture(null);loginStaff(f);Consumer unbound=consumer();
        reject(post("/api/h5/staff/bind",unbound.token,Map.of("loginName",f.staffLogin,"password",f.staffPassword)));
        assertEquals(0,count("select count(*) from sys_logininfor where login_name=?",f.staffLogin));
        var work=ok(get("/api/h5/c/me",f.staffJwt)).path("data");long member=work.path("memberId").asLong();
        long version=work.path("authVersion").asLong();
        change(member,version,"DISABLE",null,null);assertEquals(401,send("GET","/api/h5/s/workbench",f.staffJwt,null).statusCode());
        ok(post("/api/h5/s/shift/"+f.shift+"/force-end",f.managerJwt,Map.of("reason","U4 disabled employee handover")));
        change(member,version+1,"ENABLE",null,null);assertEquals(401,send("GET","/api/h5/c/me",f.staffJwt,null).statusCode());
        String code=personas.get(member);assertEquals("STAFF",ok(get("/api/h5/c/me",login(code).token)).path("data").path("role").asText());
        jdbc.update("update sys_user set dept_id=? where user_id=?",f.dept,identityAdmin);
        jdbc.update("update sys_role r join sys_user_role ur on ur.role_id=r.role_id set r.data_scope='3' where ur.user_id=?",identityAdmin);
        var list=json.readTree(adminForm("/gas/h5User/list","").body());assertEquals(0,list.path("code").asInt());
        for(var row:list.path("rows")){assertEquals(Long.toString(f.station),row.path("stationId").asText());assertNotEquals(Long.toString(unbound.id),row.path("memberId").asText());}
        var detail=adminHttp.send(HttpRequest.newBuilder(URI.create(base()+"/gas/h5User/"+unbound.id)).header("X-Requested-With","XMLHttpRequest").GET().build(),HttpResponse.BodyHandlers.ofString());reject(json.readTree(detail.body()));
        jdbc.update("update sys_menu m join sys_role_menu rm on rm.menu_id=m.menu_id join sys_user_role ur on ur.role_id=rm.role_id set m.perms='gas:order:list' where ur.user_id=? and m.perms='gas:h5User:*'",identityAdmin);
        reject(json.readTree(adminForm("/gas/h5User/list","").body()));
        System.out.println("U4_FRESH_HTTP_SCOPE_REVOCATION_AND_BACKEND_SEPARATION_PASS");
    }
    private HttpResponse<byte[]> adminForm(String path,String body)throws Exception {
        return adminHttp.send(HttpRequest.newBuilder(URI.create(base()+path)).header("X-Requested-With","XMLHttpRequest").header("X-CSRF-Token",adminCsrf).header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofByteArray());
    }
    @Test void h5HandoverAdminOrderAndExcelReconcileSameActualAccounting()throws Exception {
        Fixture f=stocked();Consumer member=consumer();Order order=paid(f,member,"35",null);String proof=inspect(f,order);
        ok(post("/api/h5/s/redeem",f.staffJwt,redeemCommand(f,proof,"12")));
        ok(post("/api/h5/s/shift/"+f.shift+"/end",f.staffJwt,Map.of()));
        var summary=ok(get("/api/h5/s/shift/"+f.shift+"/summary",f.staffJwt)).path("data");assertEquals(1,summary.path("redeemCount").asInt());assertEquals(0,new BigDecimal("12").compareTo(summary.path("cngVolume").decimalValue()));
        assertEquals(0,new BigDecimal("35").compareTo(summary.path("completedPayAmount").decimalValue()));
        String filter="orderNo="+order.no;
        var rows=json.readTree(adminForm("/gas/order/list",filter).body());assertEquals(1,rows.path("total").asInt());var row=rows.path("rows").get(0);
        assertEquals(0,new BigDecimal("12").compareTo(row.path("consumedQty").decimalValue()));assertEquals(0,new BigDecimal("12").compareTo(row.path("actualVolume").decimalValue()));
        String actor=text("select redeem_h5_name from gas_order where order_id=?",order.id);assertEquals(actor,row.path("redeemStaffName").asText());
        long actorId=jdbc.queryForObject("select redeem_h5_member_id from gas_order where order_id=?",Long.class,order.id);
        String recordsPath="/gas/order/records/"+order.no+"?kind=VERIFICATIONS&pageNum=1&pageSize=20";
        var records=json.readTree(adminHttp.send(HttpRequest.newBuilder(URI.create(base()+recordsPath)).GET().build(),HttpResponse.BodyHandlers.ofString()).body());
        assertEquals(1,records.path("total").asInt());var verification=records.path("rows").get(0);
        assertEquals("H5",verification.path("actorType").asText());assertEquals(Long.toString(actorId),verification.path("actorId").asText());assertEquals(actor,verification.path("actorName").asText());
        assertTrue(verification.path("staffId").isNull() || verification.path("staffId").isMissingNode());
        // Deliberate numeric collision: historical backend actor remains explicitly separate.
        long legacyShift=tx.execute(status->{jdbc.update("insert into gas_shift(station_id,user_id,staff_name,started_at,ended_at,active_flag) values(?,?,'历史同号员工',now(),now(),null)",f.station,actorId);return id();});
        jdbc.update("insert into gas_redeem_verification(verification_id,order_id,station_id,staff_id,shift_id,token_id,token_digest,state_log_id,verification_status,verified_at,expires_at) values(?,?,?,?,?,9223372036854775806,?,0,'INVALIDATED',now(6),date_add(now(6),interval 30 minute))",key(),order.id,f.station,actorId,legacyShift,key()+key());
        records=json.readTree(adminHttp.send(HttpRequest.newBuilder(URI.create(base()+recordsPath)).GET().build(),HttpResponse.BodyHandlers.ofString()).body());
        assertEquals(2,records.path("total").asInt());
        var sources=new HashSet<String>();for(var v:records.path("rows")){assertEquals(Long.toString(actorId),v.path("actorId").asText());sources.add(v.path("actorType").asText());if("BACKEND".equals(v.path("actorType").asText()))assertEquals("历史同号员工",v.path("actorName").asText());}
        assertEquals(Set.of("H5","BACKEND"),sources);
        browser(Map.of("mode","trace","backend",base(),"login",adminLogin,"password",adminPassword,"orderNo",order.no,"actorId",Long.toString(actorId),"actorName",actor));
        assertNull(jdbc.queryForObject("select redeem_staff_id from gas_order where order_id=?",Long.class,order.id));
        byte[] data=adminForm("/gas/order/export",filter).body();
        try(var workbook=org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(data))){
            var sheet=workbook.getSheetAt(0);assertEquals(1,sheet.getLastRowNum());var headers=new HashMap<String,Integer>();for(var cell:sheet.getRow(0))headers.put(cell.toString(),cell.getColumnIndex());
            assertEquals(order.no,sheet.getRow(1).getCell(headers.get("订单号")).toString());assertEquals(actor,sheet.getRow(1).getCell(headers.get("核销员工")).toString());
            assertEquals(0,new BigDecimal("12").compareTo(new BigDecimal(new org.apache.poi.ss.usermodel.DataFormatter().formatCellValue(sheet.getRow(1).getCell(headers.get("实际消耗记账量"))))));
        }
        number("88","select total_in+adjusted-consumed-reserved from gas_inventory_pool where station_id=?",f.station);
        System.out.println("U4_H5_ADMIN_EXCEL_SAME_FIXTURE_RECONCILIATION_PASS");
    }

    private Fixture fixture(Long sharedBuyer) {
        Fixture f=tx.execute(status->{
            Fixture a=new Fixture();a.tag="M14-"+key().substring(0,12);
            if(sharedBuyer==null){jdbc.update("insert into gas_buyer(buyer_name,status) values(?,'0')",a.tag);a.buyer=id();}else a.buyer=sharedBuyer;
            jdbc.update("insert into sys_dept(parent_id,ancestors,dept_name,status,del_flag) values(100,'0,100',?,'0','0')",a.tag);a.dept=id();
            jdbc.update("insert into gas_station(buyer_id,dept_id,station_code,station_name,qr_token,status) values(?,?,?,?,?,'0')",a.buyer,a.dept,a.tag,a.tag,key());a.station=id();
            jdbc.update("insert into gas_gun(station_id,gun_no,gas_type,status) values(?,1,'CNG','0')",a.station);a.gun=id();
            jdbc.update("insert into gas_gun_price(gun_id,price,effective_from) values(?,3.5,date_sub(now(),interval 1 minute))",a.gun);
            if(sharedBuyer==null){jdbc.update("insert into gas_buyer_merchant(buyer_id,channel,merchant_no,status) values(?,'LAKALA',?,'0')",a.buyer,a.tag);a.merchant=id();}
            else a.merchant=jdbc.queryForObject("select merchant_id from gas_buyer_merchant where buyer_id=?",Long.class,a.buyer);
            a.login="m14m"+key().substring(0,12);a.staffLogin="m14s"+key().substring(0,12);
            a.password=key().substring(0,16);a.staffPassword=key().substring(0,16);
            a.manager=user(a,a.login,a.password,"gas_station_admin");a.staff=user(a,a.staffLogin,a.staffPassword,"gas_staff");
            return a;
        });fixtures.add(f);return f;
    }
    private long user(Fixture f,String login,String password,String roleKey) {
        String salt=key().substring(0,6);
        jdbc.update("insert into sys_user(login_name,user_name,password,salt,status,del_flag,dept_id,pwd_update_date) values(?,?,?,?,'0','0',?,now())",login,login,passwords.encryptPassword(login,password,salt),salt,f.dept);
        long user=id();jdbc.update("insert into sys_user_role(user_id,role_id) select ?,role_id from sys_role where role_key=? and status='0' and del_flag='0'",user,roleKey);return user;
    }
    private void loginStaff(Fixture f) throws Exception {
        f.managerJwt=bindWork(f.station,"STATION_ADMIN");f.staffJwt=bindWork(f.station,"STAFF");
        f.shift=ok(post("/api/h5/s/shift/start",f.staffJwt,Map.of())).path("data").path("shiftId").asLong();assertTrue(f.shift>0);
    }
    private Fixture stocked() throws Exception {Fixture f=fixture(null);loginStaff(f);receive(f,batch(f,"200"),"100","stocked-receipt");return f;}
    private long batch(Fixture f,String qty) throws Exception {
        return ok(post("/api/h5/m/batches",f.managerJwt,Map.of("requestId",key(),"gasType","CNG","qty",qty,"unitPrice","3","purchaseDate",LocalDate.now().toString()))).path("data").path("batchId").asLong();
    }
    private Map<String,Object> receipt(String request,String qty) {return Map.of("requestId",request,"qty",qty,"receivedAt","2026-11-20 10:00:01");}
    private long receive(Fixture f,long batch,String qty,String request) throws Exception {return ok(post("/api/h5/m/batches/"+batch+"/receipts",f.managerJwt,receipt(request,qty))).path("data").path("receiptId").asLong();}
    private Consumer login() throws Exception {return login("U4-"+key());}
    private Consumer login(String code) throws Exception {
        String openid="owned-"+code;openids.add(openid);
        var authorize=send("GET","/api/h5/wx/authorize?redirect=/index",null,null);
        assertEquals(302,authorize.statusCode());String state=param(authorize.headers().firstValue("Location").orElseThrow(),"state");
        var callback=send("GET","/api/h5/wx/callback?code="+code+"&state="+state,null,null);assertEquals(302,callback.statusCode());
        String exchange=param(callback.headers().firstValue("Location").orElseThrow(),"h5_code");
        String token=ok(post("/api/h5/wx/exchange?code="+exchange,null,null)).path("data").asText();assertFalse(token.isBlank());
        reject(post("/api/h5/wx/exchange?code="+exchange,null,null));
        long member=jdbc.queryForObject("select member_id from gas_member where openid=?",Long.class,openid);personas.put(member,code);return new Consumer(member,token);
    }
    private String bindWork(long station,String role) throws Exception {
        Consumer person=consumer();
        long version=ok(get("/api/h5/c/me",person.token)).path("data").path("authVersion").asLong();
        change(person.id,version,"BIND",station,role);
        reject(get("/api/h5/c/me",person.token));
        return login(personas.get(person.id)).token;
    }
    private void setupIdentityAdmin() throws Exception {
        String login="u4admin"+key().substring(0,10), password=key().substring(0,16), salt=key().substring(0,6);
        adminLogin=login;adminPassword=password;
        tx.executeWithoutResult(status->{
            jdbc.update("insert into sys_user(login_name,user_name,password,salt,status,del_flag,pwd_update_date) values(?,?,?,?,'0','0',now())",login,login,passwords.encryptPassword(login,password,salt),salt);identityAdmin=id();
            jdbc.update("insert into sys_role(role_name,role_key,role_sort,data_scope,status,del_flag) values(?,?,1,'1','0','0')",login,login);long role=id();
            jdbc.update("insert into sys_menu(menu_name,parent_id,order_num,url,menu_type,visible,perms) values(?,0,1,'/gas/h5User','C','0','gas:h5User:*')",login);long menu=id();
            jdbc.update("insert into sys_role_menu values(?,?)",role,menu);jdbc.update("insert into sys_user_role values(?,?)",identityAdmin,role);
            jdbc.update("insert into sys_menu(menu_name,parent_id,order_num,url,menu_type,visible,perms) values(?,0,1,'/gas/order','C','0','gas:order:*')",login+"-orders");jdbc.update("insert into sys_role_menu values(?,?)",role,id());
        });
        adminHttp=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        var response=adminHttp.send(HttpRequest.newBuilder(URI.create(base()+"/login")).header("X-Requested-With","XMLHttpRequest").header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("username="+login+"&password="+password+"&rememberMe=false")).build(),HttpResponse.BodyHandlers.ofString());ok(json.readTree(response.body()));
        adminHttp.send(HttpRequest.newBuilder(URI.create(base()+"/index")).GET().build(),HttpResponse.BodyHandlers.ofString());
        String page=adminHttp.send(HttpRequest.newBuilder(URI.create(base()+"/gas/h5User")).GET().build(),HttpResponse.BodyHandlers.ofString()).body();
        var match=java.util.regex.Pattern.compile("<meta\\b(?=[^>]*name=\"csrf-token\")[^>]*content=\"([^\"]+)\"").matcher(page);assertTrue(match.find(),"actual admin page CSRF");adminCsrf=match.group(1);
    }
    private JsonNode adminChange(Map<String,Object> command,boolean csrf) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base()+"/gas/h5User/change")).header("Content-Type","application/json").header("X-Requested-With","XMLHttpRequest").header("X-H5-Admin-Id",Long.toString(identityAdmin));
        if(csrf)request.header("X-CSRF-Token",adminCsrf);
        return json.readTree(adminHttp.send(request.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(command))).build(),HttpResponse.BodyHandlers.ofString()).body());
    }
    private void change(long member,long version,String action,Long station,String role) throws Exception {
        var command=new LinkedHashMap<String,Object>();command.put("memberId",member);command.put("expectedVersion",version);command.put("action",action);command.put("stationId",station);command.put("role",role);command.put("reason","U4 owned HTTP acceptance");command.put("requestId",key());
        reject(adminChange(command,false));ok(adminChange(command,true));
    }
    private Consumer consumer() throws Exception {
        Consumer member=login();String phone="199"+String.format("%08d",member.id);assertEquals(11,phone.length());
        assertEquals(0,count("select count(*) from gas_member where phone=?",phone));assertEquals(0,count("select count(*) from gas_sms_log where phone=?",phone));phones.add(phone);
        reject(post("/api/h5/sms/bind-phone",member.token,Map.of("phone",phone,"code","123456")));
        ok(post("/api/h5/sms/send-code",member.token,Map.of("phone",phone)));
        String token=ok(post("/api/h5/sms/bind-phone",member.token,Map.of("phone",phone,"code",smsInbox.received(phone)))).path("token").asText();assertFalse(token.isBlank());
        return new Consumer(member.id,token);
    }
    private long coupon(Fixture f,Consumer member) {
        return tx.execute(status->{
            jdbc.update("insert into gas_coupon_template(buyer_id,name,face_value,threshold_amount,valid_type,valid_days,total_qty,status) values(?,?,20,0,'DAYS',1,1,'0')",f.buyer,f.tag);long template=id();
            jdbc.update("insert into gas_coupon(template_id,buyer_id,member_id,face_value,threshold_amount,status,expire_at,issued_by,create_time) values(?,?,?,20,0,'UNUSED',date_add(now(),interval 1 day),'M14-fixture',now())",template,f.buyer,member.id);return id();
        });
    }
    private Order paid(Fixture f,Consumer member,String amount,Long coupon) throws Exception {
        Order order=created(f,member,amount,coupon);pay(order);return order;
    }
    private Order created(Fixture f,Consumer member,String amount,Long coupon) throws Exception {
        Map<String,Object> body=new LinkedHashMap<>(Map.of("gunId",f.gun,"orderAmount",amount,"requestId",key()));if(coupon!=null)body.put("couponId",coupon);
        JsonNode created=ok(post("/api/h5/c/order",member.token,body)).path("data");String no=created.path("orderNo").asText();
        Order order=new Order(jdbc.queryForObject("select order_id from gas_order where order_no=? and station_id=? and member_id=?",Long.class,no,f.station,member.id),no,member);assertTrue(order.id>0);
        return order;
    }
    private void pay(Order order) throws Exception {
        ok(post("/api/h5/c/order/"+order.no+"/pay",order.customer.token,Map.of()));
        String trade=text("select out_trade_no from gas_pay_txn where order_id=?",order.id);
        var txn = testedPayments.selectByOutTradeNo(trade);
        for (int delivery = 0; delivery < 2; delivery++) {
            assertEquals("success", testedOrders.handleNotify(txn.getMerchantId(), trade, "owned-" + trade,
                    "WECHAT", txn.getAmount().toPlainString(), "{}"));
        }
        assertEquals("PAID",state(order));assertEquals("REAL",text("select gateway_mode_snapshot from gas_pay_txn where order_id=?",order.id));
    }
    private String inspect(Fixture f,Order order) throws Exception {
        String code=ok(get("/api/h5/c/order/"+order.no+"/token",order.customer.token)).path("data").path("token").asText();
        String proof=ok(post("/api/h5/s/redeem/inspect",f.staffJwt,Map.of("token",code))).path("data").path("verificationId").asText();assertTrue(proof.matches("[0-9a-f]{32}"));return proof;
    }
    private Map<String,Object> redeemCommand(Fixture f,String proof,String qty){return Map.of("verificationId",proof,"shiftId",f.shift,"actualVolume",qty);}
    private String refundPath(Order order){return "/api/h5/c/order/"+order.no+"/refund";}
    private long refundId(Order order){return jdbc.queryForObject("select max(refund_id) from gas_refund where order_id=?",Long.class,order.id);}
    private String state(Order order){return text("select status from gas_order where order_id=?",order.id);}
    private void finish(long id,RefundResult.Status result) {
        var row=refunds.find(id);assertTrue(fixtures.stream().anyMatch(f->f.station==row.getStationId()),"dispatch only owned fixture");
        provider.resolveRefund(merchants.selectMerchantById(row.getMerchantId()),row.toRequest(),result);
        // Only advance the owned retry clock: no global task, no fabricated channel result in SQL.
        assertEquals(1,jdbc.update("update gas_refund set next_attempt_at=date_sub(now(6),interval 1 second) where refund_id=? and lease_token is null and status='PROCESSING'",id));
        var answer=dispatcher.dispatch(id);assertTrue(answer.claimed());assertNull(answer.failure());
        assertEquals(result==RefundResult.Status.SUCCESS?"SUCCESS":"FAILED",refunds.find(id).getStatus());
    }
    private void grantFixtureRefundOnly(Fixture f) {
        tx.executeWithoutResult(status->{
            jdbc.update("insert into sys_role(role_name,role_key,role_sort,data_scope,status,del_flag) values(?,?,99,'3','0','0')",f.tag,f.tag);f.role=id();
            jdbc.update("insert into sys_menu(menu_name,parent_id,order_num,url,target,menu_type,visible,perms) values(?,0,99,'','menuItem','F','0','gas:refund:apply')",f.tag);f.menu=id();
            jdbc.update("insert into sys_role_menu(role_id,menu_id) values(?,?)",f.role,f.menu);
            jdbc.update("insert into sys_user_role(user_id,role_id) values(?,?)",f.manager,f.role);
        });
    }
    private void browser(Map<String,Object> input) throws Exception {
        assertNotNull(System.getenv("PLAYWRIGHT_MODULE"),"PLAYWRIGHT_MODULE required; no skipped browser acceptance");
        Path cwd=Path.of(System.getenv("GAS_U4_H5_DIR")).toAbsolutePath().normalize();
        String script=Set.of("identity","trace").contains(input.get("mode"))?"tests/u4-identity-live.acceptance.mjs":"tests/m1-m4-live.acceptance.mjs";
        assertTrue(Files.isRegularFile(cwd.resolve(script)),"browser script path");
        Path output=Files.createTempDirectory("gas-m14-live-");
        Map<String,Object> fixture=new LinkedHashMap<>(input);fixture.put("output",output.toString());
        Process child=new ProcessBuilder("node",script).directory(cwd.toFile()).redirectErrorStream(true).redirectOutput(output.resolve("browser.log").toFile()).start();browserStopped=false;
        try {
            try(var stdin=child.getOutputStream()){stdin.write(json.writeValueAsBytes(fixture));}
            assertTrue(child.waitFor(120,TimeUnit.SECONDS),"browser deadline");assertEquals(0,child.exitValue(),"browser failed; inspect sanitized log at "+output);
            assertTrue(Files.exists(output.resolve("passed.json")));System.out.println("ACTIVE_FLOW: BROWSER_EVIDENCE="+output);
        } finally {
            if(child.isAlive()){child.descendants().forEach(ProcessHandle::destroy);child.destroyForcibly();child.waitFor(10,TimeUnit.SECONDS);}
            browserStopped=!child.isAlive();assertTrue(browserStopped,"do not clean fixtures while browser lives");
            if(Files.exists(output.resolve("audit-counts.json"))) {
                var fields=json.readTree(output.resolve("audit-counts.json").toFile()).fields();
                while(fields.hasNext()){var field=fields.next();assertTrue(fixtures.stream().anyMatch(f->f.login.equals(field.getKey()) || f.staffLogin.equals(field.getKey())));expectedAudits.merge(field.getKey(),field.getValue().asInt(),Integer::sum);}
            }
        }
    }
    private String base(){return "http://127.0.0.1:"+port;}
    private HttpResponse<String> send(String method,String path,String token,Object body) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base()+path)).timeout(Duration.ofSeconds(20)).header("Accept","application/json").header("X-Requested-With","XMLHttpRequest");
        if(token!=null)request.header("Authorization","Bearer "+token);
        if(body!=null)request.header("Content-Type","application/json");
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return http.send(request.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
    private JsonNode get(String path,String token) throws Exception {return json.readTree(send("GET",path,token,null).body());}
    private JsonNode post(String path,String token,Object body) throws Exception {return json.readTree(send("POST",path,token,body).body());}
    private JsonNode ok(JsonNode body){assertTrue(body.has("code"),"JSON envelope");assertEquals(0,body.path("code").asInt(),body.path("msg").asText());return body;}
    private void reject(JsonNode body){assertTrue(body.has("code"),"JSON rejection");assertNotEquals(0,body.path("code").asInt());}
    private String param(String location,String key){for(String part:URI.create(location).getRawQuery().split("&")){String[] pair=part.split("=",2);if(pair[0].equals(key))return URLDecoder.decode(pair[1],StandardCharsets.UTF_8);}throw new AssertionError("redirect field missing");}
    private String key(){return UUID.randomUUID().toString().replace("-","");}
    private long id(){return jdbc.queryForObject("select last_insert_id()",Long.class);}
    private int count(String sql,Object...args){return jdbc.queryForObject(sql,Integer.class,args);}
    private String text(String sql,Object...args){return jdbc.queryForObject(sql,String.class,args);}
    private void number(String expected,String sql,Object...args){assertEquals(0,new BigDecimal(expected).compareTo(jdbc.queryForObject(sql,BigDecimal.class,args)),sql);}

    @AfterEach void cleanup() throws Exception {
        assertTrue(browserStopped,"browser must stop before cleanup");
        // Login audit uses an async executor. Wait for the known H5 binds (not arbitrary global tasks).
        for(Fixture f:fixtures)for(String login:List.of(f.login,f.staffLogin)) {
            int expected=expectedAudits.getOrDefault(login,0);
            long deadline=System.nanoTime()+Duration.ofSeconds(5).toNanos();
            while(count("select count(*) from sys_logininfor where login_name=?",login)<expected && System.nanoTime()<deadline)Thread.sleep(20);
            assertTrue(count("select count(*) from sys_logininfor where login_name=?",login)>=expected,"owned login/logout audit must commit before cleanup");
        }
        tx.executeWithoutResult(status->{
            for(Fixture f:fixtures) {
                assertEquals(f.tag,text("select station_code from gas_station where station_id=?",f.station));
                for(long order:jdbc.queryForList("select order_id from gas_order where station_id=?",Long.class,f.station)) {
                    jdbc.update("delete from gas_dynamic_token where token_type='REDEEM' and ref_id=?",order);
                    for(String table:List.of("gas_refund_event","gas_refund","gas_redeem_verification","gas_inventory_allocation","gas_inventory_consumption","gas_inventory_reservation","gas_inventory_reserve_task","gas_order_log","gas_pay_txn"))jdbc.update("delete from "+table+" where order_id=?",order);
                    jdbc.update("delete from gas_order where order_id=?",order);
                }
                jdbc.update("delete from gas_inventory_ledger where pool_id in (select pool_id from gas_inventory_pool where station_id=?)",f.station);
                for(String table:List.of("gas_h5_station_write_request","gas_station_write_request","gas_remind","gas_purchase_receipt","gas_purchase_batch","gas_inventory_pool","gas_shift"))jdbc.update("delete from "+table+" where station_id=?",f.station);
                jdbc.update("delete from gas_gun_price where gun_id=?",f.gun);jdbc.update("delete from gas_gun where gun_id=?",f.gun);
                for(long user:List.of(f.manager,f.staff)){jdbc.update("delete from gas_staff_binding where user_id=?",user);jdbc.update("delete from sys_user_role where user_id=?",user);jdbc.update("delete from sys_user where user_id=?",user);}
                for(String login:List.of(f.login,f.staffLogin)){jdbc.update("delete from sys_user_online where login_name=?",login);jdbc.update("delete from sys_logininfor where login_name=?",login);jdbc.update("delete from sys_oper_log where oper_name=?",login);}
                if(f.role!=null){jdbc.update("delete from sys_role_menu where role_id=?",f.role);jdbc.update("delete from sys_role where role_id=?",f.role);}
                if(f.menu!=null)jdbc.update("delete from sys_menu where menu_id=?",f.menu);
                jdbc.update("delete from gas_station where station_id=?",f.station);jdbc.update("delete from sys_dept where dept_id=?",f.dept);
            }
            for(long buyer:fixtures.stream().map(f->f.buyer).distinct().toList()) {
                jdbc.update("delete from gas_coupon where buyer_id=?",buyer);jdbc.update("delete from gas_coupon_template where buyer_id=?",buyer);
                jdbc.update("delete from gas_buyer_merchant where buyer_id=?",buyer);jdbc.update("delete from gas_buyer where buyer_id=?",buyer);
            }
            for(String openid:openids){jdbc.update("delete from gas_dynamic_token where token_type='MEMBER' and ref_id in (select member_id from gas_member where openid=?)",openid);for(String table:List.of("gas_h5_identity_binding","gas_h5_identity_audit"))jdbc.update("delete from "+table+" where member_id in(select member_id from gas_member where openid=?)",openid);jdbc.update("delete from gas_member where openid=?",openid);}
            for(String phone:phones)jdbc.update("delete from gas_sms_log where phone=?",phone);
        });
        for(Fixture f:fixtures){assertEquals(0,count("select count(*) from gas_order where station_id=?",f.station));assertEquals(0,count("select count(*) from gas_station where station_id=?",f.station));assertEquals(0,count("select count(*) from sys_user where user_id in (?,?)",f.manager,f.staff));}
        if(activeBefore!=null)assertEquals(activeBefore,jdbc.queryForMap("select * from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2'"));
        System.out.println("ACTIVE_FLOW: OWNED_FIXTURES_CLEANED_ACTIVE_UNCHANGED");
    }
}
