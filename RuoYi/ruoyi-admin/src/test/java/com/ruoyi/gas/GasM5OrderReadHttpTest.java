package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import com.fasterxml.jackson.databind.*;
import com.ruoyi.framework.shiro.service.SysPasswordService;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.h5.H5User;
import com.ruoyi.gas.mapper.GasPayTxnMapper;
import com.ruoyi.gas.service.*;
import com.ruoyi.gas.service.impl.RefundApplicationService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Owned ACTIVE fixtures, real Shiro/CSRF/HTTP/MySQL and live browser. No global dispatch or DDL. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M5_ORDER_READ",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "server.address=127.0.0.1","spring.quartz.auto-startup=false","spring.quartz.job-store-type=memory",
    "spring.datasource.druid.master.url=jdbc:mysql://127.0.0.1:3306/ry?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
    "spring.datasource.druid.slave.enabled=false","gas.h5.mock-mode=true","ruoyi.addressEnabled=false",
    "shiro.user.captchaEnabled=false","csrf.enabled=true","logging.level.com.ruoyi=INFO"})
class GasM5OrderReadHttpTest {
    @LocalServerPort int port;
    @Autowired DataSource datasource;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired SysPasswordService passwords;
    @Autowired InventoryAccountingGate gate;
    @Autowired IInventoryService inventory;
    @Autowired IH5OrderService orders;
    @Autowired IH5StaffService staff;
    @Autowired IGasShiftService shifts;
    @Autowired GasPayTxnMapper payments;
    @Autowired RefundApplicationService refunds;
    ObjectMapper json=new ObjectMapper();
    long buyer,member,merchant,user,employee,ownRole,unrelatedRole,listAllRole,station,otherStation;
    final List<Long> stations=new ArrayList<>(),departments=new ArrayList<>(),guns=new ArrayList<>(),menus=new ArrayList<>(),roles=new ArrayList<>();
    String tag,login,password,phone,csrf;String completed,processing,foreign;
    H5User customer,worker;
    HttpClient client;
    Map<String,Object> activeBefore;
    boolean browserStopped=true,httpLoggedIn=false;
    int expectedAudits;

