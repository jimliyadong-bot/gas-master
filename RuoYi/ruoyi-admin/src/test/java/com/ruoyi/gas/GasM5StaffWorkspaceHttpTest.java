package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import com.fasterxml.jackson.databind.*;
import com.ruoyi.gas.domain.GasOrder;
import com.ruoyi.gas.h5.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;

/** Composes the existing owned M5 fixture/cleanup, not its JUnit methods. No baseline bypass or DDL. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M5_STAFF_WORKSPACE",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "server.address=127.0.0.1","spring.quartz.auto-startup=false","spring.quartz.job-store-type=memory",
    "spring.datasource.druid.master.url=jdbc:mysql://127.0.0.1:3306/ry?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
    "spring.datasource.druid.slave.enabled=false","gas.h5.mock-mode=true","ruoyi.addressEnabled=false",
    "shiro.user.captchaEnabled=false","csrf.enabled=true","logging.level.com.ruoyi=INFO"})
class GasM5StaffWorkspaceHttpTest {
    @LocalServerPort int port;
    @Autowired ApplicationContext context;
    @Autowired H5TokenService tokens;
    GasM5OrderReadHttpTest f;
    ObjectMapper json=new ObjectMapper();
    HttpClient http=HttpClient.newHttpClient();
    String jwt;
    @BeforeEach void setup() throws Exception {
        f=new GasM5OrderReadHttpTest();context.getAutowireCapableBeanFactory().autowireBean(f);f.port=port;f.setup();jwt=tokens.issue(f.worker);
        // The reused fixture intentionally over-consumed its initial stock. Replenish through the
        // real receipt service before creating more orders; never relax the new-order availability gate.
        f.tx.executeWithoutResult(status->{
            f.jdbc.update("insert into gas_purchase_batch(batch_no,buyer_id,station_id,gas_type,purchase_date,qty,unit_price,amount) values(?,?,?,'CNG',curdate(),200,3,600)",f.tag+"-staff",f.buyer,f.station);
            long batch=f.jdbc.queryForObject("select last_insert_id()",Long.class);
            var receipt=new com.ruoyi.gas.domain.GasPurchaseReceipt();receipt.setBatchId(batch);receipt.setQty(new BigDecimal("200"));receipt.setReceivedAt(new Date());receipt.setCreateBy("m5-staff-owned");f.inventory.receive(receipt);
        });
    }
    @AfterEach void cleanup() throws Exception {
        if(f==null)return;
        assertTrue(f.browserStopped);
        if(f.member!=0)f.jdbc.update("delete from gas_dynamic_token where token_type='MEMBER' and ref_id=?",f.member);
        f.cleanup();
        System.out.println("M5_STAFF: OWNED_FIXTURES_CLEANED_ACTIVE_UNCHANGED");
    }
    private String base(){return "http://127.0.0.1:"+port;}
    private String uuid(){return UUID.randomUUID().toString().replace("-","");}
    private JsonNode request(String token,String method,String path,Object data) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(base()+"/api/h5/s"+path)).timeout(Duration.ofSeconds(20))
            .header("Accept","application/json").header("X-Requested-With","XMLHttpRequest");
        if(token!=null)builder.header("Authorization","Bearer "+token);
        if(data!=null)builder.header("Content-Type","application/json");
        builder.method(method,data==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data)));
        var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
        if(path.contains("summary")||path.contains("history")||path.contains("pending")) {
            if(response.statusCode()==200)assertEquals("no-store",response.headers().firstValue("Cache-Control").orElse(""));
        }
        return json.readTree(response.body());
    }
    private JsonNode get(String path)throws Exception{return ok(request(jwt,"GET",path,null));}
    private JsonNode ok(JsonNode result){assertEquals("0",result.path("code").asText(),result.path("msg").asText());return result.path("data");}
    private void denied(JsonNode result){assertTrue(result.has("code"));assertNotEquals("0",result.path("code").asText());assertFalse(result.has("data"));}
    private GasOrder paid() {
        var row=f.orders.createOrder(f.customer,f.guns.get(0),new BigDecimal("14"),null,uuid());f.orders.pay(f.customer,row.getOrderNo());
        var txn=f.payments.selectTxnsByOrderId(row.getOrderId()).get(0);
        assertEquals("success",f.orders.handleNotify(f.merchant,txn.getOutTradeNo(),"MOCK-"+uuid(),"WECHAT","14","{\"mock\":true}"));return row;
    }
    private long shift(){return f.shifts.selectActiveByStation(f.station).getShiftId();}
    private void proxy() { f.staff.createProxyOrder(f.worker,f.orders.memberToken(f.customer).getToken(),shift(),f.guns.get(0),new BigDecimal("14")); }
    private H5User colleague(boolean admin) {
        String role=admin?"gas_station_admin":"gas_staff";
        assertEquals(1,f.jdbc.update("insert into sys_user_role(user_id,role_id) select ?,role_id from sys_role where role_key=? and status='0' and del_flag='0'",f.user,role));
        f.jdbc.update("insert into gas_staff_binding(user_id,openid,station_id,bound_at) values(?,?,?,now())",f.user,"peer-"+f.tag,f.station);
        return H5User.staff("peer-"+f.tag,f.user,f.station,admin?H5User.ROLE_STATION_ADMIN:H5User.ROLE_STAFF);
    }
    private long historical(long station,long user) {
        return f.tx.execute(status->{f.jdbc.update("insert into gas_shift(station_id,user_id,staff_name,started_at,ended_at,active_flag) values(?,?,?,date_sub(now(),interval 2 hour),date_sub(now(),interval 1 hour),null)",station,user,"owned-negative-fixture");return f.jdbc.queryForObject("select last_insert_id()",Long.class);});
    }
    @Test void realPendingFiltersPaginationAndNoCustomerCapabilities() throws Exception {
        var paid=paid();proxy();
        for(int i=0;i<21;i++)f.orders.createOrder(f.customer,f.guns.get(0),new BigDecimal("7"),null,uuid());
        assertEquals(paid.getOrderNo(),get("/orders/pending").path("rows").get(0).path("orderNo").asText());
        assertEquals(1,get("/orders/pending?status=WAIT_CONFIRM").path("total").asInt());
        assertEquals(21,get("/orders/pending?status=WAIT_PAY").path("total").asInt());
        assertEquals(1,get("/orders/pending?status=REFUNDING").path("total").asInt());
        var first=get("/orders/pending?status=ALL&stationId="+f.otherStation+"&userId="+f.user+"&size=1000");
        var second=get("/orders/pending?status=ALL&page=2");
        assertEquals(24,first.path("total").asInt());assertEquals(20,first.path("rows").size());assertEquals(4,second.path("rows").size());
        Set<String> seen=new HashSet<>();
        for(JsonNode rows:List.of(first.path("rows"),second.path("rows")))for(JsonNode row:rows){assertEquals(6,row.size());assertTrue(seen.add(row.path("orderNo").asText()));assertFalse(row.toString().contains(f.phone));}
        assertFalse(seen.contains(f.foreign));assertFalse(seen.contains(f.completed));
        denied(request(jwt,"GET","/orders/pending?status=COMPLETED",null));denied(request(jwt,"GET","/orders/pending?page=0",null));
        System.out.println("M5_STAFF: REAL_PENDING_SCOPE_PAGING_REDACTION_PASS");
    }
    @Test void handoverRetainsPendingButOldProofCannotFollowNextEmployee() throws Exception {
        var row=paid();proxy();long old=shift();
        String oldProof=(String)f.staff.inspectRedeemToken(f.worker,f.orders.redeemToken(f.customer,row.getOrderNo()).getToken()).get("verificationId");
        var live=get("/shift/"+old+"/summary");assertTrue(live.path("active").asBoolean());assertEquals(1,live.path("proxyCount").asInt());assertEquals(1,live.path("redeemCount").asInt());
        ok(request(jwt,"POST","/shift/"+old+"/end",null));denied(request(jwt,"GET","/orders/pending",null));
        var snapshot=get("/shift/"+old+"/summary");assertFalse(snapshot.path("active").asBoolean());assertEquals(0,new BigDecimal("120").compareTo(snapshot.path("cngVolume").decimalValue()));assertEquals(0,new BigDecimal("280").compareTo(snapshot.path("completedPayAmount").decimalValue()));
        assertEquals(1,get("/shifts/history").path("total").asInt());
        H5User peer=colleague(false);String peerToken=tokens.issue(peer);
        denied(request(peerToken,"GET","/shift/"+old+"/summary",null));
        long next=ok(request(peerToken,"POST","/shift/start",null)).path("shiftId").asLong();
        assertEquals(1,ok(request(peerToken,"GET","/orders/pending",null)).path("total").asInt());
        denied(request(peerToken,"POST","/redeem",Map.of("verificationId",oldProof,"shiftId",next,"actualVolume","4")));
        String fresh=f.orders.redeemToken(f.customer,row.getOrderNo(),true).getToken();
        var proof=ok(request(peerToken,"POST","/redeem/inspect",Map.of("token",fresh)));
        assertNotEquals(oldProof,proof.path("verificationId").asText());
        var done=ok(request(peerToken,"POST","/redeem",Map.of("verificationId",proof.path("verificationId").asText(),"shiftId",next,"actualVolume","4")));
        assertEquals("COMPLETED",done.path("status").asText());
        ok(request(peerToken,"POST","/shift/"+next+"/end",null));
        assertEquals(1,ok(request(peerToken,"GET","/shifts/history",null)).path("total").asInt());
        assertEquals(snapshot,get("/shift/"+old+"/summary")); // original handover remains unchanged
        assertEquals(1,f.jdbc.queryForObject("select count(*) from gas_inventory_consumption where order_id=?",Integer.class,row.getOrderId()));
        assertEquals(1,get("/shifts/history?userId="+f.user+"&stationId="+f.otherStation).path("total").asInt());
        System.out.println("M5_STAFF: REAL_CROSS_SHIFT_RESCAN_AND_SNAPSHOT_PASS");
    }
    @Test void freshIdentityGuardsAndOwnStationHistoryCannotBeOverridden() throws Exception {
        long current=shift(),foreign=historical(f.otherStation,f.employee),other=historical(f.station,f.user);
        assertEquals(0,get("/shifts/history?userId="+f.user).path("total").asInt());
        for(long id:List.of(foreign,other))denied(request(jwt,"GET","/shift/"+id+"/summary",null));
        String[] paths={"/orders/pending","/shifts/history","/shift/"+current+"/summary"};
        for(String path:paths){denied(request(null,"GET",path,null));denied(request(tokens.issue(f.customer),"GET",path,null));}
        f.jdbc.update("update sys_user set status='1' where user_id=?",f.employee);
        for(String path:paths)denied(request(jwt,"GET",path,null));f.jdbc.update("update sys_user set status='0' where user_id=?",f.employee);
        long role=f.jdbc.queryForObject("select role_id from sys_role where role_key='gas_staff' and status='0' and del_flag='0'",Long.class);
        f.jdbc.update("delete from sys_user_role where user_id=? and role_id=?",f.employee,role);
        for(String path:paths)denied(request(jwt,"GET",path,null));f.jdbc.update("insert into sys_user_role(user_id,role_id) values(?,?)",f.employee,role);
        f.jdbc.update("update gas_staff_binding set station_id=? where user_id=?",f.otherStation,f.employee);
        for(String path:paths)denied(request(jwt,"GET",path,null));f.jdbc.update("update gas_staff_binding set station_id=? where user_id=?",f.station,f.employee);
        f.jdbc.update("update sys_user set dept_id=? where user_id=?",f.departments.get(1),f.employee);
        for(String path:paths)denied(request(jwt,"GET",path,null));f.jdbc.update("update sys_user set dept_id=? where user_id=?",f.departments.get(0),f.employee);
        f.jdbc.update("update gas_station set status='1' where station_id=?",f.station);
        for(String path:paths)denied(request(jwt,"GET",path,null));f.jdbc.update("update gas_station set status='0' where station_id=?",f.station);
        assertTrue(get("/shift/"+current+"/summary").path("active").asBoolean());
        // Owned synthetic historical rows exercise pagination only; real handover snapshots are tested separately.
        for(int i=0;i<21;i++)historical(f.station,f.employee);
        var first=get("/shifts/history");var second=get("/shifts/history?page=2");
        assertEquals(21,first.path("total").asInt());assertEquals(20,first.path("rows").size());assertEquals(1,second.path("rows").size());
        Set<String> seen=new HashSet<>();for(var page:List.of(first,second))for(var row:page.path("rows")){assertTrue(seen.add(row.path("shiftId").asText()));assertEquals(Long.toString(f.station),row.path("stationId").asText());}
        assertFalse(seen.contains(Long.toString(foreign)));assertFalse(seen.contains(Long.toString(other)));
        System.out.println("M5_STAFF: REAL_FRESH_IDENTITY_AND_HISTORY_SCOPE_PASS");
    }
    @Test void forcedHandoverRequiresRealAdminAndReasonThenRemainsOwnHistory() throws Exception {
        long id=shift();denied(request(jwt,"POST","/shift/"+id+"/force-end",Map.of("reason","cannot self-authorize")));
        String admin=tokens.issue(colleague(true));
        denied(request(admin,"GET","/orders/pending",null));
        denied(request(admin,"POST","/shift/"+id+"/force-end",Map.of("reason"," ")));
        ok(request(admin,"POST","/shift/"+id+"/force-end",Map.of("reason","<img src=x onerror=alert(1)> 本次强制交班")));
        var stored=get("/shift/"+id+"/summary");assertFalse(stored.path("active").asBoolean());assertTrue(stored.path("endReason").asText().contains("本次强制交班"));
        denied(request(admin,"GET","/shift/"+id+"/summary",null));assertEquals(1,get("/shifts/history").path("total").asInt());
        System.out.println("M5_STAFF: REAL_FORCED_HANDOVER_SNAPSHOT_PASS");
    }
    @Test void realMobileWorkspaceHandoverHistoryAndReload() throws Exception {
        assertNotNull(System.getenv("PLAYWRIGHT_MODULE"),"browser prerequisite required; never skip");
        var row=paid();proxy();long initial=shift();
        Path output=Files.createTempDirectory("gas-m5-staff-"),cwd=Path.of("../..").toAbsolutePath().normalize().resolve("h5");
        var child=new ProcessBuilder("node","tests/m5-staff-workspace.acceptance.mjs").directory(cwd.toFile()).redirectErrorStream(true).redirectOutput(output.resolve("browser.log").toFile()).start();f.browserStopped=false;
        try {
            try(var input=child.getOutputStream()){input.write(json.writeValueAsBytes(Map.of("backend",base(),"token",jwt,"orderNo",row.getOrderNo(),"foreign",f.foreign,"shiftId",Long.toString(initial),"output",output.toString())));}
            assertTrue(child.waitFor(120,TimeUnit.SECONDS));assertEquals(0,child.exitValue(),"inspect browser evidence: "+output);assertTrue(Files.exists(output.resolve("passed.json")));
            assertEquals("PAID",f.jdbc.queryForObject("select status from gas_order where order_id=?",String.class,row.getOrderId()));
            assertEquals(1,f.jdbc.queryForObject("select count(*) from gas_shift where station_id=? and user_id=? and active_flag is null",Integer.class,f.station,f.employee));
            System.out.println("M5_STAFF: REAL_BROWSER_PASS "+output);
        } finally {if(child.isAlive()){child.descendants().forEach(ProcessHandle::destroy);child.destroyForcibly();child.waitFor(10,TimeUnit.SECONDS);}f.browserStopped=!child.isAlive();assertTrue(f.browserStopped);}
    }
}
