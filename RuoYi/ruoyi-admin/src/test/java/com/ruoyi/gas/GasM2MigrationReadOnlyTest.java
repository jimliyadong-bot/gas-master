package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import com.ruoyi.gas.migration.GasInventoryMigrationExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** No real backfill/marker/activation. Synthetic histories are SELECT-only CTEs, not fixtures. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_DB_TESTS",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={
    "spring.quartz.auto-startup=false","spring.quartz.job-store-type=memory",
    "spring.datasource.druid.slave.enabled=false","ruoyi.addressEnabled=false"})
class GasM2MigrationReadOnlyTest
{
    @Autowired DataSource datasource;
    @DynamicPropertySource static void fixedTarget(DynamicPropertyRegistry r) {
        GasLocalTestTarget.register(r);
        r.add("spring.datasource.druid.initialSize",()->0); r.add("spring.datasource.druid.minIdle",()->0); r.add("spring.datasource.druid.maxActive",()->1);
    }
    @Test void realSchemaAndManifestAreReadOnlyAndRepeatable() throws Exception
    {
        var tool=GasLocalTestTarget.readOnlyMigrationTool(datasource);
        var before=tool.inspect(); var after=tool.inspect();
        assertNull(before.stage(),"this test must not be pointed at a migrated database");
        assertEquals(before,after); assertEquals(13,before.counts().size()); assertTrue(before.counts().containsKey("sys_user"));
        Path output=Files.createTempDirectory("gas-m2-migration-inspect-");
        Files.writeString(output.resolve("report.json"),new com.fasterxml.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(before));
        System.out.println("M2 read-only manifest evidence: "+output);
    }

    @Test void syntheticLegacyHistoriesMapWithoutDebitOrInventedConsumption() throws Exception
    {
        try(Connection c=checkedConnection()) {
            assertEquals(3,count(c,history()+" select * from gas_inventory_consumption"));
            assertEquals(3,count(c,history()+" select * from gas_inventory_allocation"));
            assertEquals(7,count(c,history()+" select * from gas_inventory_reservation"));
            assertEquals(9,count(c,history()+" select * from gas_inventory_reserve_task"));
            for(String query:GasInventoryMigrationExecutor.verificationQueries()) assertEquals(0,count(c,history()+query),query);
            try(Statement s=c.createStatement();ResultSet r=s.executeQuery(history()+" select r.order_id,r.reserved_qty,r.ended_qty,r.end_kind,c.actual_qty,c.pending_qty,c.total_ledger_id from gas_inventory_reservation r join gas_inventory_consumption c on c.order_id=r.order_id order by r.order_id")) {
                for(int actual:List.of(20,30,40)) {
                    assertTrue(r.next()); assertEquals(30,r.getInt(2)); assertEquals(30,r.getInt(3)); assertEquals("LEGACY_CONSUME",r.getString(4));
                    assertEquals(actual,r.getInt(5)); assertEquals(0,r.getInt(6)); assertNull(r.getObject(7));
                }
                assertFalse(r.next());
            }
            try(Statement s=c.createStatement();ResultSet r=s.executeQuery(history()+" select order_id,task_status from gas_inventory_reserve_task where order_id>=8 order by order_id")) {
                for(String state:List.of("PENDING","PAUSED","CANCELLED")) {assertTrue(r.next());assertEquals(state,r.getString(2));}
                assertFalse(r.next()); // CLOSED late payments have no task
            }
            c.rollback();
        }
    }

    @Test void verificationDetectsCorruptImportedActualAndEndTime() throws Exception
    {
        try(Connection c=checkedConnection()) {
            String badActual=history().replace("1,o.actual_volume,0,null","1,o.actual_volume+1,0,null");
            assertEquals(3,count(c,badActual+GasInventoryMigrationExecutor.verificationQueries().get(0)));
            String badEnd=history().replace("then o.completed_at when o.status in ('CLOSED','REFUNDED')","then timestamp '2026-01-02 00:00:00' when o.status in ('CLOSED','REFUNDED')");
            assertEquals(3,count(c,badEnd+GasInventoryMigrationExecutor.verificationQueries().get(2)));
            c.rollback();
        }
    }

    @Test void successPaymentsInUnpaidStatesBlockButClosedLatePaymentIsAllowed() throws Exception
    {
        try(Connection c=checkedConnection()) {
            String query=GasInventoryMigrationExecutor.additionalPreflightQueries().get(0);
            for(String state:List.of("WAIT_PAY","WAIT_CONFIRM","REJECTED","UNKNOWN")) {
                String cte="with gas_order as (select 1 order_id,'"+state+"' status),gas_pay_txn as (select 10 txn_id,1 order_id,'SUCCESS' status) ";
                assertEquals(1,count(c,cte+query),state);
            }
            assertEquals(0,count(c,"with gas_order as (select 1 order_id,'CLOSED' status),gas_pay_txn as (select 10 txn_id,1 order_id,'SUCCESS' status) "+query));
            c.rollback();
        }
    }

    @Test void orphanBuyerAndCompletedStaffAreRejected() throws Exception
    {
        try(Connection c=checkedConnection()) {
            List<String> refs=new ArrayList<>();
            for(String table:List.of("gas_station","gas_inventory_pool","gas_order","gas_buyer_merchant","gas_purchase_batch","gas_purchase_receipt")) refs.add(table+" as (select 99 buyer_id)");
            refs.add("gas_buyer as (select 1 buyer_id)");
            String buyer="with "+String.join(",",refs)+" "+GasInventoryMigrationExecutor.additionalPreflightQueries().get(3);
            assertEquals(1,count(c,buyer)); assertEquals(0,count(c,buyer.replace("select 99 buyer_id","select 1 buyer_id")));
            String staff="with gas_order as (select 1 order_id,'COMPLETED' status,999 redeem_staff_id),sys_user as (select 1 user_id) "+GasInventoryMigrationExecutor.additionalPreflightQueries().get(4);
            assertEquals(1,count(c,staff));assertEquals(0,count(c,staff.replace("999 redeem_staff_id","1 redeem_staff_id")));
            c.rollback();
        }
    }