    @BeforeEach void setup() throws Exception {
        try(var c=datasource.getConnection()){var uri=URI.create(c.getMetaData().getURL().substring(5));assertEquals("127.0.0.1",uri.getHost());assertEquals(3306,uri.getPort());assertEquals("/ry",uri.getPath());}
        gate.requireActive();activeBefore=jdbc.queryForMap("select * from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2'");
        tag="M5-"+uuid().substring(0,12);login="m5"+uuid().substring(0,12);password=uuid().substring(0,16);
        tx.executeWithoutResult(status->{
            jdbc.update("insert into gas_buyer(buyer_name,status) values(?,'0')",tag);buyer=id();
            jdbc.update("insert into gas_member(openid,status) values(?,'0')",tag);member=id();phone="199"+String.format("%08d",member);
            assertEquals(0,count("select count(*) from gas_member where phone=?",phone));jdbc.update("update gas_member set phone=?,phone_bound_at=now() where member_id=?",phone,member);
            jdbc.update("insert into gas_buyer_merchant(buyer_id,channel,merchant_no,status) values(?,'LAKALA',?,'0')",buyer,tag);merchant=id();
            station=station();otherStation=station();
            user=createUser(login,password,departments.get(0));employee=createUser("s"+login,password,departments.get(0));
            ownRole=role("3","gas:order:list","gas:order:query","gas:order:export");
            unrelatedRole=role("1","gas:inventory:list");listAllRole=role("1","gas:order:list");
            jdbc.update("insert into sys_user_role(user_id,role_id) values(?,?),(?,?)",user,ownRole,user,unrelatedRole);
            assertEquals(1,jdbc.update("insert into sys_user_role(user_id,role_id) select ?,role_id from sys_role where role_key='gas_staff' and status='0' and del_flag='0'",employee));
            jdbc.update("insert into gas_staff_binding(user_id,openid,station_id,bound_at) values(?,?,?,now())",employee,"staff-"+tag,station);
        });
        customer=H5User.member(tag,member,true);worker=H5User.staff("staff-"+tag,employee,station,H5User.ROLE_STAFF);
        long shift=shifts.startShift(worker).getShiftId();
        GasOrder a=paid(guns.get(0),"280"),b=paid(guns.get(0),"35");
        String proof=(String)staff.inspectRedeemToken(worker,orders.redeemToken(customer,a.getOrderNo()).getToken()).get("verificationId");
        staff.redeem(worker,proof,shift,new BigDecimal("120"));
        staff.inspectRedeemToken(worker,orders.redeemToken(customer,b.getOrderNo()).getToken());
        refunds.applyCustomer(customer,b.getOrderNo(),uuid(),"<img src=x onerror=alert(1)> 只读退款追溯测试");
        completed=a.getOrderNo();processing=b.getOrderNo();foreign=orders.createOrder(customer,guns.get(1),new BigDecimal("35"),null,uuid()).getOrderNo();
        // Owned timestamps make payment-day/completion-day filters deterministic; no existing row touched.
        jdbc.update("update gas_order set create_time='2026-02-09 12:00:00',paid_at='2026-02-10 12:00:00',completed_at='2026-02-11 12:00:00' where order_id=?",a.getOrderId());
        loginHttp();
    }
    private long station() {
        jdbc.update("insert into sys_dept(parent_id,ancestors,dept_name,status,del_flag) values(100,'0,100',?,'0','0')",tag+stations.size());long dept=id();departments.add(dept);
        jdbc.update("insert into gas_station(buyer_id,dept_id,station_code,station_name,qr_token,status) values(?,?,?,?,?,'0')",buyer,dept,tag+stations.size(),tag+stations.size(),uuid());long station=id();stations.add(station);
        jdbc.update("insert into gas_gun(station_id,gun_no,gas_type,status) values(?,1,'CNG','0')",station);long gun=id();guns.add(gun);
        jdbc.update("insert into gas_gun_price(gun_id,price,effective_from) values(?,3.5,date_sub(now(),interval 1 minute))",gun);
        jdbc.update("insert into gas_purchase_batch(batch_no,buyer_id,station_id,gas_type,purchase_date,qty,unit_price,amount) values(?,?,?,'CNG',curdate(),100,3,300)",tag+station,buyer,station);long batch=id();
        GasPurchaseReceipt receipt=new GasPurchaseReceipt();receipt.setBatchId(batch);receipt.setQty(new BigDecimal("100"));receipt.setReceivedAt(new Date());receipt.setCreateBy("m5-read-fixture");inventory.receive(receipt);return station;
    }
    private long createUser(String name,String password,long dept) {
        String salt=uuid().substring(0,6);jdbc.update("insert into sys_user(login_name,user_name,password,salt,dept_id,status,del_flag,pwd_update_date) values(?,?,?,?,?,'0','0',now())",name,name,passwords.encryptPassword(name,password,salt),salt,dept);return id();
    }
    private long role(String scope,String...permissions) {
        jdbc.update("insert into sys_role(role_name,role_key,role_sort,data_scope,status,del_flag) values(?,?,99,?,'0','0')",tag,tag+roles.size(),scope);long role=id();roles.add(role);
        for(String permission:permissions){jdbc.update("insert into sys_menu(menu_name,parent_id,order_num,url,menu_type,visible,perms) values(?,0,99,'','F','0',?)",tag,permission);long menu=id();menus.add(menu);jdbc.update("insert into sys_role_menu(role_id,menu_id) values(?,?)",role,menu);}return role;
    }
    private GasOrder paid(long gun,String amount) {
        GasOrder row=orders.createOrder(customer,gun,new BigDecimal(amount),null,uuid());orders.pay(customer,row.getOrderNo());var payment=payments.selectTxnsByOrderId(row.getOrderId()).get(0);
        assertEquals("success",orders.handleNotify(merchant,payment.getOutTradeNo(),"MOCK-"+uuid(),"WECHAT",amount,"{\"mock\":true}"));return row;
    }
    private void loginHttp() throws Exception {
        client=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
        var result=send("POST","/login",Map.of("username",login,"password",password,"rememberMe","false"));assertEquals(0,json.readTree(result.body()).path("code").asInt());expectedAudits++;httpLoggedIn=true;
        send("GET","/index",null);
        String page=new String(send("GET","/gas/order",null).body(),StandardCharsets.UTF_8);
        var matcher=java.util.regex.Pattern.compile("<meta\\b(?=[^>]*name=\"csrf-token\")[^>]*content=\"([^\"]+)\"").matcher(page);assertTrue(matcher.find(),"framework CSRF meta");csrf=matcher.group(1);
    }

