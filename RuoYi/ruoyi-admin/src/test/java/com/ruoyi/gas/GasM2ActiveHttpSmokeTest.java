package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import javax.sql.DataSource;
import com.fasterxml.jackson.databind.*;
import com.ruoyi.gas.domain.GasPurchaseReceipt;
import com.ruoyi.gas.h5.*;
import com.ruoyi.gas.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicit post-cutover acceptance, not an inactive-baseline test. Real gate, no spy, no activation writer.
 * Only generated fixture IDs are cleaned. Does not exercise any real payment channel. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M2_ACTIVE_HTTP_SMOKE",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "server.address=127.0.0.1","spring.quartz.auto-startup=false","spring.quartz.job-store-type=memory",
    "spring.datasource.druid.master.url=jdbc:mysql://127.0.0.1:3306/ry?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
    "spring.datasource.druid.slave.enabled=false","gas.h5.mock-mode=true","ruoyi.addressEnabled=false"})
class GasM2ActiveHttpSmokeTest
{
    @LocalServerPort int port;
    @Autowired DataSource datasource;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired InventoryAccountingGate gate;
    @Autowired IInventoryService inventory;
    @Autowired H5TokenService tokens;
    private final ObjectMapper json=new ObjectMapper();
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private Long buyer,station,dept,member,gun,batch;
    private String initialManifest;

    @BeforeEach void requireRealActiveLocalTarget() throws Exception
    {
        try(var c=datasource.getConnection()) {
            URI uri=URI.create(c.getMetaData().getURL().substring(5));
            assertEquals("127.0.0.1",uri.getHost());assertEquals(3306,uri.getPort());assertEquals("/ry",uri.getPath());assertEquals("ry",c.getCatalog());
        }
        assertFalse(org.mockito.Mockito.mockingDetails(gate).isMock());gate.requireActive();
        initialManifest=jdbc.queryForObject("select manifest_sha256 from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2' and target_version=2 and stage='ACTIVE'",String.class);
        assertNotNull(initialManifest);
    }

    @Test void actualActiveGateAndAuthenticatedHttpEnforceAvailabilityWithoutReserving() throws Exception
    {
        String tag="M2ACTIVE-"+UUID.randomUUID().toString().substring(0,12);
        tx.executeWithoutResult(status->{
            jdbc.update("insert into gas_buyer(buyer_name,status) values(?,'0')",tag);buyer=id();
            jdbc.update("insert into sys_dept(parent_id,ancestors,dept_name,status,del_flag) values(100,'0,100',?,'0','0')",tag);dept=id();
            jdbc.update("insert into gas_station(buyer_id,dept_id,station_code,station_name,qr_token,status) values(?,?,?,?,?,'0')",buyer,dept,tag,tag,tag);station=id();
            jdbc.update("insert into gas_gun(station_id,gun_no,gas_type,status) values(?,1,'CNG','0')",station);gun=id();
            jdbc.update("insert into gas_gun_price(gun_id,price,effective_from) values(?,3.5,date_sub(sysdate(),interval 1 minute))",gun);
            jdbc.update("insert into gas_buyer_merchant(buyer_id,channel,merchant_no,status) values(?,'LAKALA',?,'0')",buyer,tag);
            jdbc.update("insert into gas_member(openid,phone,phone_bound_at,status) values(?,?,sysdate(),'0')",tag,"139"+String.format("%08d",station));member=id();
            jdbc.update("insert into gas_purchase_batch(batch_no,buyer_id,station_id,gas_type,purchase_date,qty,unit_price,amount) values(?,?,?,'CNG',curdate(),20,3,60)",tag,buyer,station);batch=id();
            GasPurchaseReceipt receipt=new GasPurchaseReceipt();receipt.setBatchId(batch);receipt.setQty(new BigDecimal("10"));receipt.setReceivedAt(new Date());receipt.setCreateBy("m2-active-smoke");
            inventory.receive(receipt); // actual ACTIVE gate, actual IN and pool
        });
        String token=tokens.issue(H5User.member(tag,member,true)); // real signer/interceptor, not an OAuth-channel test
        assertNotEquals(0,post(null,"35.00",tag+"-unauth").path("code").asInt());
        JsonNode first=post(token,"35.00",tag+"-first");assertEquals(0,first.path("code").asInt());
        assertEquals(0,new BigDecimal("10").compareTo(first.path("data").path("estVolume").decimalValue()));
        JsonNode replay=post(token,"35.00",tag+"-first");assertEquals(0,replay.path("code").asInt());
        assertEquals(first.path("data").path("orderNo"),replay.path("data").path("orderNo"));
        assertEquals(0,post(token,"35.00",tag+"-second").path("code").asInt(),"creation checks but does not reserve");
        assertNotEquals(0,post(token,"35.04",tag+"-short").path("code").asInt());
        assertNotEquals(0,post(token,"0.01",tag+"-zero").path("code").asInt());
        assertEquals(2,jdbc.queryForObject("select count(*) from gas_order where buyer_id=? and status='WAIT_PAY'",Integer.class,buyer));
        assertEquals(0,jdbc.queryForObject("select count(*) from gas_inventory_reservation where pool_id in (select pool_id from gas_inventory_pool where station_id=?)",Integer.class,station));
        assertEquals(0,jdbc.queryForObject("select reserved from gas_inventory_pool where station_id=?",BigDecimal.class,station).signum());
        gate.requireActive();
    }

