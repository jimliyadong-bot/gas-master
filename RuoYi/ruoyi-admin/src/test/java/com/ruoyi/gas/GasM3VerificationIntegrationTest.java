package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSession;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.fasterxml.jackson.databind.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.h5.*;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.service.*;

/** Real MySQL/Spring/HTTP in the explicitly owned TEST_ONLY ACTIVE baseline, never ry.
 * Mock payment notification is only fixture setup; no refund/payment channel acceptance is claimed.
 */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M3_INTEGRATION",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"server.address=127.0.0.1"})
class GasM3VerificationIntegrationTest
{
    @DynamicPropertySource static void target(DynamicPropertyRegistry r) {GasLocalTestTarget.requireActivePrivate();GasLocalTestTarget.register(r);}
    @LocalServerPort int port;
    @Autowired DataSource datasource;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired InventoryAccountingGate gate;
    @Autowired IInventoryService inventory;
    @Autowired IH5OrderService orders;
    @Autowired IH5StaffService staff;
    @Autowired IGasShiftService shifts;
    @Autowired GasPayTxnMapper payments;
    @Autowired GasOrderMapper orderRows;
    @Autowired GasShiftMapper shiftRows;
    @Autowired H5TokenService signer;
    @Autowired SqlSession sqlSession;
    @MockitoSpyBean GasOrderLogMapper logs;
    TransactionTemplate tx;
    final ObjectMapper json=new ObjectMapper();
    final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    final List<Fixture> fixtures=new ArrayList<>();
    boolean workersStopped=true;
    @BeforeEach void activeOwnedTargetOnly() throws Exception {
        GasLocalTestTarget.requireActivePrivate();try(var c=datasource.getConnection()){GasLocalTestTarget.assertExpected(c);}
        assertFalse(mockingDetails(gate).isMock());gate.requireActive();
        assertEquals("TEST_ONLY_M3_NOT_A_MIGRATION",jdbc.queryForObject("select operator from gas_inventory_accounting_migration",String.class));
        tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    @Test void verifiedOrderCompletesAfterShortCodeExpiryAndConsumesExactlyOnce() {
        Fixture f=fixture();GasOrder order=paid(f);String raw=code(f,order,false);
        Map<String,Object> view=staff.inspectRedeemToken(f.actor(),raw);String id=(String)view.get("verificationId");
        assertEquals(f.tag,view.get("stationName"));assertTrue(String.valueOf(view.get("memberPhone")).matches("139\\*{4}\\d{4}"));
        assertEquals(1_800_000L,((Date)view.get("expiresAt")).getTime()-((Date)view.get("verifiedAt")).getTime());
        assertEquals("PAID",status(order));pool(f,"0","80");assertEquals(0,count("gas_inventory_consumption",order.getOrderId()));
        jdbc.update("update gas_dynamic_token set expire_at=date_sub(sysdate(),interval 1 minute) where token=?",raw);
        var recovered=staff.recoverRedeemVerification(f.actor(),order.getOrderNo());assertEquals(id,recovered.get("verificationId"));assertEquals(view.get("expiresAtMillis"),recovered.get("expiresAtMillis"));
        assertEquals(id,staff.inspectRedeemToken(f.actor(),raw).get("verificationId"),"retry restores prior proof, never creates fresh authorization");
        staff.redeem(f.actor(),id,f.shift,bd("120"));staff.redeem(f.actor(),id,f.shift,bd("120.00"));
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("121")));
        assertEquals("COMPLETED",status(order));pool(f,"120","0");decimal("20",qty("select pending_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));
        assertEquals(1,ledger(order,"CONSUME_TOTAL"));assertEquals(1,ledger(order,"RESERVE_END"));
        GasPurchaseReceipt receipt=new GasPurchaseReceipt();receipt.setBatchId(f.batch);receipt.setQty(bd("50"));receipt.setReceivedAt(new Date());receipt.setCreateBy("m3-test");inventory.receive(receipt);
        pool(f,"120","0");decimal("0",qty("select pending_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));
        decimal("30",qty("select total_in+adjusted-consumed from gas_inventory_pool where pool_id=?",f.pool));
    }
    @Test void expiredUnverifiedCodeAndRawCompletionAreRejected() {
        Fixture f=fixture();GasOrder order=paid(f);String raw=code(f,order,false);
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),raw,f.shift,bd("120")));
        jdbc.update("update gas_dynamic_token set expire_at=date_sub(sysdate(),interval 1 minute) where token=?",raw);
        assertThrows(ServiceException.class,()->staff.inspectRedeemToken(f.actor(),raw));assertEquals(0,count("gas_redeem_verification",order.getOrderId()));pool(f,"0","80");
    }
    @Test void manualRefreshImmediatelyRevokesOlderMemberAndOrderCodes() {
        Fixture f=fixture();GasOrder order=paid(f);
        String a=code(f,order,false);assertEquals(a,code(f,order,false));String b=code(f,order,true);assertNotEquals(a,b);
        assertThrows(ServiceException.class,()->staff.inspectRedeemToken(f.actor(),a));assertNotNull(staff.inspectRedeemToken(f.actor(),b).get("verificationId"));
        String ma=orders.memberToken(f.member()).getToken(),mb=orders.memberToken(f.member(),true).getToken();assertNotEquals(ma,mb);
        assertThrows(ServiceException.class,()->staff.inspectMemberToken(f.actor(),ma));assertEquals(f.memberId,staff.inspectMemberToken(f.actor(),mb).get("memberId"));
    }
    @Test void restoreExcludesInvalidatedRecordsWithLaterOrEqualTimestamps() {
        Fixture f=fixture();GasOrder order=paid(f);String a=verify(f,order);String b=verify(f,order);
        assertNotEquals(a,b);assertEquals("INVALIDATED",contextState(a));
        jdbc.update("update gas_redeem_verification set verified_at=date_add(verified_at,interval 1 day),expires_at=date_add(expires_at,interval 1 day) where verification_id=?",a);
        assertEquals(b,staff.recoverRedeemVerification(f.actor(),order.getOrderNo()).get("verificationId"));
        jdbc.update("update gas_redeem_verification a join gas_redeem_verification b on b.verification_id=? set a.verified_at=b.verified_at,a.expires_at=b.expires_at where a.verification_id=?",b,a);
        assertEquals(b,staff.recoverRedeemVerification(f.actor(),order.getOrderNo()).get("verificationId"));
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),a,f.shift,bd("120")));
    }
    @Test void expiredProofCannotBeRecoveredOrCompletedAndFreshScanReauthorizes() {
        Fixture f=fixture();GasOrder order=paid(f);String id=verify(f,order);
        jdbc.update("update gas_redeem_verification set verified_at=date_sub(verified_at,interval 31 minute),expires_at=date_sub(expires_at,interval 31 minute) where verification_id=?",id);
        assertThrows(ServiceException.class,()->staff.recoverRedeemVerification(f.actor(),order.getOrderNo()));
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        assertTrue(((List<?>)staff.openRedeemVerifications(f.actor(),1).get("rows")).isEmpty());
        String fresh=verify(f,order);assertNotEquals(id,fresh);staff.redeem(f.actor(),fresh,f.shift,bd("120"));
    }
    @Test void configuredLifetimeIsFrozenAndInvalidConfigDoesNotConsumeCode() {
        Fixture f=fixture();GasOrder order=paid(f);
        assertEquals(0,jdbc.queryForObject("select count(*) from gas_config where config_key='redeem.verification.minutes'",Integer.class));
        jdbc.update("insert into gas_config(config_key,config_value,update_by) values('redeem.verification.minutes','1',?)",f.tag);
        var view=staff.inspectRedeemToken(f.actor(),code(f,order,false));
        assertEquals(60_000L,((Date)view.get("expiresAt")).getTime()-((Date)view.get("verifiedAt")).getTime());
        jdbc.update("update gas_config set config_value='2' where config_key='redeem.verification.minutes' and update_by=?",f.tag);
        assertEquals(view.get("expiresAtMillis"),staff.recoverRedeemVerification(f.actor(),order.getOrderNo()).get("expiresAtMillis"));
        String raw=code(f,order,true);jdbc.update("update gas_config set config_value='bad' where config_key='redeem.verification.minutes' and update_by=?",f.tag);
        assertThrows(ServiceException.class,()->staff.inspectRedeemToken(f.actor(),raw));
        assertNull(jdbc.queryForObject("select used_at from gas_dynamic_token where token=?",Date.class,raw));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void normalAndForcedHandoverInvalidateProofWithoutClosingOrder(boolean force) {
        Fixture f=fixture();GasOrder order=paid(f);String id=verify(f,order);
        if(force)shifts.forceEndShift(f.shift,"m3-test","fixture force end",f.station);else shifts.endShift(f.actor(),f.shift);
        assertEquals("INVALIDATED",contextState(id));assertEquals("PAID",status(order));pool(f,"0","80");
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        Long next=shifts.startShift(f.other()).getShiftId();
        assertThrows(ServiceException.class,()->staff.redeem(f.other(),id,next,bd("120")));
        assertNull(staff.recoverRedeemVerification(f.other(),order.getOrderNo()));
        String fresh=(String)staff.inspectRedeemToken(f.other(),code(f,order,true)).get("verificationId");
        staff.redeem(f.other(),fresh,next,bd("120"));assertEquals("COMPLETED",status(order));
    }
    @Test void liveIdentityDepartmentAndBindingRevocationsAreCheckedAgain() {
        Fixture f=fixture(),other=fixture();GasOrder order=paid(f);String id=verify(f,order);
        jdbc.update("update sys_user set status='1' where user_id=?",f.staffA);
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        jdbc.update("update sys_user set status='0',del_flag='2' where user_id=?",f.staffA);
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        jdbc.update("update sys_user set del_flag='0',dept_id=? where user_id=?",other.dept,f.staffA);
        assertThrows(ServiceException.class,()->staff.recoverRedeemVerification(f.actor(),order.getOrderNo()));
        jdbc.update("update sys_user set dept_id=? where user_id=?",f.dept,f.staffA);
        jdbc.update("delete from sys_user_role where user_id=?",f.staffA);
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        jdbc.update("insert into sys_user_role(user_id,role_id) values(?,103)",f.staffA);
        jdbc.update("update gas_staff_binding set station_id=? where user_id=?",other.station,f.staffA);
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        assertThrows(ServiceException.class,()->staff.redeem(other.actor(),id,other.shift,bd("120")));
        assertThrows(ServiceException.class,()->staff.recoverRedeemVerification(other.actor(),order.getOrderNo()));
        jdbc.update("update gas_staff_binding set station_id=? where user_id=?",f.station,f.staffA);
        assertThrows(ServiceException.class,()->staff.openRedeemVerifications(f.other(),1));
        jdbc.update("update gas_station set status='1' where station_id=?",f.station);
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        jdbc.update("update gas_station set status='0' where station_id=?",f.station);
        jdbc.update("delete from gas_staff_binding where user_id=?",f.staffA);
        assertThrows(ServiceException.class,()->staff.recoverRedeemVerification(f.actor(),order.getOrderNo()));
        assertEquals("PAID",status(order));pool(f,"0","80");
    }
    @ParameterizedTest @ValueSource(strings={"REFUNDING","REFUNDED","CLOSED","COMPLETED"})
    void changedOrderStateRejectsOldProof(String state) {
        Fixture f=fixture();GasOrder order=paid(f);String id=verify(f,order);
        transition(order,"PAID",state);
        assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));pool(f,"0","80");
    }
    @Test void refundStatusHistoryPreventsRevivalAfterReturnToPaid() {
        Fixture f=fixture();GasOrder order=paid(f);String id=verify(f,order);
        transition(order,"PAID","REFUNDING");transition(order,"REFUNDING","PAID");
        assertEquals("PAID",status(order));assertThrows(ServiceException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        assertThrows(ServiceException.class,()->staff.recoverRedeemVerification(f.actor(),order.getOrderNo()));
        assertTrue(((List<?>)staff.openRedeemVerifications(f.actor(),1).get("rows")).isEmpty());
        staff.redeem(f.actor(),verify(f,order),f.shift,bd("120"));
    }
    @Test void inspectionRollbackRestoresShortCodeAndLeavesNoContext() {
        Fixture f=fixture();GasOrder order=paid(f);String raw=code(f,order,false);AtomicBoolean reached=new AtomicBoolean();
        failAfterLog("VERIFY",()->{
            assertEquals(1,count("gas_redeem_verification",order.getOrderId()));
            assertNotNull(jdbc.queryForObject("select used_at from gas_dynamic_token where token=?",Date.class,raw));reached.set(true);
        });
        IllegalStateException failure=assertThrows(IllegalStateException.class,()->staff.inspectRedeemToken(f.actor(),raw));
        assertEquals("M3_AFTER_VERIFY_LOG",failure.getMessage());assertTrue(reached.get());reset(logs);
        assertEquals(0,count("gas_redeem_verification",order.getOrderId()));assertNull(jdbc.queryForObject("select used_at from gas_dynamic_token where token=?",Date.class,raw));
        assertNotNull(staff.inspectRedeemToken(f.actor(),raw).get("verificationId"));pool(f,"0","80");
    }
    @Test void failureAfterRealCompletionLogRollsBackInventoryOrderAndProofTogether() {
        Fixture f=fixture();GasOrder order=paid(f);String id=verify(f,order);AtomicBoolean reached=new AtomicBoolean();
        failAfterLog("REDEEM",()->{
            assertEquals("COMPLETED",status(order));assertEquals("COMPLETED",contextState(id));pool(f,"120","0");
            assertEquals(1,ledger(order,"CONSUME_TOTAL"));reached.set(true);
        });
        IllegalStateException failure=assertThrows(IllegalStateException.class,()->staff.redeem(f.actor(),id,f.shift,bd("120")));
        assertEquals("M3_AFTER_REDEEM_LOG",failure.getMessage());assertTrue(reached.get());reset(logs);
        assertEquals("PAID",status(order));assertEquals("ACTIVE",contextState(id));pool(f,"0","80");assertEquals(0,count("gas_inventory_consumption",order.getOrderId()));
        assertEquals(0,ledger(order,"CONSUME_TOTAL"));staff.redeem(f.actor(),id,f.shift,bd("120"));assertEquals(1,ledger(order,"CONSUME_TOTAL"));
    }
    @Test void concurrentSameCodeAndCompletionHaveOneProofAndOneDebit() throws Exception {
        Fixture f=fixture();GasOrder order=paid(f);String raw=code(f,order,false);
        var proofs=parallel(6,()->(String)staff.inspectRedeemToken(f.actor(),raw).get("verificationId"));
        assertEquals(1,new HashSet<>(proofs).size());assertEquals(1,count("gas_redeem_verification",order.getOrderId()));
        var completed=parallel(6,()->staff.redeem(f.actor(),proofs.get(0),f.shift,bd("120")));
        assertTrue(completed.stream().allMatch(o->"COMPLETED".equals(o.getStatus())));assertEquals(1,ledger(order,"CONSUME_TOTAL"));pool(f,"120","0");
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void completionAndHandoverSerializeOnShiftInBothOrders(boolean completionFirst) throws Exception {
        Fixture f=fixture();GasOrder order=paid(f);String id=verify(f,order);
        Callable<Object> complete=()->staff.redeem(f.actor(),id,f.shift,bd("120"));
        Callable<Object> handover=()->shifts.endShift(f.actor(),f.shift);
        ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1),entered=new CountDownLatch(1);workersStopped=false;
        try {
            Future<Object> first=pool.submit(()->tx.execute(s->{shiftRows.selectShiftByIdForUpdate(f.shift);held.countDown();await(release);return call(completionFirst?complete:handover);}));
            assertTrue(held.await(5,TimeUnit.SECONDS));
            Future<Object> second=pool.submit(()->{entered.countDown();return (completionFirst?handover:complete).call();});
            assertTrue(entered.await(5,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->second.get(200,TimeUnit.MILLISECONDS));
            release.countDown();first.get(10,TimeUnit.SECONDS);
            if(completionFirst) {second.get(10,TimeUnit.SECONDS);assertEquals("COMPLETED",status(order));assertEquals(1,ledger(order,"CONSUME_TOTAL"));}
            else {ExecutionException rejected=assertThrows(ExecutionException.class,()->second.get(10,TimeUnit.SECONDS));assertInstanceOf(ServiceException.class,rejected.getCause());assertEquals("PAID",status(order));pool(f,"0","80");assertEquals("INVALIDATED",contextState(id));}
        } finally {release.countDown();pool.shutdownNow();workersStopped=pool.awaitTermination(10,TimeUnit.SECONDS);assertTrue(workersStopped);}
    }
    @Test void realHttpRejectsUnauthorizedRawCodeAndCrossStationAndReturnsMinimalIdempotentReceipt() throws Exception {
        Fixture f=fixture(),other=fixture();GasOrder order=paid(f);String raw=code(f,order,false);
        assertEquals(401,request("POST","/api/h5/s/redeem/inspect",null,Map.of("token",raw)).statusCode());
        String auth=signer.issue(f.actor()),wrong=signer.issue(other.actor()),member=signer.issue(f.member());
        assertNotEquals(0,body(request("POST","/api/h5/s/redeem/inspect",member,Map.of("token",raw))).path("code").asInt());
        assertNotEquals(0,body(request("POST","/api/h5/s/redeem",auth,Map.of("token",raw,"shiftId",f.shift,"actualVolume","120"))).path("code").asInt());
        JsonNode proof=ok(request("POST","/api/h5/s/redeem/inspect",auth,Map.of("token",raw)));
        String id=proof.path("verificationId").asText();assertNotEquals(raw,id);assertEquals(f.tag,proof.path("stationName").asText());assertTrue(proof.path("memberPhone").asText().contains("****"));
        assertFalse(proof.has("token"));assertFalse(proof.has("tokenDigest"));
        JsonNode list=ok(request("GET","/api/h5/s/redeem/contexts?page=1",auth,null));assertEquals(order.getOrderNo(),list.path("rows").get(0).path("orderNo").asText());
        assertTrue(ok(request("GET","/api/h5/s/redeem/contexts?page=1",wrong,null)).path("rows").isEmpty());
        assertNotEquals(0,body(request("POST","/api/h5/s/redeem",wrong,Map.of("verificationId",id,"shiftId",other.shift,"actualVolume","120","stationId",f.station))).path("code").asInt());
        assertEquals(id,ok(request("GET","/api/h5/s/redeem/context?orderNo="+order.getOrderNo(),auth,null)).path("verificationId").asText());
        var payload=Map.of("verificationId",id,"shiftId",f.shift,"actualVolume","120");
        JsonNode first=ok(request("POST","/api/h5/s/redeem",auth,payload)),again=ok(request("POST","/api/h5/s/redeem",auth,payload));
        assertEquals(first,again);assertFalse(first.has("memberPhone"));assertFalse(first.has("memberId"));assertEquals("COMPLETED",first.path("status").asText());assertEquals(1,ledger(order,"CONSUME_TOTAL"));
        JsonNode receiptLink=ok(request("GET","/api/h5/s/redeem/contexts?page=1",auth,null)).path("rows").get(0);
        assertEquals(order.getOrderNo(),receiptLink.path("orderNo").asText());assertEquals("COMPLETED",receiptLink.path("verificationStatus").asText());assertTrue(receiptLink.path("expiresAtMillis").asLong()>0);
    }
    @Test
    @EnabledIfEnvironmentVariable(named="PLAYWRIGHT_MODULE",matches=".+")
    void realBrowserDecodesQrScansRestoresAndResolvesBothUnknownOutcomes() throws Exception {
        Fixture first=fixture(),second=fixture();GasOrder a=paid(first),b=paid(second);
        var output=java.nio.file.Files.createTempDirectory("gas-m3-browser-");
        var root=java.nio.file.Path.of("..").toAbsolutePath().normalize().getParent();
        Process child=new ProcessBuilder("node","tests/m3-live.acceptance.mjs").directory(root.resolve("h5").toFile())
                .redirectErrorStream(true).redirectOutput(output.resolve("browser.log").toFile()).start();
        workersStopped=false;
        try {
            List<Map<String,Object>> scenarios=new ArrayList<>();
            for(int i=0;i<2;i++) {
                Fixture f=i==0?first:second;GasOrder order=i==0?a:b;
                scenarios.add(Map.of("orderNo",order.getOrderNo(),"stationName",f.tag,"memberJwt",signer.issue(f.member()),"staffJwt",signer.issue(f.actor())));
            }
            try(var stdin=child.getOutputStream()) {stdin.write(json.writeValueAsBytes(Map.of("backend","http://127.0.0.1:"+port,"scenarios",scenarios,"output",output.toString())));}
            List<GasOrder> browserOrders=List.of(a,b);
            for(int i=0;i<browserOrders.size();i++) {
                GasOrder order=browserOrders.get(i);long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
                while(child.isAlive() && count("gas_redeem_verification",order.getOrderId())==0 && System.nanoTime()<deadline)Thread.sleep(50);
                assertEquals(1,count("gas_redeem_verification",order.getOrderId()),"browser did not reach real inspection; see "+output.resolve("browser.log"));
                assertTrue(jdbc.update("update gas_dynamic_token set expire_at=date_sub(sysdate(),interval 1 minute) where token_type='REDEEM' and ref_id=?",order.getOrderId())>0);
                java.nio.file.Files.writeString(output.resolve("original-code-expired-"+i),"owned fixture short code is now expired");
            }
            assertTrue(child.waitFor(90,TimeUnit.SECONDS),"owned browser did not stop");
            assertEquals(0,child.exitValue(),"see sanitized browser log: "+output.resolve("browser.log"));
            for(GasOrder order:browserOrders) {assertEquals("COMPLETED",status(order));assertEquals(1,ledger(order,"CONSUME_TOTAL"));decimal("120",qty("select actual_qty from gas_inventory_consumption where order_id=?",order.getOrderId()));}
            pool(first,"120","0");pool(second,"120","0");
            assertEquals("NOT_RUN",json.readTree(java.nio.file.Files.readString(output.resolve("result.json"))).path("wechatDevice").asText());
            System.out.println("M3 real-backend browser evidence: "+output);
        } finally {
            if(child.isAlive()) {var descendants=child.descendants().toList();for(var owned:descendants)owned.destroy();child.destroy();if(!child.waitFor(5,TimeUnit.SECONDS)){for(var owned:descendants)if(owned.isAlive())owned.destroyForcibly();child.destroyForcibly();child.waitFor(5,TimeUnit.SECONDS);}}
            workersStopped=!child.isAlive();assertTrue(workersStopped,"do not clean while owned browser may write");
        }
    }
    @Test void newContextChecksAndUniqueActiveOrderAreEnforcedByMysql() {
        Fixture f=fixture();GasOrder order=paid(f);String id=verify(f,order);
        assertEquals(4,jdbc.queryForObject("select count(*) from information_schema.table_constraints where constraint_schema=database() and table_name='gas_redeem_verification' and constraint_type='CHECK' and enforced='YES'",Integer.class));
        for(String update:List.of("verification_status='BAD'","expires_at=verified_at","state_log_id=-1","verification_status='COMPLETED',actual_volume=null,completed_at=sysdate(6)","actual_volume=1")) {
            Exception failure=assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update("update gas_redeem_verification set "+update+" where verification_id=?",id));
            assertEquals(3819,sqlCause(failure).getErrorCode(),"must fail a real CHECK, not unrelated SQL");assertEquals("ACTIVE",contextState(id));
        }
        Exception unique=assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update("insert into gas_redeem_verification(verification_id,order_id,station_id,staff_id,shift_id,token_id,token_digest,state_log_id,verification_status,verified_at,expires_at) select ?,order_id,station_id,staff_id,shift_id,token_id+1000000,?,state_log_id,'ACTIVE',verified_at,expires_at from gas_redeem_verification where verification_id=?",UUID.randomUUID().toString().replace("-",""),"f".repeat(64),id));
        assertEquals(1062,sqlCause(unique).getErrorCode());assertTrue(sqlCause(unique).getMessage().contains("uk_m3_active_order"));
        for(String key:List.of("token","digest")) {
            String token=key.equals("token")?"token_id":"token_id+1000000",digest=key.equals("digest")?"token_digest":"'"+"e".repeat(64)+"'";
            Exception duplicate=assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update("insert into gas_redeem_verification(verification_id,order_id,station_id,staff_id,shift_id,token_id,token_digest,state_log_id,verification_status,verified_at,expires_at) select ?,order_id,station_id,staff_id,shift_id,"+token+","+digest+",state_log_id,'INVALIDATED',verified_at,expires_at from gas_redeem_verification where verification_id=?",UUID.randomUUID().toString().replace("-",""),id));
            assertEquals(1062,sqlCause(duplicate).getErrorCode());assertTrue(sqlCause(duplicate).getMessage().contains("uk_m3_"+key));
        }
    }
    private void failAfterLog(String action,Runnable observed) {
        doAnswer(call->{GasOrderLog log=call.getArgument(0);int rows=sqlSession.insert("com.ruoyi.gas.mapper.GasOrderLogMapper.insertLog",log);
            if(action.equals(log.getAction())){observed.run();throw new IllegalStateException("M3_AFTER_"+action+"_LOG");}return rows;}).when(logs).insertLog(any(GasOrderLog.class));
    }
    private void transition(GasOrder order,String from,String to) {tx.executeWithoutResult(s->{assertEquals(1,jdbc.update("update gas_order set status=? where order_id=? and status=?",to,order.getOrderId(),from));GasOrderLog log=new GasOrderLog();log.setOrderId(order.getOrderId());log.setFromStatus(from);log.setToStatus(to);log.setAction("M3_STATE_FIXTURE");log.setOperatorType("SYSTEM");log.setOperator("m3-test");log.setReason("state/log simulation, not a refund channel");assertEquals(1,logs.insertLog(log));});}
    private <T> List<T> parallel(int n,Callable<T> action) throws Exception {
        ExecutorService executor=Executors.newFixedThreadPool(n);workersStopped=false;CountDownLatch ready=new CountDownLatch(n),go=new CountDownLatch(1);
        try{List<Future<T>> futures=new ArrayList<>();for(int i=0;i<n;i++)futures.add(executor.submit(()->{ready.countDown();await(go);return action.call();}));assertTrue(ready.await(5,TimeUnit.SECONDS));go.countDown();List<T> result=new ArrayList<>();for(Future<T> f:futures)result.add(f.get(15,TimeUnit.SECONDS));return result;}
        finally{executor.shutdownNow();workersStopped=executor.awaitTermination(10,TimeUnit.SECONDS);assertTrue(workersStopped);}
    }
    private static void await(CountDownLatch latch){try{assertTrue(latch.await(10,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
    private static Object call(Callable<Object> call){try{return call.call();}catch(RuntimeException e){throw e;}catch(Exception e){throw new IllegalStateException(e);}}
    private HttpResponse<String> request(String method,String path,String token,Object data) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15)).header("Accept","application/json").header("X-Requested-With","XMLHttpRequest");
        if(token!=null)request.header("Authorization","Bearer "+token);
        if(method.equals("POST"))request.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data)));else request.GET();
        return http.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }
    private JsonNode body(HttpResponse<String> response) throws Exception {return json.readTree(response.body());}
    private JsonNode ok(HttpResponse<String> response) throws Exception {assertEquals(200,response.statusCode());JsonNode b=body(response);assertEquals(0,b.path("code").asInt(-1),b.path("msg").asText());return b.path("data");}
    private static java.sql.SQLException sqlCause(Throwable failure){for(Throwable e=failure;e!=null;e=e.getCause())if(e instanceof java.sql.SQLException s)return s;throw new AssertionError("missing SQL cause");}
    private String code(Fixture f,GasOrder order,boolean refresh){return orders.redeemToken(f.member(),order.getOrderNo(),refresh).getToken();}
    private String verify(Fixture f,GasOrder order){return (String)staff.inspectRedeemToken(f.actor(),code(f,order,true)).get("verificationId");}
    private GasOrder paid(Fixture f) {
        GasOrder order=orders.createOrder(f.member(),f.gun,bd("280"),null,"m3-"+UUID.randomUUID());f.orders.add(order.getOrderId());
        orders.pay(f.member(),order.getOrderNo());GasPayTxn p=payments.selectPayingByOrderId(order.getOrderId());
        assertEquals("success",orders.handleNotify(p.getMerchantId(),p.getOutTradeNo(),"M3-"+p.getTxnId(),"WECHAT",p.getAmount().toPlainString(),"{}"));
        assertEquals("PAID",status(order));assertEquals(1,ledger(order,"RESERVE"));return orderRows.selectOrderById(order.getOrderId());
    }
    private Fixture fixture() {
        Fixture f=new Fixture();fixtures.add(f);
        tx.executeWithoutResult(s->{
            f.tag="M3-"+UUID.randomUUID().toString().substring(0,12);
            jdbc.update("insert into gas_buyer(buyer_name,status) values(?,'0')",f.tag);f.buyer=id();
            jdbc.update("insert into sys_dept(parent_id,ancestors,dept_name,order_num,status,del_flag) values(100,'0,100',?,99,'0','0')",f.tag);f.dept=id();
            jdbc.update("insert into gas_station(buyer_id,dept_id,station_code,station_name,qr_token,status) values(?,?,?,?,?,'0')",f.buyer,f.dept,f.tag,f.tag,UUID.randomUUID().toString());f.station=id();
            jdbc.update("insert into gas_gun(station_id,gun_no,gas_type,status) values(?,1,'CNG','0')",f.station);f.gun=id();
            jdbc.update("insert into gas_gun_price(gun_id,price,effective_from) values(?,3.5,date_sub(sysdate(),interval 1 minute))",f.gun);
            jdbc.update("insert into gas_buyer_merchant(buyer_id,channel,merchant_no,status) values(?,'LAKALA',?,'0')",f.buyer,f.tag);
            jdbc.update("insert into gas_member(openid,phone,phone_bound_at,status) values(?,?,sysdate(),'0')",f.tag,"139"+String.format("%08d",ThreadLocalRandom.current().nextInt(100000000)));f.memberId=id();
            for(String suffix:List.of("a","b")) {
                jdbc.update("insert into sys_user(login_name,user_name,password,status,del_flag,dept_id) values(?,?,'unused','0','0',?)",f.tag+suffix,f.tag+suffix,f.dept);Long user=id();
                if(suffix.equals("a"))f.staffA=user;else f.staffB=user;
                jdbc.update("insert into sys_user_role(user_id,role_id) values(?,103)",user);
                jdbc.update("insert into gas_staff_binding(user_id,openid,station_id,bound_at) values(?,?,?,sysdate())",user,f.tag+suffix,f.station);
            }
            jdbc.update("insert into gas_purchase_batch(batch_no,buyer_id,station_id,gas_type,purchase_date,qty,unit_price,amount) values(?,?,?,'CNG',curdate(),200,3,600)",f.tag,f.buyer,f.station);f.batch=id();
            GasPurchaseReceipt receipt=new GasPurchaseReceipt();receipt.setBatchId(f.batch);receipt.setQty(bd("100"));receipt.setReceivedAt(new Date());receipt.setCreateBy("m3-test");inventory.receive(receipt);
            f.pool=inventory.selectPoolByStationGas(f.station,"CNG").getPoolId();
        });
        f.shift=shifts.startShift(f.actor()).getShiftId();return f;
    }
    private Long id(){return jdbc.queryForObject("select last_insert_id()",Long.class);}
    private int count(String table,Long order){return jdbc.queryForObject("select count(*) from "+table+" where order_id=?",Integer.class,order);}
    private String status(GasOrder order){return jdbc.queryForObject("select status from gas_order where order_id=?",String.class,order.getOrderId());}
    private String contextState(String id){return jdbc.queryForObject("select verification_status from gas_redeem_verification where verification_id=?",String.class,id);}
    private int ledger(GasOrder order,String type){return jdbc.queryForObject("select count(*) from gas_inventory_ledger where order_id=? and biz_type=?",Integer.class,order.getOrderId(),type);}
    private BigDecimal qty(String sql,Long id){return jdbc.queryForObject(sql,BigDecimal.class,id);}
    private static BigDecimal bd(String value){return new BigDecimal(value);}
    private static void decimal(String expected,BigDecimal actual){assertEquals(0,bd(expected).compareTo(actual));}
    private void pool(Fixture f,String consumed,String reserved){decimal(consumed,qty("select consumed from gas_inventory_pool where pool_id=?",f.pool));decimal(reserved,qty("select reserved from gas_inventory_pool where pool_id=?",f.pool));}
    @AfterEach void cleanupCapturedFixtures() {
        assertTrue(workersStopped,"do not clean while an owned worker may still write");reset(logs);
        for(Fixture f:fixtures)tx.executeWithoutResult(s->{
            for(Long order:f.orders) {
                for(String table:List.of("gas_redeem_verification","gas_inventory_allocation","gas_inventory_consumption","gas_inventory_reservation","gas_inventory_reserve_task","gas_order_log","gas_pay_txn"))jdbc.update("delete from "+table+" where order_id=?",order);
                jdbc.update("delete from gas_dynamic_token where token_type='REDEEM' and ref_id=?",order);jdbc.update("delete from gas_order where order_id=?",order);
            }
            jdbc.update("delete from gas_config where config_key='redeem.verification.minutes' and update_by=?",f.tag);
            jdbc.update("delete from gas_dynamic_token where token_type='MEMBER' and ref_id=?",f.memberId);
            jdbc.update("delete from gas_remind where buyer_id=?",f.buyer);
            jdbc.update("delete from gas_inventory_ledger where pool_id=?",f.pool);jdbc.update("delete from gas_purchase_receipt where batch_id=?",f.batch);
            jdbc.update("delete from gas_inventory_pool where pool_id=?",f.pool);jdbc.update("delete from gas_purchase_batch where batch_id=?",f.batch);
            jdbc.update("delete from gas_shift where station_id=?",f.station);jdbc.update("delete from gas_gun_price where gun_id=?",f.gun);jdbc.update("delete from gas_gun where gun_id=?",f.gun);
            for(Long user:Arrays.asList(f.staffA,f.staffB)){jdbc.update("delete from gas_staff_binding where user_id=?",user);jdbc.update("delete from sys_user_role where user_id=?",user);jdbc.update("delete from sys_user where user_id=?",user);}
            jdbc.update("delete from gas_buyer_merchant where buyer_id=?",f.buyer);jdbc.update("delete from gas_station where station_id=?",f.station);jdbc.update("delete from sys_dept where dept_id=?",f.dept);
            jdbc.update("delete from gas_member where member_id=?",f.memberId);jdbc.update("delete from gas_buyer where buyer_id=?",f.buyer);
        });
        assertEquals(1,jdbc.queryForObject("select count(*) from gas_inventory_accounting_migration where stage='ACTIVE' and operator='TEST_ONLY_M3_NOT_A_MIGRATION'",Integer.class));
    }
    static class Fixture {
        String tag;Long buyer,dept,station,gun,batch,pool,memberId,staffA,staffB,shift;final List<Long> orders=new ArrayList<>();
        H5User actor(){return H5User.staff(tag+"a",staffA,station,H5User.ROLE_STAFF);}
        H5User other(){return H5User.staff(tag+"b",staffB,station,H5User.ROLE_STAFF);}
        H5User member(){return H5User.member(tag,memberId,true);}
    }
}