    @Test void realScopeFiltersHistoryAndRedactedProjection() throws Exception {
        var authenticated=client;client=HttpClient.newBuilder().build();
        try {
            denyAnonymous(send("POST","/gas/order/list",Map.of()));denyAnonymous(send("POST","/gas/order/export",Map.of()));
            denyAnonymous(send("GET","/gas/order/detail/"+completed,null));denyAnonymous(send("GET","/gas/order/records/"+completed+"?kind=PAYMENTS",null));
        } finally {client=authenticated;}
        assertEquals(2,list(Map.of()).path("total").asInt());
        assertEquals(0,list(Map.of("stationId",Long.toString(otherStation))).path("total").asInt());
        assertEquals(2,list(Map.of("buyerId",Long.toString(buyer),"memberPhone",phone)).path("total").asInt());
        JsonNode pending=list(Map.of("pendingOnly","true"));assertEquals(1,pending.path("total").asInt());assertEquals(completed,pending.path("rows").get(0).path("orderNo").asText());
        assertEquals(0,new BigDecimal("20").compareTo(pending.path("rows").get(0).path("pendingQty").decimalValue()));
        assertEquals(1,list(Map.of("timeBasis","PAID","beginDate","2026-02-10","endDate","2026-02-10")).path("total").asInt());
        assertEquals(0,list(Map.of("timeBasis","COMPLETED","beginDate","2026-02-10","endDate","2026-02-10")).path("total").asInt());
        assertEquals(1,list(Map.of("timeBasis","COMPLETED","beginDate","2026-02-11","endDate","2026-02-11")).path("total").asInt());
        assertEquals(1,list(Map.of("pageSize","1","pageNum","2")).path("rows").size());
        assertFalse(list(Map.of()).toString().contains(phone));
        reject(send("GET","/gas/order/detail/"+foreign,null));
        for(String kind:List.of("PAYMENTS","REFUNDS","VERIFICATIONS","LOGS","ALLOCATIONS")) {
            reject(send("GET","/gas/order/records/"+foreign+"?kind="+kind,null));
            JsonNode records=json.readTree(send("GET","/gas/order/records/"+(kind.equals("REFUNDS")?processing:completed)+"?kind="+kind,null).body());assertEquals(0,records.path("code").asInt());assertTrue(records.path("total").asInt()>0,kind);
            for(String field:List.of("rawNotify","raw_notify","tokenDigest","token_digest","verificationId","verification_id","leaseToken","lease_token","requestKey","request_key","payUrl"))for(JsonNode row:records.path("rows"))assertFalse(row.has(field),field);
        }
        assertEquals("COMPLETED",list(Map.of("orderNo",completed)).path("rows").get(0).path("status").asText());
        reject(send("POST","/gas/order/list",Map.of("timeBasis","paid_at or 1=1")));
        System.out.println("M5_READ: FILTER_SCOPE_REDACTION_REAL_HTTP_PASS");
    }

