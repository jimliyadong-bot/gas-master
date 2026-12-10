package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import com.fasterxml.jackson.databind.*;
import com.gas.gas.domain.*;
import com.gas.gas.h5.H5User;
import com.gas.gas.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;

/** Explicit ACTIVE localhost fixture suite: real Cookie/Shiro, CSRF, SQL, Excel and browser; no DDL/jobs. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M5_MANAGEMENT",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "server.address=127.0.0.1","spring.quartz.auto-startup=false","spring.quartz.job-store-type=memory",
    "spring.datasource.druid.master.url=jdbc:mysql://127.0.0.1:3306/ry?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
    "spring.datasource.druid.slave.enabled=false","ruoyi.addressEnabled=false",
    "shiro.user.captchaEnabled=false","csrf.enabled=true","logging.level.com.gas=INFO"})
class GasM5ManagementHttpTest {
    @LocalServerPort int port;
    @Autowired ApplicationContext context;
    @Autowired IGasPurchaseBatchService batches;
    @Autowired IGasPurchasePaymentService payments;
    GasM5OrderReadHttpTest f;
    ObjectMapper json=new ObjectMapper();
    long batch,foreignBatch,empty,foreignEmpty,pool,foreignPool,receipt,foreignReceipt,payment,foreignPayment,orderId,foreignOrderId;
    int expectedOperations;
    static final Set<String> AUDITED=Set.of("/gas/purchase/batch/export","/gas/purchase/receipt/export","/gas/purchase/payment/export","/gas/inventory/pool/export","/gas/inventory/ledger/export","/gas/purchase/batch/add","/gas/purchase/batch/edit","/gas/purchase/batch/remove","/gas/purchase/batch/invoice","/gas/purchase/receipt/add","/gas/purchase/payment/add","/gas/purchase/payment/remove","/gas/inventory/adjust","/gas/inventory/alert","/gas/shift/force");
    @BeforeEach void setup()throws Exception {
        f=new GasM5OrderReadHttpTest();context.getAutowireCapableBeanFactory().autowireBean(f);f.port=port;f.setup();
        f.tx.executeWithoutResult(status->{
            f.jdbc.update("update sys_menu m join sys_role_menu rm on rm.menu_id=m.menu_id set m.perms='gas:buyer:list' where rm.role_id=?",f.unrelatedRole);
            for(String family:List.of("batch","receipt","payment","inventory","remind","shift")) {
                grant(f.ownRole,"gas:"+family+":*");grant(f.listAllRole,"gas:"+family+":list");
            }
        });
        // Refresh only this owned session's principal after fixture grants; no existing account touched.
        assertEquals("0",json.readTree(send("POST","/login",Map.of("username",f.login,"password",f.password,"rememberMe","false")).body()).path("code").asText());f.expectedAudits++;
        batch=number("select batch_id from gas_purchase_batch where station_id=?",f.station);foreignBatch=number("select batch_id from gas_purchase_batch where station_id=?",f.otherStation);
        pool=number("select pool_id from gas_inventory_pool where station_id=?",f.station);foreignPool=number("select pool_id from gas_inventory_pool where station_id=?",f.otherStation);
        receipt=number("select receipt_id from gas_purchase_receipt where station_id=?",f.station);foreignReceipt=number("select receipt_id from gas_purchase_receipt where station_id=?",f.otherStation);
        empty=newBatch(f.station,"-E");foreignEmpty=newBatch(f.otherStation,"-F");
        payment=newPayment(batch);foreignPayment=newPayment(foreignBatch);
        completeForeignOwnedOrder();
        orderId=number("select order_id from gas_order where order_no=? and buyer_id=?",f.completed,f.buyer);foreignOrderId=number("select order_id from gas_order where order_no=? and buyer_id=?",f.foreign,f.buyer);
        for(long station:List.of(f.station,f.otherStation)) f.jdbc.update("insert into gas_remind(remind_type,buyer_id,station_id,pool_id,batch_id,seq,content,plan_send_at,status,create_time) values('STOCK_ALERT',?,?,?,0,999,?,date_add(now(),interval 1 day),'PENDING',now())",f.buyer,station,station==f.station?pool:foreignPool,station==f.station?"<img src=x onerror=alert(9)> OWNED提醒":"FOREIGN-"+f.tag);
    }
    private void grant(long role,String permission){f.jdbc.update("insert into sys_menu(menu_name,parent_id,order_num,url,menu_type,visible,perms) values(?,0,99,'','F','0',?)",f.tag,permission);long menu=number("select last_insert_id()");f.menus.add(menu);f.jdbc.update("insert into sys_role_menu(role_id,menu_id) values(?,?)",role,menu);}
    private long newBatch(long station,String suffix){var b=new GasPurchaseBatch();b.setBatchNo(f.tag+suffix);b.setStationId(station);b.setGasType("CNG");b.setPurchaseDate(new Date());b.setQty(new BigDecimal("100"));b.setUnitPrice(new BigDecimal("3"));b.setCreateBy("owned-m5-management");batches.insertBatch(b);return b.getBatchId();}
    private long newPayment(long batch){var p=new GasPurchasePayment();p.setBatchId(batch);p.setAmount(new BigDecimal("10"));p.setPaidAt(new Date());p.setPayMethod("BANK");p.setCreateBy("owned-m5-management");payments.insertPayment(p);return p.getPaymentId();}
    private void completeForeignOwnedOrder(){
        f.jdbc.update("update sys_user set dept_id=? where user_id=?",f.departments.get(1),f.user);
        long role=number("select role_id from sys_role where role_key='gas_staff' and status='0' and del_flag='0'");
        f.jdbc.update("insert into sys_user_role(user_id,role_id) values(?,?)",f.user,role);
        f.jdbc.update("insert into gas_staff_binding(user_id,openid,station_id,bound_at) values(?,?,?,now())",f.user,"other-"+f.tag,f.otherStation);
        var staff=H5User.staff("other-"+f.tag,f.user,f.otherStation,H5User.ROLE_STAFF);long shift=f.shifts.startShift(staff).getShiftId();
        f.orders.pay(f.customer,f.foreign);var txn=f.payments.selectTxnsByOrderId(number("select order_id from gas_order where order_no=?",f.foreign)).get(0);
        assertEquals("success",f.orders.handleNotify(f.merchant,txn.getOutTradeNo(),"MOCK-"+UUID.randomUUID(),"WECHAT","35","{\"mock\":true}"));
        String proof=(String)f.staff.inspectRedeemToken(staff,f.orders.redeemToken(f.customer,f.foreign).getToken()).get("verificationId");
        f.staff.redeem(staff,proof,shift,new BigDecimal("12"));f.shifts.endShift(staff,shift);
        f.jdbc.update("delete from gas_staff_binding where user_id=?",f.user);f.jdbc.update("delete from sys_user_role where user_id=? and role_id=?",f.user,role);f.jdbc.update("update sys_user set dept_id=? where user_id=?",f.departments.get(0),f.user);
    }
    private String base(){return "http://127.0.0.1:"+port;}
    private long number(String sql,Object...args){return f.jdbc.queryForObject(sql,Long.class,args);}
    private Map<String,String> filter(){return Map.of("buyerId",Long.toString(f.buyer));}
    private HttpResponse<byte[]> send(String method,String path,Map<String,String> fields)throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base()+path)).timeout(Duration.ofSeconds(20)).header("X-Requested-With","XMLHttpRequest");
        if(f.csrf!=null)request.header("X-CSRF-Token",f.csrf);
        String body=fields==null?"":fields.entrySet().stream().map(e->URLEncoder.encode(e.getKey(),StandardCharsets.UTF_8)+"="+URLEncoder.encode(e.getValue(),StandardCharsets.UTF_8)).collect(java.util.stream.Collectors.joining("&"));
        if(fields!=null)request.header("Content-Type","application/x-www-form-urlencoded");
        request.method(method,fields==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body));
        var response=f.client.send(request.build(),HttpResponse.BodyHandlers.ofByteArray());
        if(method.equals("POST") && AUDITED.contains(path))expectedOperations++;
        return response;
    }
    private JsonNode table(String path,Map<String,String> filter)throws Exception {var result=json.readTree(send("POST",path,filter).body());assertEquals("0",result.path("code").asText(),result.path("msg").asText());return result;}
    private void ok(HttpResponse<byte[]> response)throws Exception {var result=json.readTree(response.body());assertEquals("0",result.path("code").asText(),result.path("msg").asText());}
    private void denied(HttpResponse<byte[]> response)throws Exception {var result=json.readTree(response.body());assertTrue(result.has("code"));assertNotEquals("0",result.path("code").asText());}
    private String html(String path)throws Exception {var r=send("GET",path,null);assertEquals(200,r.statusCode());assertEquals("no-store",r.headers().firstValue("Cache-Control").orElse(""));return new String(r.body(),StandardCharsets.UTF_8);}
    private void excel(byte[] bytes)throws Exception {try(var book=org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(bytes))){var sheet=book.getSheetAt(0);assertTrue(sheet.getLastRowNum()>0);for(var row:sheet)for(var cell:row){assertNotEquals(org.apache.poi.ss.usermodel.CellType.FORMULA,cell.getCellType());assertNotEquals(f.tag+"1",cell.toString(),"foreign station name");assertFalse(cell.toString().contains(f.tag+f.otherStation),"foreign batch number");assertFalse(cell.toString().contains("FOREIGN-"));assertFalse(cell.toString().contains(f.foreign));}}}
    @Test void listsPagesAndLinkedRecordsKeepFreshOwnScope()throws Exception {
        for(String path:List.of("/gas/purchase/batch/list","/gas/purchase/receipt/list","/gas/purchase/payment/list","/gas/inventory/pool/list","/gas/inventory/ledger/list","/gas/remind/list","/gas/shift/list")) {
            var rows=table(path,Map.of("buyerId",Long.toString(f.buyer),"params[m5StationScope]",Long.toString(f.otherStation)));assertTrue(rows.path("total").asInt()>0,path);
            for(var row:rows.path("rows"))assertEquals(Long.toString(f.station),row.path("stationId").asText(),path);
            assertEquals(0,table(path,Map.of("stationId",Long.toString(f.otherStation))).path("total").asInt(),path);
        }
        String today=f.jdbc.queryForObject("select date_format(curdate(),'%Y-%m-%d')",String.class);
        for(String path:List.of("/gas/purchase/batch/list","/gas/purchase/receipt/list","/gas/purchase/payment/list","/gas/inventory/ledger/list","/gas/remind/list")) {
            assertTrue(table(path,Map.of("params[beginDate]",today,"params[endDate]",today)).path("total").asInt()>0,"end day includes non-midnight records: "+path);
            assertEquals(0,table(path,Map.of("params[endDate]","2000-01-01")).path("total").asInt());
            denied(send("POST",path,Map.of("params[beginDate]","2026-02-30")));
        }
        assertEquals(0,table("/gas/purchase/payment/list",Map.of("gasType","LNG")).path("total").asInt());
        assertEquals(0,table("/gas/inventory/trace/list",Map.of("stationId",Long.toString(f.otherStation),"scopeStationId",Long.toString(f.otherStation))).path("total").asInt());
        for(String path:List.of("/gas/purchase/batch/edit/"+foreignBatch,"/gas/purchase/batch/invoice/"+foreignBatch,"/gas/inventory/adjust/"+foreignPool,"/gas/inventory/alert/"+foreignPool,"/gas/inventory/pool/receipts/"+foreignPool,"/gas/inventory/trace/"+foreignOrderId))denied(send("GET",path,null));
        denied(send("POST","/gas/inventory/trace/"+foreignOrderId+"/allocations",Map.of()));
        assertFalse(html("/gas/purchase/receipt/add").contains(f.tag+"-F"));assertFalse(html("/gas/purchase/payment/add").contains(f.tag+"-F"));
        f.jdbc.update("update sys_user set status='1' where user_id=?",f.user);
        for(String path:List.of("/gas/purchase/batch","/gas/purchase/receipt","/gas/purchase/payment","/gas/inventory","/gas/remind","/gas/shift"))denied(send("GET",path,null));
        System.out.println("M5_MANAGEMENT: REAL_FRESH_READ_SCOPE_AND_LINKED_PAGES_PASS");
    }
    @Test void operationScopesIntersectForExportsWritesAndButtonsDespiteAllListRole()throws Exception {
        f.jdbc.update("insert into sys_user_role(user_id,role_id) values(?,?)",f.user,f.listAllRole);
        var rows=table("/gas/purchase/batch/list",filter());assertEquals(4,rows.path("total").asInt());
        for(var row:rows.path("rows"))assertEquals(row.path("stationId").asLong()==f.station,row.path("params").path("m5Actions").path("gas:batch:edit").asBoolean());
        var noCsrf=HttpRequest.newBuilder(URI.create(base()+"/gas/purchase/batch/export")).header("X-Requested-With","XMLHttpRequest").header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("buyerId="+f.buyer)).build();
        denied(f.client.send(noCsrf,HttpResponse.BodyHandlers.ofByteArray())); // filter denies before @Log/controller
        for(String path:List.of("/gas/purchase/batch/export","/gas/purchase/receipt/export","/gas/purchase/payment/export","/gas/inventory/pool/export","/gas/inventory/ledger/export","/gas/inventory/trace/export","/gas/inventory/trace/"+orderId+"/export","/gas/remind/export"))excel(send("POST",path,filter()).body());
        denied(send("GET","/gas/purchase/batch/edit/"+foreignBatch,null));
        denied(send("POST","/gas/inventory/adjust",Map.of("poolId",Long.toString(foreignPool),"receiptId",Long.toString(foreignReceipt),"qty","1","reason","must reject")));
        denied(send("POST","/gas/inventory/trace/"+foreignOrderId+"/export",Map.of()));
        f.jdbc.update("update sys_menu m join sys_role_menu rm on rm.menu_id=m.menu_id set m.perms='gas:batch:list' where rm.role_id=? and m.perms='gas:batch:*'",f.ownRole);
        var revoked=send("POST","/gas/purchase/batch/export",filter());denied(revoked);
        // This configuration rechecks Shiro before @Log; a cached-grant configuration instead reaches the fresh service guard.
        if(json.readTree(revoked.body()).path("msg").asText().equals(com.gas.common.utils.security.PermissionUtils.getMsg("Subject does not have permission [gas:batch:export]")))expectedOperations--;
        denied(send("GET","/gas/purchase/batch/edit/"+batch,null));
        assertEquals(4,table("/gas/purchase/batch/list",filter()).path("total").asInt());
        System.out.println("M5_MANAGEMENT: REAL_EXPORT_INTERSECTION_FRESH_REVOCATION_PASS");
    }
    private Map<String,String> batchFields(long id,long station,String suffix){
        var fields=new HashMap<String,String>(Map.of("stationId",Long.toString(station),"batchNo",f.tag+suffix,"gasType","CNG","purchaseDate","2026-11-30","qty","100","unitPrice","3","amount","0.01","buyerId",Long.toString(f.buyer+1000000),"payStatus","PAID","invoiceStatus","INVOICED"));
        if(id>0){fields.put("batchId",Long.toString(id));fields.put("version",Long.toString(number("select version from gas_purchase_batch where batch_id=?",id)));}return fields;
    }
    @Test void writesRemainScopedAtomicAndKeepAdjustmentFacts()throws Exception {
        denied(send("POST","/gas/purchase/batch/add",batchFields(0,f.otherStation,"-N")));
        ok(send("POST","/gas/purchase/batch/add",batchFields(0,f.station,"-N")));
        long added=number("select batch_id from gas_purchase_batch where batch_no=? and buyer_id=?",f.tag+"-N",f.buyer);
        assertEquals("UNPAID",f.jdbc.queryForObject("select pay_status from gas_purchase_batch where batch_id=?",String.class,added));assertEquals("UNINVOICED",f.jdbc.queryForObject("select invoice_status from gas_purchase_batch where batch_id=?",String.class,added));
        assertEquals(0,f.jdbc.queryForObject("select amount from gas_purchase_batch where batch_id=?",BigDecimal.class,added).compareTo(new BigDecimal("300")));
        denied(send("POST","/gas/purchase/batch/edit",batchFields(added,f.otherStation,"-N")));
        denied(send("POST","/gas/purchase/batch/edit",batchFields(foreignEmpty,f.station,"-F")));
        ok(send("POST","/gas/purchase/batch/edit",batchFields(added,f.station,"-N")));
        assertEquals(f.login,f.jdbc.queryForObject("select update_by from gas_purchase_batch where batch_id=?",String.class,added));
        var gasChange=batchFields(batch,f.station,Long.toString(f.station));gasChange.put("gasType","LNG");denied(send("POST","/gas/purchase/batch/edit",gasChange));
        denied(send("POST","/gas/purchase/batch/remove",Map.of("ids",empty+","+foreignEmpty)));assertEquals(2,number("select count(*) from gas_purchase_batch where batch_id in (?,?)",empty,foreignEmpty));
        denied(send("POST","/gas/purchase/payment/remove",Map.of("ids",payment+","+foreignPayment)));assertEquals(2,number("select count(*) from gas_purchase_payment where payment_id in (?,?)",payment,foreignPayment));
        denied(send("POST","/gas/purchase/batch/invoice",Map.of("batchId",Long.toString(foreignBatch),"invoiceStatus","INVOICED","invoiceNo","forbidden")));
        denied(send("POST","/gas/purchase/receipt/add",Map.of("batchId",Long.toString(foreignEmpty),"qty","1","receivedAt","2026-11-30 12:00:00")));
        denied(send("POST","/gas/purchase/payment/add",Map.of("batchId",Long.toString(foreignBatch),"amount","1","paidAt","2026-11-30","payMethod","BANK")));
        denied(send("POST","/gas/inventory/adjust",Map.of("poolId",Long.toString(pool),"receiptId",Long.toString(foreignReceipt),"qty","1","reason","wrong receipt")));
        denied(send("POST","/gas/inventory/adjust",Map.of("poolId",Long.toString(pool),"receiptId",Long.toString(receipt),"qty","1","reason","   ")));
        ok(send("POST","/gas/inventory/adjust",Map.of("poolId",Long.toString(pool),"receiptId",Long.toString(receipt),"qty","40","reason","OWNED盘盈补分摊","operator","forged-operator")));
        ok(send("POST","/gas/inventory/adjust",Map.of("poolId",Long.toString(pool),"receiptId",Long.toString(receipt),"qty","-5","reason","OWNED盘亏留痕")));
        var reservedGuard=send("POST","/gas/inventory/adjust",Map.of("poolId",Long.toString(pool),"receiptId",Long.toString(receipt),"qty","-6","reason","must preserve paid reservation"));denied(reservedGuard);assertTrue(json.readTree(reservedGuard.body()).path("msg").asText().contains("有效预占"));
        assertEquals(2,number("select count(*) from gas_inventory_ledger where pool_id=? and biz_type='ADJUST'",pool));
        var auditRows=table("/gas/inventory/ledger/list",Map.of("poolId",Long.toString(pool),"bizType","ADJUST"));assertEquals(2,auditRows.path("total").asInt());
        var reasons=new HashSet<String>();for(var row:auditRows.path("rows")){assertEquals(f.login,row.path("operator").asText());assertEquals(receipt,row.path("receiptId").asLong());assertEquals(f.station,row.path("stationId").asLong());assertFalse(row.path("createTime").asText().isEmpty());reasons.add(row.path("reason").asText());assertEquals(0,row.path("qty").decimalValue().compareTo(new BigDecimal(row.path("reason").asText().contains("盘盈")?"40":"-5")));}assertEquals(Set.of("OWNED盘盈补分摊","OWNED盘亏留痕"),reasons);
        assertEquals(0,f.jdbc.queryForObject("select pending_qty from gas_inventory_consumption where order_id=?",BigDecimal.class,orderId).compareTo(BigDecimal.ZERO));
        assertEquals(0,f.jdbc.queryForObject("select consumed from gas_inventory_pool where pool_id=?",BigDecimal.class,pool).compareTo(new BigDecimal("120")));
        assertEquals(0,f.jdbc.queryForObject("select qty+adjusted-consumed from gas_purchase_receipt where receipt_id=?",BigDecimal.class,receipt).compareTo(new BigDecimal("15")));
        denied(send("POST","/gas/inventory/alert",Map.of("poolId",Long.toString(foreignPool),"alertThreshold","1")));
        denied(send("POST","/gas/inventory/alert",Map.of("poolId",Long.toString(pool),"alertThreshold","0.001")));
        ok(send("POST","/gas/inventory/alert",Map.of("poolId",Long.toString(pool),"alertThreshold","1")));
        ok(send("POST","/gas/inventory/alert",Map.of("poolId",Long.toString(pool),"alertThreshold","")));
        denied(send("POST","/gas/purchase/batch/invoice",Map.of("batchId",Long.toString(batch),"invoiceStatus","UNKNOWN")));
        ok(send("POST","/gas/purchase/batch/invoice",Map.of("batchId",Long.toString(batch),"invoiceStatus","INVOICED","invoiceNo","OWNED-123")));
        ok(send("POST","/gas/purchase/receipt/add",Map.of("requestId",UUID.randomUUID().toString().replace("-",""),"batchId",Long.toString(empty),"qty","10","receivedAt","2026-11-30 12:00:00")));
        assertEquals(1,number("select count(*) from gas_purchase_receipt where batch_id=?",empty));
        ok(send("POST","/gas/purchase/payment/add",Map.of("requestId",UUID.randomUUID().toString().replace("-",""),"batchId",Long.toString(batch),"amount","12.50","paidAt","2026-11-30","payMethod","BANK")));
        ok(send("POST","/gas/purchase/payment/remove",Map.of("ids",Long.toString(payment))));
        long removable=newBatch(f.station,"-R");ok(send("POST","/gas/purchase/batch/remove",Map.of("ids",Long.toString(removable))));
        assertEquals(0,number("select count(*) from gas_purchase_batch where batch_id=?",removable));
        System.out.println("M5_MANAGEMENT: REAL_SCOPED_WRITES_ATOMIC_BULK_AND_ADJUSTMENT_PASS");
    }
    private String managerIdentity(){
        assertEquals(1,f.jdbc.update("insert into sys_user_role(user_id,role_id) select ?,role_id from sys_role where role_key='gas_station_admin' and status='0' and del_flag='0'",f.user));
        f.jdbc.update("insert into gas_staff_binding(user_id,openid,station_id,bound_at) values(?,?,?,now())",f.user,"manager-"+f.tag,f.station);
        return context.getBean(com.gas.gas.h5.H5TokenService.class).issue(H5User.staff("manager-"+f.tag,f.user,f.station,H5User.ROLE_STATION_ADMIN));
    }
    private JsonNode h5(String token,String path)throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base()+path)).timeout(Duration.ofSeconds(20)).header("Authorization","Bearer "+token).header("Accept","application/json").GET().build();
        var response=HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.ofByteArray());var result=json.readTree(response.body());assertEquals("0",result.path("code").asText(),result.path("msg").asText());return result.path("data");
    }
    private JsonNode row(JsonNode rows,String field,String value){for(var row:rows)if(value.equals(row.path(field).asText()))return row;fail("missing owned row: "+field);return null;}
    private void sameNumbers(JsonNode a,JsonNode b,String...fields){for(String field:fields){assertTrue(a.hasNonNull(field) && b.hasNonNull(field),field);assertEquals(0,a.path(field).decimalValue().compareTo(b.path(field).decimalValue()),field);}}
    private void matchingPools(String token,String cngAvailable)throws Exception {
        var overview=h5(token,"/api/h5/m/overview?stationId="+f.otherStation);assertEquals(f.station,overview.path("stationId").asLong());assertEquals(2,overview.path("inventory").size());
        var admin=table("/gas/inventory/pool/list",filter()).path("rows");assertEquals(2,admin.size());
        for(var item:overview.path("inventory")){
            var peer=row(admin,"gasType",item.path("gasType").asText());assertEquals(f.station,item.path("stationId").asLong());
            sameNumbers(item,peer,"totalIn","adjusted","consumed","reserved","available");
            assertEquals(0,item.path("available").decimalValue().compareTo(new BigDecimal("CNG".equals(item.path("gasType").asText())?cngAvailable:"50")));
        }
    }
    private void exportedNumbers(String path,String key,String value,Map<String,String> expected)throws Exception {
        byte[] bytes=send("POST",path,filter()).body();excel(bytes);
        try(var book=org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(bytes))){
            var sheet=book.getSheetAt(0);var columns=new HashMap<String,Integer>();for(var cell:sheet.getRow(0))columns.put(cell.getStringCellValue(),cell.getColumnIndex());assertTrue(columns.containsKey(key));
            boolean found=false;for(int i=1;i<=sheet.getLastRowNum();i++){var record=sheet.getRow(i);if(!value.equals(record.getCell(columns.get(key)).toString()))continue;found=true;for(var entry:expected.entrySet()){assertTrue(columns.containsKey(entry.getKey()),entry.getKey());assertEquals(0,new BigDecimal(record.getCell(columns.get(entry.getKey())).toString().trim()).compareTo(new BigDecimal(entry.getValue())),entry.getKey());}}assertTrue(found);
        }
    }
    @Test void h5BackendShiftAndExcelReconcileBeforeAndAfterReplenishment()throws Exception {
        String token=managerIdentity();var foreignBefore=f.jdbc.queryForMap("select * from gas_inventory_pool where pool_id=?",foreignPool);
        var lng=new GasPurchaseBatch();lng.setBatchNo(f.tag+"-LNG");lng.setStationId(f.station);lng.setGasType("LNG");lng.setPurchaseDate(new Date());lng.setQty(new BigDecimal("50"));lng.setUnitPrice(new BigDecimal("2"));lng.setCreateBy("owned-closeout");batches.insertBatch(lng);
        var arrival=new GasPurchaseReceipt();arrival.setBatchId(lng.getBatchId());arrival.setQty(new BigDecimal("50"));arrival.setReceivedAt(new Date());arrival.setCreateBy("owned-closeout");f.inventory.receive(arrival);
        matchingPools(token,"-30");
        var h5Batch=h5(token,"/api/h5/m/batches/"+batch).path("batch");var adminBatch=row(table("/gas/purchase/batch/list",filter()).path("rows"),"batchId",Long.toString(batch));
        sameNumbers(h5Batch,adminBatch,"qty","amount","receivedQty","paidAmount","unpaidAmount");assertEquals(0,h5Batch.path("unpaidAmount").decimalValue().compareTo(new BigDecimal("290")));
        var tokens=context.getBean(com.gas.gas.h5.H5TokenService.class);
        var customerOrder=h5(tokens.issue(f.customer),"/api/h5/c/order/"+f.completed);var adminOrder=table("/gas/order/list",Map.of("orderNo",f.completed)).path("rows").get(0);
        sameNumbers(customerOrder,adminOrder,"orderAmount","discountAmount","payAmount","refundedAmount","estVolume","actualVolume");assertEquals(customerOrder.path("status").asText(),adminOrder.path("status").asText());
        long shift=number("select shift_id from gas_shift where station_id=? and user_id=? and active_flag=1",f.station,f.employee);f.shifts.endShift(f.worker,shift);
        var summary=h5(tokens.issue(f.worker),"/api/h5/s/shift/"+shift+"/summary");var backShift=row(table("/gas/shift/list",Map.of()).path("rows"),"shiftId",Long.toString(shift));
        sameNumbers(summary,backShift,"proxyCount","redeemCount","cngVolume","lngVolume");assertEquals(0,summary.path("completedPayAmount").decimalValue().compareTo(backShift.path("payAmount").decimalValue()));assertEquals(0,summary.path("cngVolume").decimalValue().compareTo(new BigDecimal("120")));
        ok(send("POST","/gas/purchase/receipt/add",Map.of("requestId",UUID.randomUUID().toString().replace("-",""),"batchId",Long.toString(empty),"qty","50","receivedAt","2026-11-30 12:00:00")));
        matchingPools(token,"20");long added=number("select receipt_id from gas_purchase_receipt where batch_id=?",empty);
        ok(send("POST","/gas/inventory/adjust",Map.of("poolId",Long.toString(pool),"receiptId",Long.toString(added),"qty","-5","reason","M5整体对账盘亏")));
        matchingPools(token,"15");
        var h5Receipt=h5(token,"/api/h5/m/batches/"+empty+"/receipts").path("rows").get(0);var adminReceipt=row(table("/gas/purchase/receipt/list",Map.of("batchId",Long.toString(empty))).path("rows"),"receiptId",Long.toString(added));
        sameNumbers(h5Receipt,adminReceipt,"qty","consumed","adjusted","remain");assertEquals(0,h5Receipt.path("remain").decimalValue().compareTo(new BigDecimal("25")));
        var trace=table("/gas/inventory/trace/list",Map.of("orderNo",f.completed)).path("rows").get(0);assertEquals(0,trace.path("pendingQty").decimalValue().compareTo(BigDecimal.ZERO));assertEquals(0,trace.path("actualQty").decimalValue().compareTo(new BigDecimal("120")));
        assertEquals(summary,h5(tokens.issue(f.worker),"/api/h5/s/shift/"+shift+"/summary"));assertEquals(foreignBefore,f.jdbc.queryForMap("select * from gas_inventory_pool where pool_id=?",foreignPool));
        exportedNumbers("/gas/purchase/batch/export","批次号",f.tag+f.station,Map.of("累计到货数量","100","累计登记付款","10","未登记付款余额（可负）","290"));
        exportedNumbers("/gas/purchase/receipt/export","批次号",f.tag+"-E",Map.of("入库数量","50","本到货已分摊","20","累计调整","-5","到货余量","25"));
        exportedNumbers("/gas/inventory/pool/export","气种","CNG",Map.of("累计入库","150","完整实际消耗","120","累计调整","-5","当前预占","10","可用量","15"));
        System.out.println("M5_CLOSEOUT: H5_ADMIN_SHIFT_EXCEL_RECONCILED_CNG_LNG_FOREIGN_UNCHANGED");
    }
    @Test void realBrowserTablesModalsEscapingAndDirectDownloads()throws Exception {
        assertNotNull(System.getenv("PLAYWRIGHT_MODULE"),"browser prerequisite required; never skip");
        f.jdbc.update("update gas_purchase_batch set batch_no=? where batch_id=?","<img src=x onerror=alert(9)>",batch);
        String managerToken=managerIdentity();
        Path output=Files.createTempDirectory("gas-m5-management-"),cwd=Path.of("..").toAbsolutePath().normalize().resolve("gas-h5");
        var child=new ProcessBuilder("node","tests/m5-management.acceptance.mjs").directory(cwd.toFile()).redirectErrorStream(true).redirectOutput(output.resolve("browser.log").toFile()).start();f.browserStopped=false;
        try {
            try(var input=child.getOutputStream()){input.write(json.writeValueAsBytes(Map.of("backend",base(),"login",f.login,"password",f.password,"token",managerToken,"station",Long.toString(f.station),"foreignStation",Long.toString(f.otherStation),"output",output.toString())));}
            assertTrue(child.waitFor(120,TimeUnit.SECONDS));assertEquals(0,child.exitValue(),"browser evidence: "+output);assertTrue(Files.exists(output.resolve("passed.json")));
            for(String name:List.of("batch","receipt","payment","pool","ledger","remind","trace"))excel(Files.readAllBytes(output.resolve(name+".xlsx")));
            System.out.println("M5_MANAGEMENT: REAL_BROWSER_PASS "+output);
        } finally {
            if(child.isAlive()){child.descendants().forEach(ProcessHandle::destroy);child.destroyForcibly();child.waitFor(10,TimeUnit.SECONDS);}f.browserStopped=!child.isAlive();assertTrue(f.browserStopped);
            if(Files.exists(output.resolve("audit-counts.json"))){var counts=json.readTree(Files.readString(output.resolve("audit-counts.json")));f.expectedAudits+=counts.path("logins").asInt();expectedOperations+=counts.path("operations").asInt();}
        }
    }
    @AfterEach void cleanup()throws Exception {
        if(f==null || f.buyer==0)return;
        assertTrue(f.browserStopped);
        long deadline=System.nanoTime()+Duration.ofSeconds(8).toNanos();
        while(number("select count(*) from sys_oper_log where oper_name=?",f.login)<expectedOperations && System.nanoTime()<deadline)Thread.sleep(20);
        assertEquals(expectedOperations,number("select count(*) from sys_oper_log where oper_name=?",f.login),"known async operation audits must finish before cleanup");
        f.jdbc.update("delete from sys_oper_log where oper_name=?",f.login);
        f.jdbc.update("delete r from gas_admin_write_request r join sys_user u on u.user_id=r.actor_id where u.user_id=? and u.login_name=?", f.user, f.login);
        f.jdbc.update("delete from gas_purchase_payment where batch_id in (select batch_id from gas_purchase_batch where buyer_id=?)",f.buyer);
        f.cleanup();
        System.out.println("M5_MANAGEMENT: OWNED_FIXTURES_AUDITS_CLEANED_ACTIVE_UNCHANGED");
    }
}