    @Test void sameTaskCountCannotHideMissingPaidOrderAndExtraClosedOrder() throws Exception
    {
        try(Connection c=checkedConnection()) {
            String corrupt=history().replace("select mapped_task.*,cast(null as char(64))",
                "select if(order_id=8,11,order_id) order_id,pool_id,if(order_id=8,5011,pay_txn_id) pay_txn_id,expected_qty,if(order_id=8,'CANCELLED',task_status) task_status,failure_count,if(order_id=8,null,next_retry_at) next_retry_at,if(order_id=8,sysdate(6),completed_at) completed_at,create_time,update_time,cast(null as char(64))");
            assertEquals(9,count(c,corrupt+"select * from gas_inventory_reserve_task"));
            String correct=GasInventoryMigrationExecutor.verificationQueries().get(5);
            String oldFaultModel=correct.replace("or o.status not in ('PAID','COMPLETED','REFUNDING','REFUNDED') ","");
            assertEquals(0,count(c,corrupt+oldFaultModel),"old count/value checks accept the wrong set");
            assertEquals(1,count(c,corrupt+correct),"reject extra CLOSED task");
            assertEquals(1,count(c,corrupt+GasInventoryMigrationExecutor.verificationQueries().get(6)),"detect missing PAID task");
            c.rollback();
        }
    }

    private Connection checkedConnection() throws Exception {
        Connection c=datasource.getConnection();
        try {
            var u=java.net.URI.create(c.getMetaData().getURL().substring(5));
            assertEquals("127.0.0.1",u.getHost());assertEquals(3306,u.getPort());GasLocalTestTarget.assertExpected(c);
            c.setReadOnly(true);c.setAutoCommit(false);return c;
        } catch(Throwable t) {c.close();throw t;}
    }
    private static long count(Connection c,String sql) throws Exception {try(Statement s=c.createStatement()) {s.setQueryTimeout(30);try(ResultSet r=s.executeQuery(sql)) {long n=0;while(r.next())n++;return n;}}}
    private static String history()
    {
        String[] states={"COMPLETED","COMPLETED","COMPLETED","PAID","REFUNDING","REFUNDED","CLOSED","PAID","REFUNDING","REFUNDED","CLOSED"};
        List<String> orders=new ArrayList<>(),payments=new ArrayList<>(),ledger=new ArrayList<>();
        for(int i=1;i<=states.length;i++) {
            orders.add("select "+i+",'"+states[i-1]+"',30,"+(i<=3?(i*10+10):"null")+","+(i<=3?"timestamp '2026-01-01 00:00:00'":"null")+",1,105,11,'CNG',111");
            payments.add("select "+(5000+i)+","+i+",1,105,'SUCCESS'");
            if(i<=7) ledger.add(event(1000+i,i,"RESERVE",30,0));
            if(i<=3) ledger.add(event(2000+i,i,"CONSUME",i*10+10,41));
            if(i==1 || i==6 || i==7) ledger.add(event(3000+i,i,"RELEASE",i==1?10:30,0));
        }
        List<String> definitions=new ArrayList<>(List.of(
            "gas_order(order_id,status,est_volume,actual_volume,completed_at,merchant_id,pay_amount,station_id,gas_type,buyer_id) as ("+String.join(" union all ",orders)+")",
            "gas_pay_txn(txn_id,order_id,merchant_id,amount,status) as ("+String.join(" union all ",payments)+")",
            "gas_inventory_ledger(ledger_id,order_id,pool_id,receipt_id,biz_type,qty,operator,create_time) as ("+String.join(" union all ",ledger)+")",
            "gas_inventory_pool as (select 1 pool_id,11 station_id,111 buyer_id,'CNG' gas_type,1000 total_in,60 reserved,90 consumed,0 adjusted)",
            "gas_purchase_receipt as (select 41 receipt_id,11 station_id,'CNG' gas_type,1000 qty,90 consumed,0 adjusted)"));
        List<String> mappings=GasInventoryMigrationExecutor.mappingStatements();
        String[] names={"gas_inventory_consumption","mapped_allocation","gas_inventory_reservation","mapped_task"};
        for(int i=0;i<4;i++) {
            String sql=mappings.get(i); String columns=sql.substring(sql.indexOf('('),sql.indexOf(')')+1);
            definitions.add(names[i]+columns+" as ("+sql.substring(sql.indexOf("select "))+")");
            if(i==1) definitions.add("gas_inventory_allocation as (select source_ledger_id allocation_id,mapped_allocation.* from mapped_allocation)");
            if(i==3) definitions.add("gas_inventory_reserve_task as (select mapped_task.*,cast(null as char(64)) last_error_code,cast(null as datetime) last_attempt_at from mapped_task)");
        }
        return "with "+String.join(",\n",definitions)+" ";
    }
    private static String event(int id,int order,String type,int qty,int receipt) {return "select "+id+","+order+",1,"+receipt+",'"+type+"',"+qty+",'m2-synthetic',timestamp '2026-01-01 00:00:00'";}
}