    @Test void directExcelScopeIntersectionAndFreshRevocation() throws Exception {
        var workbook=send("POST","/gas/order/export",Map.of());assertExcel(workbook.body(),2);
        jdbc.update("insert into sys_user_role(user_id,role_id) values(?,?)",user,listAllRole);
        assertEquals(3,list(Map.of("buyerId",Long.toString(buyer))).path("total").asInt()); // list may now see both fixture stations
        assertExcel(send("POST","/gas/order/export",Map.of("buyerId",Long.toString(buyer))).body(),2); // export remains OWN
        reject(send("GET","/gas/order/detail/"+foreign,null));
        assertExcel(send("POST","/gas/order/export",Map.of("stationId",Long.toString(otherStation))).body(),0);
        long exportMenu=jdbc.queryForObject("select m.menu_id from sys_menu m join sys_role_menu rm on rm.menu_id=m.menu_id where rm.role_id=? and m.perms='gas:order:export'",Long.class,ownRole);
        jdbc.update("delete from sys_role_menu where role_id=? and menu_id=?",ownRole,exportMenu);
        reject(send("POST","/gas/order/export",Map.of())); // cached Shiro grant must not bypass current permission
        jdbc.update("update sys_user set status='1' where user_id=?",user);
        reject(send("POST","/gas/order/list",Map.of()));
        System.out.println("M5_READ: STREAM_EXCEL_INTERSECTION_FRESH_REVOCATION_PASS");
    }