    private JsonNode post(String token,String amount,String requestId) throws Exception
    {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/h5/c/order"))
                .timeout(Duration.ofSeconds(15)).header("Content-Type","application/json")
                .header("Accept","application/json").header("X-Requested-With","XMLHttpRequest")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("gunId",gun,"orderAmount",amount,"requestId",requestId))));
        if(token!=null)request.header("Authorization","Bearer "+token);
        var response=client.send(request.build(),HttpResponse.BodyHandlers.ofString());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").contains("application/json"),
                "expected API JSON, HTTP status="+response.statusCode());
        return json.readTree(response.body());
    }
    private long id(){return jdbc.queryForObject("select last_insert_id()",Long.class);}

    @AfterEach void cleanupOwnedFixture()
    {
        if(buyer==null)return;
        tx.executeWithoutResult(status->{
            for(Long order:jdbc.queryForList("select order_id from gas_order where buyer_id=?",Long.class,buyer)) {
                for(String table:List.of("gas_inventory_allocation","gas_inventory_consumption","gas_inventory_reservation","gas_inventory_reserve_task","gas_order_log","gas_pay_txn"))jdbc.update("delete from "+table+" where order_id=?",order);
                jdbc.update("delete from gas_order where order_id=?",order);
            }
            jdbc.update("delete from gas_inventory_ledger where pool_id in (select pool_id from gas_inventory_pool where station_id=?)",station);
            jdbc.update("delete from gas_remind where buyer_id=?",buyer);
            jdbc.update("delete from gas_purchase_receipt where batch_id=?",batch);
            jdbc.update("delete from gas_purchase_batch where batch_id=?",batch);
            jdbc.update("delete from gas_inventory_pool where station_id=?",station);
            jdbc.update("delete from gas_gun_price where gun_id=?",gun);jdbc.update("delete from gas_gun where gun_id=?",gun);
            jdbc.update("delete from gas_buyer_merchant where buyer_id=?",buyer);
            jdbc.update("delete from gas_station where station_id=?",station);jdbc.update("delete from sys_dept where dept_id=?",dept);
            jdbc.update("delete from gas_member where member_id=?",member);jdbc.update("delete from gas_buyer where buyer_id=?",buyer);
        });
        assertEquals(0,jdbc.queryForObject("select count(*) from gas_order where buyer_id=?",Integer.class,buyer));
        assertEquals(0,jdbc.queryForObject("select count(*) from gas_inventory_pool where station_id=?",Integer.class,station));
        assertEquals(initialManifest,jdbc.queryForObject("select manifest_sha256 from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2' and stage='ACTIVE'",String.class));
    }
}
