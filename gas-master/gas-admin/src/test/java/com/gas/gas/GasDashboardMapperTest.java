package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import com.gas.gas.mapper.GasDashboardMapper;

/** Real MySQL aggregation on owned projection tables, never business-row writes or application startup. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_DASHBOARD_DB_TEST",matches="true")
class GasDashboardMapperTest {
    static final String OWNER=UUID.randomUUID().toString().replace("-","");
    static final String PREFIX="gas_dash_test_"+OWNER.substring(0,12)+"_";
    static final Map<String,String> COLUMNS=new LinkedHashMap<>();
    static final List<String> created=new ArrayList<>();
    static JdbcTemplate jdbc;static GasDashboardMapper mapper;
    static final LocalDate BEGIN=LocalDate.of(2026,12,8),END=BEGIN.plusDays(1);
    static {
        COLUMNS.put("gas_station","station_id,station_name,del_flag");
        COLUMNS.put("gas_order","order_id,station_id,status,completed_at,merchant_id,pay_amount");
        COLUMNS.put("gas_pay_txn","order_id,amount,status,paid_at,txn_id,gateway_mode_snapshot,merchant_id,currency_snapshot,merchant_no_snapshot,merchant_channel_snapshot");
        COLUMNS.put("gas_refund","order_id,amount,status,refunded_at,review_required,txn_id");
        COLUMNS.put("gas_purchase_batch","batch_id,station_id,qty");
        COLUMNS.put("gas_purchase_payment","batch_id,amount,paid_at");
        COLUMNS.put("gas_purchase_receipt","batch_id,qty");
        COLUMNS.put("gas_inventory_pool","pool_id,station_id,gas_type,total_in,adjusted,consumed,reserved,alert_threshold");
    }
    static String table(String source){assertTrue(COLUMNS.containsKey(source));return PREFIX+new ArrayList<>(COLUMNS.keySet()).indexOf(source);}
    @BeforeAll static void open() throws Exception {
        var dataSource=GasLocalTestTarget.localFixtureDataSource();
        jdbc=new JdbcTemplate(dataSource);assertEquals("ry",jdbc.queryForObject("select database()",String.class));
        assertEquals(3306,jdbc.queryForObject("select @@port",Integer.class));
        // Read actual installed column types; projection tables deliberately omit write constraints.
        for(var entry:COLUMNS.entrySet()) {
            String name=table(entry.getKey());assertTrue(name.matches("gas_dash_test_[0-9a-f]{12}_[0-7]"));
            assertEquals(0,jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=database() and table_name=?",Integer.class,name));
            List<String> definitions=new ArrayList<>();
            for(String column:entry.getValue().split(",")) {
                String type=jdbc.queryForObject("select column_type from information_schema.columns where table_schema=database() and table_name=? and column_name=?",String.class,entry.getKey(),column);
                assertNotNull(type);definitions.add("`"+column+"` "+type+" null");
            }
            jdbc.execute("create table "+name+" ("+String.join(",",definitions)+") engine=InnoDB comment='"+OWNER+"'");created.add(name);receipt("CREATED");
        }
        var configuration=new org.apache.ibatis.session.Configuration();
        configuration.setEnvironment(new Environment("owned-dashboard-fixture",new SpringManagedTransactionFactory(),dataSource));
        configuration.getTypeAliasRegistry().registerAlias(com.gas.gas.domain.GasOrder.class);
        for (String resource : List.of("GasOrderMapper.xml","GasDashboardMapper.xml")) {
            String xml;
            try(var in=GasDashboardMapperTest.class.getResourceAsStream("/mapper/gas/"+resource)){xml=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
            for(String source:COLUMNS.keySet())xml=xml.replaceAll("\\b"+source+"\\b",table(source));
            for(String source:COLUMNS.keySet())assertFalse(java.util.regex.Pattern.compile("\\b"+source+"\\b").matcher(xml).find());
            new XMLMapperBuilder(new StringReader(xml),configuration,resource,configuration.getSqlFragments()).parse();
        }
        mapper=new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration)).getMapper(GasDashboardMapper.class);
    }
    static void receipt(String state) throws Exception {
        String path=System.getenv("GAS_DASHBOARD_TEST_EVIDENCE");
        if(path!=null)Files.writeString(Path.of(path),"{\"owner\":\""+OWNER+"\",\"prefix\":\""+PREFIX+"\",\"tables\":"+created.size()+",\"status\":\""+state+"\"}");
    }
    @AfterAll static void close() throws Exception {
        for(String name:created) {
            assertEquals(OWNER,jdbc.queryForObject("select table_comment from information_schema.tables where table_schema=database() and table_name=?",String.class,name));
            jdbc.execute("drop table "+name);
            assertEquals(0,jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=database() and table_name=?",Integer.class,name));
        }
        receipt("CLEANED");
    }
    @BeforeEach void clear(){for(String name:created)jdbc.update("delete from "+name);}
    void insert(String source,Object...values) {
        String columns=COLUMNS.get(source);assertEquals(columns.split(",").length,values.length);
        jdbc.update("insert into "+table(source)+" ("+columns+") values ("+String.join(",",Collections.nCopies(values.length,"?"))+")",values);
    }
    void money(String expected,Object actual){assertEquals(0,new BigDecimal(expected).compareTo(new BigDecimal(actual.toString())));}
    @Test void independentFactsDoNotMultiplyAndRefundDoesNotEraseCompletion() {
        insert("gas_order",1,40,"REFUNDED","2026-12-08 12:00:00",7,100);insert("gas_order",2,99,"PAID",null,7,100);
        insert("gas_pay_txn",1,100,"SUCCESS","2026-12-08 00:00:00",1,"REAL",7,"CNY","M-7","CARD");insert("gas_pay_txn",1,20,"SUCCESS","2026-12-08 11:00:00",2,"REAL",7,"CNY","M-7","CARD");
        insert("gas_pay_txn",1,900,"PAYING","2026-12-08 11:00:00",3,"REAL",7,"CNY","M-7","CARD");insert("gas_pay_txn",2,500,"SUCCESS","2026-12-08 11:00:00",4,"REAL",7,"CNY","M-7","CARD");
        insert("gas_refund",1,10,"SUCCESS","2026-12-08 14:00:00",0,1);insert("gas_refund",1,5,"SUCCESS","2026-12-08 15:00:00",0,1);
        insert("gas_refund",1,800,"PROCESSING",null,0,1);
        insert("gas_pay_txn",1,9999,"SUCCESS","2026-12-08 12:00:00",90,"TEST",7,"CNY","M-7","CARD");
        insert("gas_refund",1,9999,"SUCCESS","2026-12-08 13:00:00",0,90);
        insert("gas_order",3,40,"COMPLETED","2026-12-08 12:00:00",7,9999);
        insert("gas_pay_txn",3,9999,"SUCCESS","2026-12-08 12:00:00",91,"TEST",7,"CNY","M-7","CARD");
        var result=mapper.sales(40L,BEGIN,END);money("120",result.get("received"));money("15",result.get("refunded"));assertEquals(1L,result.get("completed"));
        money("620",mapper.sales(null,BEGIN,END).get("received"));
        var trend=mapper.trend(40L,BEGIN,END);assertEquals(1,trend.size());money("120",trend.get(0).get("received"));money("15",trend.get(0).get("refunded"));
    }
    @Test void eventTimesHaveInclusiveStartExclusiveEndAndRefundOnlyDaysSurvive() {
        insert("gas_order",1,40,"PAID",null,7,100);
        insert("gas_pay_txn",1,9,"SUCCESS","2026-12-07 23:59:59",5,"REAL",7,"CNY","M-7","CARD");insert("gas_pay_txn",1,11,"SUCCESS","2026-12-09 00:00:00",6,"REAL",7,"CNY","M-7","CARD");
        insert("gas_refund",1,3,"SUCCESS","2026-12-08 00:00:00",0,5);
        money("0",mapper.sales(40L,BEGIN,END).get("received"));
        assertEquals("2026-12-08",mapper.trend(40L,BEGIN,END).get(0).get("day"));
        money("3",mapper.trend(40L,BEGIN,END).get(0).get("refunded"));assertTrue(mapper.trend(99L,BEGIN,END).isEmpty());
    }
    @Test void currentTodosIgnoreDateAndCountPartialReceiptsAndReviewRefunds() {
        insert("gas_order",1,40,"PAID",null,7,100);insert("gas_order",2,99,"PAID",null,7,100);
        insert("gas_pay_txn",1,100,"SUCCESS","2026-12-09",1,"REAL",7,"CNY","M-7","CARD");
        insert("gas_order",3,40,"PAID",null,7,100);
        insert("gas_pay_txn",3,100,"SUCCESS","2026-12-09",2,"TEST",7,"CNY","M-7","CARD");
        insert("gas_refund",1,1,"FAILED",null,1,5);insert("gas_refund",1,2,"PROCESSING",null,0,5);insert("gas_refund",2,3,"PROCESSING",null,0,5);
        var todos=mapper.orderTodos(40L);assertEquals(1L,todos.get("redeem"));assertEquals(2L,todos.get("refunds"));
        insert("gas_purchase_batch",1,40,100);insert("gas_purchase_batch",2,40,100);insert("gas_purchase_batch",3,99,100);
        insert("gas_purchase_receipt",1,60);insert("gas_purchase_receipt",1,40);insert("gas_purchase_receipt",2,20);
        assertEquals(1,mapper.pendingReceipts(40L));assertEquals(2,mapper.pendingReceipts(null));
        insert("gas_purchase_payment",2,12,"2026-12-08");insert("gas_purchase_payment",2,50,"2026-12-09");insert("gas_purchase_payment",3,90,"2026-12-08");
        money("12",mapper.purchasePaid(40L,BEGIN,END));
    }
    @Test void inventoryRetainsUnitsDebtAndThresholdAndPaginates() {
        insert("gas_station",40,"本站","0");
        insert("gas_inventory_pool",1,40,"CNG",100,5,20,10,80);
        insert("gas_inventory_pool",2,40,"LNG",0,0,5,0,null);
        for(int i=3;i<=12;i++)insert("gas_inventory_pool",i,99,"CNG",1,0,0,0,null);
        var rows=mapper.inventory(40L,0);assertEquals(2,rows.size());
        var cng=rows.stream().filter(r->"CNG".equals(r.get("gasType"))).findFirst().orElseThrow();
        money("85",cng.get("stock"));money("75",cng.get("available"));assertEquals("m³",cng.get("unit"));assertEquals(1,((Number)cng.get("low")).intValue());
        var lng=rows.stream().filter(r->"LNG".equals(r.get("gasType"))).findFirst().orElseThrow();money("-5",lng.get("available"));assertEquals("kg",lng.get("unit"));
        assertEquals(12,mapper.inventoryCount(null));assertEquals(10,mapper.inventory(null,0).size());assertEquals(2,mapper.inventory(null,10).size());
    }
    @Test void stationsDenyEmptyScopeAndDoNotLeakForeignNames() {
        insert("gas_station",40,"本站","0");insert("gas_station",99,"其他站","0");insert("gas_station",100,"删除站","2");
        assertTrue(mapper.stations(false,List.of()).isEmpty());
        assertEquals(List.of(Map.of("id","40","name","本站")),mapper.stations(false,List.of(40L)));
        assertEquals(2,mapper.stations(true,List.of()).size());
    }
}