    @Test void realBrowserListDetailEveryHistoryTabAndExcel() throws Exception {
        assertNotNull(System.getenv("PLAYWRIGHT_MODULE"),"browser prerequisite required; no skip");
        Path cwd=Path.of("../..").toAbsolutePath().normalize().resolve("h5"),output=Files.createTempDirectory("gas-m5-orders-");
        Process child=new ProcessBuilder("node","tests/m5-order-read.acceptance.mjs").directory(cwd.toFile()).redirectErrorStream(true).redirectOutput(output.resolve("browser.log").toFile()).start();browserStopped=false;
        try {
            try(var input=child.getOutputStream()){input.write(json.writeValueAsBytes(Map.of("backend",base(),"login",login,"password",password,"completed",completed,"processing",processing,"foreign",foreign,"output",output.toString())));}
            assertTrue(child.waitFor(120,TimeUnit.SECONDS));assertEquals(0,child.exitValue(),"browser evidence: "+output);
            assertExcel(Files.readAllBytes(output.resolve("orders.xlsx")),2);assertExcel(Files.readAllBytes(output.resolve("orders-after-back.xlsx")),2);assertTrue(Files.exists(output.resolve("passed.json")));
            System.out.println("M5_READ: REAL_BROWSER_PASS "+output);
        } finally {
            if(child.isAlive()){child.descendants().forEach(ProcessHandle::destroy);child.destroyForcibly();child.waitFor(10,TimeUnit.SECONDS);}
            browserStopped=!child.isAlive();assertTrue(browserStopped);
            if(Files.exists(output.resolve("audit-count.txt")))expectedAudits+=Integer.parseInt(Files.readString(output.resolve("audit-count.txt")).trim());
        }
    }
    private JsonNode list(Map<String,String> params) throws Exception {JsonNode body=json.readTree(send("POST","/gas/order/list",params).body());assertEquals(0,body.path("code").asInt(),body.path("msg").asText());assertTrue(body.has("total"));return body;}
    private void denyAnonymous(HttpResponse<byte[]> response) throws Exception {
        if(response.statusCode()==302){assertEquals(URI.create(base()+"/login"),URI.create(base()).resolve(response.headers().firstValue("Location").orElseThrow()));assertEquals(0,response.body().length);}
        else reject(response);
    }
    private void reject(HttpResponse<byte[]> response) throws Exception {JsonNode body=json.readTree(response.body());assertTrue(body.has("code"),"rejection envelope: HTTP="+response.statusCode()+", locationPath="+response.headers().firstValue("Location").map(v->URI.create(v).getPath()).orElse("none"));assertNotEquals("0",body.path("code").asText());}
    private void assertExcel(byte[] data,int rows) throws Exception {
        try(var book=org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(data))){var sheet=book.getSheetAt(0);assertEquals(rows,sheet.getLastRowNum());for(var row:sheet)for(var cell:row){assertNotEquals(org.apache.poi.ss.usermodel.CellType.FORMULA,cell.getCellType());assertFalse(cell.toString().contains(foreign));assertFalse(cell.toString().contains(phone));}}
    }
    private HttpResponse<byte[]> send(String method,String path,Map<String,String> params) throws Exception {
        String body=params==null?"":params.entrySet().stream().map(e->URLEncoder.encode(e.getKey(),StandardCharsets.UTF_8)+"="+URLEncoder.encode(e.getValue(),StandardCharsets.UTF_8)).collect(java.util.stream.Collectors.joining("&"));
        var request=HttpRequest.newBuilder(URI.create(base()+path)).timeout(Duration.ofSeconds(20)).header("X-Requested-With","XMLHttpRequest");
        if(csrf!=null)request.header("X-CSRF-Token",csrf);
        if(params!=null)request.header("Content-Type","application/x-www-form-urlencoded");
        request.method(method,params==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body));return client.send(request.build(),HttpResponse.BodyHandlers.ofByteArray());
    }
    private String base(){return "http://127.0.0.1:"+port;}
    private String uuid(){return UUID.randomUUID().toString().replace("-","");}
    private long id(){return jdbc.queryForObject("select last_insert_id()",Long.class);}
    private int count(String sql,Object...args){return jdbc.queryForObject(sql,Integer.class,args);}

    @AfterEach void cleanup() throws Exception {
        assertTrue(browserStopped,"browser must stop before cleanup");
        if(buyer==0)return;
        if(httpLoggedIn){send("GET","/logout",null);expectedAudits++;httpLoggedIn=false;}
        long deadline=System.nanoTime()+Duration.ofSeconds(5).toNanos();
        while(count("select count(*) from sys_logininfor where login_name=?",login)<expectedAudits && System.nanoTime()<deadline)Thread.sleep(20);
        assertTrue(count("select count(*) from sys_logininfor where login_name=?",login)>=expectedAudits);
        tx.executeWithoutResult(status->{
            for(Long order:jdbc.queryForList("select order_id from gas_order where buyer_id=?",Long.class,buyer)){
                jdbc.update("delete from gas_dynamic_token where token_type='REDEEM' and ref_id=?",order);
                for(String table:List.of("gas_refund_event","gas_refund","gas_redeem_verification","gas_inventory_allocation","gas_inventory_consumption","gas_inventory_reservation","gas_inventory_reserve_task","gas_order_log","gas_pay_txn"))jdbc.update("delete from "+table+" where order_id=?",order);
                jdbc.update("delete from gas_order where order_id=?",order);
            }
            for(long station:stations){jdbc.update("delete from gas_inventory_ledger where pool_id in(select pool_id from gas_inventory_pool where station_id=?)",station);for(String table:List.of("gas_remind","gas_purchase_receipt","gas_purchase_batch","gas_inventory_pool","gas_shift"))jdbc.update("delete from "+table+" where station_id=?",station);}
            for(long gun:guns){jdbc.update("delete from gas_gun_price where gun_id=?",gun);jdbc.update("delete from gas_gun where gun_id=?",gun);}
            for(long id:List.of(user,employee)){jdbc.update("delete from gas_staff_binding where user_id=?",id);jdbc.update("delete from sys_user_role where user_id=?",id);jdbc.update("delete from sys_user where user_id=?",id);}
            jdbc.update("delete from sys_user_online where login_name=?",login);jdbc.update("delete from sys_logininfor where login_name=?",login);
            for(long role:roles){jdbc.update("delete from sys_role_menu where role_id=?",role);jdbc.update("delete from sys_role where role_id=?",role);}
            for(long menu:menus)jdbc.update("delete from sys_menu where menu_id=?",menu);
            for(long station:stations)jdbc.update("delete from gas_station where station_id=?",station);
            for(long dept:departments)jdbc.update("delete from sys_dept where dept_id=?",dept);
            jdbc.update("delete from gas_buyer_merchant where buyer_id=?",buyer);jdbc.update("delete from gas_member where member_id=?",member);jdbc.update("delete from gas_buyer where buyer_id=?",buyer);
        });
        assertEquals(0,count("select count(*) from gas_order where buyer_id=?",buyer));assertEquals(0,count("select count(*) from gas_station where buyer_id=?",buyer));
        assertEquals(activeBefore,jdbc.queryForMap("select * from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2'"));
        System.out.println("M5_READ: OWNED_FIXTURES_CLEANED_ACTIVE_UNCHANGED");
    }
}
