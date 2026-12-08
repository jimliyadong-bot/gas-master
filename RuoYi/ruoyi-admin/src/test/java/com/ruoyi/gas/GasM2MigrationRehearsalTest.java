package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import com.alibaba.druid.pool.DruidDataSource;
import com.ruoyi.gas.migration.GasInventoryMigrationExecutor;
import com.ruoyi.gas.migration.GasInventoryMigrationExecutor.Approval;
import com.ruoyi.gas.migration.GasInventoryMigrationExecutor.Report;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Authorized isolated local rehearsal. Only generated, ownership-token-checked schemas are dropped.
 * ry contributes SHOW CREATE metadata and a read-only accounting manifest, never customer/auth data.
 */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M2_REHEARSAL",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={
    "spring.quartz.auto-startup=false","spring.quartz.job-store-type=memory",
    "spring.datasource.druid.slave.enabled=false","ruoyi.addressEnabled=false"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GasM2MigrationRehearsalTest
{
    @Autowired @Qualifier("masterDataSource") DruidDataSource master;
    private static final Path SQL=Path.of("..","sql");
    private static final List<String> OLD=List.of("sys_user","gas_buyer","gas_gun","gas_member","gas_buyer_merchant","gas_station","gas_purchase_batch","gas_purchase_receipt","gas_inventory_pool","gas_inventory_ledger","gas_order","gas_pay_txn","gas_order_log");
    private static final List<String> NEW=List.of("gas_inventory_consumption","gas_inventory_allocation","gas_inventory_reservation","gas_inventory_reserve_task","gas_inventory_accounting_migration");
    private final Map<String,String> definitions=new LinkedHashMap<>();
    private Report original;
    private Path evidence;

    @DynamicPropertySource static void local(DynamicPropertyRegistry r) {
        r.add("spring.datasource.druid.master.url",()->url("ry"));
        r.add("spring.datasource.druid.initialSize",()->0);r.add("spring.datasource.druid.minIdle",()->0);r.add("spring.datasource.druid.maxActive",()->1);
    }
    @BeforeAll void readOriginalSchemaOnly() throws Exception {
        assertNull(System.getenv("GAS_ALLOW_M2_BACKFILL"));assertNull(System.getenv("GAS_ALLOW_M2_ACTIVATE"));
        assertEquals(0,master.getInitialSize());assertEquals(0,master.getMinIdle());assertEquals(1,master.getMaxActive());
        evidence=Files.createTempDirectory("gas-m2-rehearsal-");System.out.println("M2 isolated rehearsal evidence: "+evidence);
        original=new GasInventoryMigrationExecutor(master,SQL).inspect();
        try(Connection c=master.getConnection()) {
            checkTarget(c,"ry");
            for(String table:OLD) {
                String ddl=string(c,"show create table "+table,2);
                assertFalse(ddl.toLowerCase(Locale.ROOT).contains(" references "),"unexpected FK needs a separately scoped schema copy");
                definitions.put(table,ddl);
            }
        }
        Files.writeString(evidence.resolve("original-before.json"),json(original));
    }
    @AfterAll void originalAccountingIsUntouched() throws Exception {
        if(original!=null) {
            Report after=new GasInventoryMigrationExecutor(master,SQL).inspect();
            Files.writeString(evidence.resolve("original-after.json"),json(after));
            assertEquals(original,after,"ry accounting/reference rows, source schema, watermark and migration stage must stay unchanged");
        }
    }

    /** Narrow operator backup: refuses any accounting/business row except identity-only references.
     * Identity tables are NOT backed up for replacement: only IDs, with disabled synthetic restore placeholders.
     * The complete backup applies to the five migration write targets, all required empty here. */
    @Test
    @EnabledIfEnvironmentVariable(named="GAS_ALLOW_M2_EMPTY_BACKUP",matches="true")
    void backupActualEmptyAccountingAndVerifyRestore() throws Exception {
        try(Sandbox s=new Sandbox("actual-empty-backup")) {
            StringBuilder backup=new StringBuilder("-- Restore into a NEW private database ONLY. Empty accounting backup; identity IDs with synthetic disabled placeholders, NOT an identity/authentication backup.\n");
            try(Connection c=master.getConnection()) {
                checkTarget(c,"ry");c.setReadOnly(true);c.setAutoCommit(false);
                String charset=string(c,"select default_character_set_name from information_schema.schemata where schema_name=database()",1);
                String collation=string(c,"select default_collation_name from information_schema.schemata where schema_name=database()",1);
                assertEquals("utf8mb4",charset);assertTrue(collation.matches("utf8mb4_[a-zA-Z0-9_]+"));
                // SHOW CREATE rendering depends on database defaults, even when table COLLATE is explicit.
                // This archive is executed only after checking the newly-owned private target below.
                backup.append("alter database character set utf8mb4 collate ").append(collation).append(";\n");
                for(String table:allTables()) {
                    if(!List.of("sys_user","gas_member").contains(table))assertEquals(0,scalar(c,"select count(*) from "+table),
                            "nonempty business/target table requires a separately verified data backup; never serialize unknown data here");
                    String definition=string(c,"show create table "+table,2);
                    if("sys_user".equals(table)) {
                        assertTrue(definition.contains("DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci"),"unreviewed identity schema collation");
                        // Inherit the identical table collation: replaying explicit column COLLATE makes
                        // MySQL add CHARACTER SET to SHOW CREATE. Exact post-restore sourceSha remains required.
                        definition=definition.replaceAll("(?m)^(  `[^`]+` (?:var)?char\\(\\d+\\)) COLLATE utf8mb4_general_ci", "$1");
                    }
                    backup.append(definition).append(";\n");
                }
                try(Statement statement=c.createStatement();ResultSet rows=statement.executeQuery("select user_id from sys_user order by user_id")) {
                    while(rows.next()) {
                        long id=rows.getLong(1);
                        backup.append("insert into sys_user(user_id,login_name,user_name,status) values(").append(id)
                                .append(",'m2-ref-").append(id).append("','reference-only','1');\n");
                    }
                }
                try(Statement statement=c.createStatement();ResultSet rows=statement.executeQuery("select member_id from gas_member order by member_id")) {
                    while(rows.next()) {
                        long id=rows.getLong(1);
                        backup.append("insert into gas_member(member_id,openid,status) values(").append(id)
                                .append(",'M2-REFERENCE-ONLY-").append(id).append("','1');\n");
                    }
                }
                c.rollback();
            }
            Path archive=s.dir.resolve("actual-empty-accounting-backup.sql");Files.writeString(archive,backup,StandardCharsets.UTF_8);
            String restoredName=s.createOwned();DruidDataSource restoredPool=s.pool(restoredName);
            try(Connection c=restoredPool.getConnection()) {
                checkTarget(c,restoredName);
                assertEquals(s.owned.get(restoredName),string(c,"select owner_token from _m2_rehearsal_owner",1));
                for(String sql:GasInventoryMigrationExecutor.statements(Files.readString(archive)))executeSql(c,sql);
            }
            Report restored=GasInventoryMigrationExecutor.forRehearsal(restoredPool,SQL,restoredName).inspect();
            Files.writeString(s.dir.resolve("restored-before-comparison.json"),json(restored));
            StringBuilder differences=new StringBuilder();
            try(Connection source=master.getConnection();Connection target=restoredPool.getConnection()) {
                for(String table:allTables()) {
                    String before=string(source,"show create table "+table,2),after=string(target,"show create table "+table,2);
                    if(!before.equals(after)) {
                        differences.append(table).append("\n");
                        Files.writeString(s.dir.resolve(table+"-source-schema.sql"),before);
                        Files.writeString(s.dir.resolve(table+"-restored-schema.sql"),after);
                    }
                }
            }
            Files.writeString(s.dir.resolve("schema-differences.txt"),differences);
            assertEquals(original.sourceSha256(),restored.sourceSha256(),"actual original source must match restored source, not a synthetic seed");
            assertNull(restored.stage());
            Files.writeString(s.dir.resolve("restored.json"),json(restored));
            Files.writeString(s.dir.resolve("backup.sha256"),sha(Files.readAllBytes(archive))+"\n");
            Files.writeString(s.dir.resolve("approval-reference.json"),json(Map.of(
                    "manifestSha256",original.manifestSha256(),"backupFile",archive.toString(),
                    "backupSha256",sha(Files.readAllBytes(archive)),
                    "restoreAttestation","ACTUAL_EMPTY_SOURCE_RESTORED:"+original.sourceSha256())));
            s.record("PASS: actual empty accounting sources restored and compared; no ry writes; not a general data/authentication backup");
        }
    }

    @Test void migrateActivateAndRecoverUsingRealGateAndMappers() throws Exception {
        try(Sandbox s=sandbox("lifecycle")) {
            Report migrated=s.tool.backfill(s.approval);
            assertEquals("VERIFIED",migrated.stage());assertEquals("VERIFIED",s.stage());
            assertEquals(s.initial.sourceSha256(),s.tool.inspect().sourceSha256());
            assertEquals(3,s.scalar("select count(*) from gas_inventory_consumption"));
            assertEquals(3,s.scalar("select count(*) from gas_inventory_allocation"));
            assertEquals(7,s.scalar("select count(*) from gas_inventory_reservation"));
            assertEquals(9,s.scalar("select count(*) from gas_inventory_reserve_task"));
            assertEquals(90,s.scalar("select consumed from gas_inventory_pool where pool_id=1"));
            assertEquals(60,s.scalar("select reserved from gas_inventory_pool where pool_id=1"));
            String mapped=s.projectionFingerprint();
            assertEquals("VERIFIED",s.tool.backfill(s.approval).stage());
            assertEquals(mapped,s.projectionFingerprint(),"VERIFIED re-run is strictly read-only");

            var factoryBean=new org.mybatis.spring.SqlSessionFactoryBean();factoryBean.setDataSource(s.ds);
            factoryBean.setTypeAliasesPackage("com.ruoyi.gas.domain");
            var resources=new ArrayList<org.springframework.core.io.Resource>();
            for(String mapper:List.of("GasOrderMapper","GasInventoryPoolMapper","GasInventoryLedgerMapper","GasPurchaseReceiptMapper")) resources.add(new org.springframework.core.io.ClassPathResource("mapper/gas/"+mapper+".xml"));
            factoryBean.setMapperLocations(resources.toArray(org.springframework.core.io.Resource[]::new));
            var factory=factoryBean.getObject();
            factory.getConfiguration().addMapper(com.ruoyi.gas.mapper.GasInventoryAccountingMapper.class);
            var session=new org.mybatis.spring.SqlSessionTemplate(factory);
            var accounting=session.getMapper(com.ruoyi.gas.mapper.GasInventoryAccountingMapper.class);
            var gate=new com.ruoyi.gas.service.InventoryAccountingGate(accounting);
            var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(s.ds);
            var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
            tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            assertThrows(com.ruoyi.common.exception.ServiceException.class,()->tx.executeWithoutResult(status->gate.requireActive()));
            s.tool.activate(s.approval);assertEquals("ACTIVE",s.stage());
            tx.executeWithoutResult(status->gate.requireActive()); // actual ACTIVE record, not a spy
            var orders=session.getMapper(com.ruoyi.gas.mapper.GasOrderMapper.class);
            var pools=session.getMapper(com.ruoyi.gas.mapper.GasInventoryPoolMapper.class);
            var ledgers=session.getMapper(com.ruoyi.gas.mapper.GasInventoryLedgerMapper.class);
            var receipts=session.getMapper(com.ruoyi.gas.mapper.GasPurchaseReceiptMapper.class);
            var facts=new com.ruoyi.gas.service.InventoryAccountingFacts(accounting,orders);
            var recovery=new com.ruoyi.gas.service.impl.InventoryReservationV2Service(gate,accounting,orders,pools,ledgers,manager,facts);
            assertEquals(List.of(8L),accounting.dueTasks(100));
            assertEquals(1,recovery.recoverDue(100));assertTrue(recovery.tryRecover(8L));assertEquals(0,recovery.recoverDue(100));
            assertEquals(1,s.scalar("select count(*) from gas_inventory_ledger where order_id=8 and biz_type='RESERVE'"));
            assertEquals(90,s.scalar("select reserved from gas_inventory_pool where pool_id=1"));
            // Old ACTIVE V1 reservation -> actual V2 consumption, with the caller completing the order in the same transaction.
            var kernel=new com.ruoyi.gas.service.impl.InventoryAccountingV2Service(gate,accounting,pools,receipts,ledgers,orders,facts);
            tx.executeWithoutResult(status->{
                kernel.consume(4L,new BigDecimal("40"),"m2-rehearsal");
                new org.springframework.jdbc.core.JdbcTemplate(s.ds).update("update gas_order set status='COMPLETED',actual_volume=40,redeem_staff_id=99,completed_at=sysdate() where order_id=4");
            });
            assertEquals(130,s.scalar("select consumed from gas_inventory_pool where pool_id=1"));
            assertEquals(60,s.scalar("select reserved from gas_inventory_pool where pool_id=1"));
            assertEquals(90,s.scalar("select sum(qty) from gas_inventory_ledger where biz_type='CONSUME'"));
            assertEquals(40,s.scalar("select sum(qty) from gas_inventory_ledger where biz_type='CONSUME_TOTAL'"));
            assertEquals(1,s.scalar("select accounting_version from gas_inventory_reservation where order_id=4"));
            assertEquals(2,s.scalar("select accounting_version from gas_inventory_consumption where order_id=4"));
            assertThrows(IllegalStateException.class,()->s.tool.backfill(s.approval));
            s.record("PASS: PREPARED/VERIFIED/ACTIVE; repeat map; real gate; due recovery; V1 reservation to V2 consumption");
        }
    }

    @Test void failureAfterRealConsumptionInsertRollsBackAndPreparedResumes() throws Exception {
        try(Sandbox s=sandbox("rollback-resume")) {
            AtomicBoolean injected=new AtomicBoolean();
            DataSource failing=new AbstractDataSource() {
                @Override public Connection getConnection() throws SQLException {
                    Connection real=s.ds.getConnection();
                    return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
                        Object result=invoke(real,method,args);
                        if(method.getName().equals("createStatement") && result instanceof Statement stmt) {
                            return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{Statement.class},(p,m,a)->{
                                if(m.getName().equals("execute") && a!=null && a[0] instanceof String sql && sql.startsWith("insert into gas_inventory_allocation") && injected.compareAndSet(false,true)) {
                                    assertEquals(3,scalar(real,"select count(*) from gas_inventory_consumption"));
                                    throw new SQLException("M2_REHEARSAL_AFTER_REAL_INSERT","45000");
                                }
                                return invoke(stmt,m,a);
                            });
                        }
                        return result;
                    });
                }
                @Override public Connection getConnection(String u,String p) {throw new UnsupportedOperationException();}
            };
            var broken=GasInventoryMigrationExecutor.forRehearsal(failing,SQL,s.name);
            assertThrows(SQLException.class,()->broken.backfill(s.approval));assertTrue(injected.get());
            assertEquals("PREPARED",s.stage());
            for(String table:NEW.subList(0,4)) assertEquals(0,s.scalar("select count(*) from "+table));
            assertEquals(s.initial.sourceSha256(),s.tool.inspect().sourceSha256());
            assertEquals("VERIFIED",s.tool.backfill(s.approval).stage());
            s.record("PASS: real partial INSERT rolled back, PREPARED retained, resume VERIFIED");
        }
    }

    @Test void preparedSourceDriftAndUnknownPartialTargetsBlockRetry() throws Exception {
        try(Sandbox s=sandbox("prepared-protection")) {
            // Explicit isolated PREPARED fixture: same columns/manifest as the real first phase.
            s.execute("insert into gas_inventory_accounting_migration values('M2_ACCOUNTING_V2',2,'PREPARED',3007,'"+s.initial.manifestSha256()+"','m2-rehearsal',sysdate(6),null,null)");
            s.execute("update gas_purchase_batch set qty=1001 where batch_id=1");
            assertThrows(IllegalStateException.class,()->s.tool.backfill(s.approval));assertEquals("PREPARED",s.stage());
            s.execute("update gas_purchase_batch set qty=1000 where batch_id=1");
            s.execute(GasInventoryMigrationExecutor.mappingStatements().get(0));
            assertThrows(IllegalStateException.class,()->s.tool.backfill(s.approval));
            assertEquals(3,s.scalar("select count(*) from gas_inventory_consumption"));assertEquals("PREPARED",s.stage());
            s.record("PASS: PREPARED source drift and unknown partial rows rejected without clearing them");
        }
    }

    @Test void activationRejectsSourceDriftAndEqualCountWrongTaskSet() throws Exception {
        try(Sandbox s=sandbox("activation-drift")) {
            s.tool.backfill(s.approval);
            s.execute("update gas_purchase_batch set qty=1001 where batch_id=1");
            assertThrows(IllegalStateException.class,()->s.tool.activate(s.approval));assertEquals("VERIFIED",s.stage());
            s.execute("update gas_purchase_batch set qty=1000 where batch_id=1");
            Timestamp next;
            try(Connection c=s.connection();Statement st=c.createStatement();ResultSet r=st.executeQuery("select next_retry_at from gas_inventory_reserve_task where order_id=8")) {assertTrue(r.next());next=r.getTimestamp(1);}
            s.execute("update gas_inventory_reserve_task set order_id=11,pay_txn_id=5011,task_status='CANCELLED',next_retry_at=null,completed_at=sysdate(6) where order_id=8");
            assertEquals(9,s.scalar("select count(*) from gas_inventory_reserve_task"));
            assertThrows(IllegalStateException.class,()->s.tool.activate(s.approval));assertEquals("VERIFIED",s.stage());
            try(Connection c=s.connection();PreparedStatement st=c.prepareStatement("update gas_inventory_reserve_task set order_id=8,pay_txn_id=5008,task_status='PENDING',next_retry_at=?,completed_at=null where order_id=11")) {st.setTimestamp(1,next);assertEquals(1,st.executeUpdate());}
            s.tool.activate(s.approval);assertEquals("ACTIVE",s.stage());
            s.record("PASS: source drift and equal-count task substitution both block ACTIVE; restored fixture passes");
        }
    }

    @Test void realDdlDriftAndChecksAreEnforcedBeforeMigration() throws Exception {
        try(Sandbox s=sandbox("ddl-checks")) {
            s.execute("alter table gas_inventory_reserve_task alter column failure_count drop default");
            assertThrows(IllegalStateException.class,()->s.tool.backfill(s.approval));assertNull(s.stage());
            s.execute("alter table gas_inventory_reserve_task alter column failure_count set default 0");
            s.execute("alter table gas_inventory_allocation modify allocation_id bigint not null");
            assertThrows(IllegalStateException.class,()->s.tool.inspect());
            s.execute("alter table gas_inventory_allocation modify allocation_id bigint not null auto_increment");
            s.execute("alter table gas_inventory_reserve_task drop index idx_m2_task_due");
            assertThrows(IllegalStateException.class,()->s.tool.inspect());
            s.execute("alter table gas_inventory_reserve_task add index idx_m2_task_due(task_status,next_retry_at,order_id)");
            Report afterDdl=s.tool.inspect(); // schema contract restored; raw SHOW CREATE may still change
            Files.writeString(s.dir.resolve("after-ddl-schema.sql"),s.schemaSql());
            if(!s.initial.sourceSha256().equals(afterDdl.sourceSha256())) {
                assertThrows(IllegalStateException.class,()->s.tool.backfill(s.approval),"do not waive conservative schema fingerprint drift");
            }
            s.refreshBackup(); // new manifest and actual restore verification, not a hash bypass
            assertThrows(SQLException.class,()->s.execute("insert into gas_inventory_consumption values(99,1,1,10,1,null,'2026-01-01','m2-rehearsal',sysdate(6),sysdate(6))"));
            assertEquals(0,s.scalar("select count(*) from gas_inventory_consumption"));
            assertEquals("VERIFIED",s.tool.backfill(s.approval).stage());
            s.record("PASS: actual DEFAULT/AUTO_INCREMENT/index drift rejected; MySQL CHECK rejects invalid V1 pending");
        }
    }

    @Test void crossSchemaApprovalAndOriginalWriteFlagsRemainSeparated() throws Exception {
        try(Sandbox s=sandbox("target-boundary")) {
            assertNotEquals(s.initial.manifestSha256(),s.restored.manifestSha256());assertEquals(s.initial.sourceSha256(),s.restored.sourceSha256());
            Approval wrong=new Approval(s.restored.manifestSha256(),s.approval.backupFile(),s.approval.backupSha256(),"RESTORE_CHECKED:"+s.restored.manifestSha256(),"m2-rehearsal",true);
            assertThrows(IllegalStateException.class,()->s.tool.backfill(wrong));assertNull(s.stage());
            assertThrows(IllegalStateException.class,()->GasInventoryMigrationExecutor.forRehearsal(master,SQL,"ry"));
            var wrongDatasource=GasInventoryMigrationExecutor.forRehearsal(master,SQL,s.name);
            assertThrows(IllegalStateException.class,wrongDatasource::inspect);
            var originalTool=new GasInventoryMigrationExecutor(master,SQL);
            assertThrows(SecurityException.class,()->originalTool.backfill(s.approval));assertThrows(SecurityException.class,()->originalTool.activate(s.approval));
            s.record("PASS: catalog-bound approval; URL/catalog mismatch rejected; rehearsal flag cannot write ry");
        }
    }

    private Sandbox sandbox(String label) throws Exception {
        Sandbox s=new Sandbox(label);
        try {s.initialize();return s;} catch(Exception|AssertionError e) {try{s.close();}catch(Exception cleanup){e.addSuppressed(cleanup);}throw e;}
    }
    private final class Sandbox implements AutoCloseable {
        final Path dir;
        final Map<String,String> owned=new LinkedHashMap<>();
        final List<DruidDataSource> pools=new ArrayList<>();
        String name;DruidDataSource ds;GasInventoryMigrationExecutor tool;Report initial,restored;Approval approval;
        int backupVersion;
        Sandbox(String label) throws Exception {dir=Files.createDirectory(evidence.resolve(label));}
        void initialize() throws Exception {
            name=createOwned();ds=pool(name);
            try(Connection c=connection()) {
                for(String ddl:definitions.values()) executeSql(c,ddl);
                for(String ddl:GasInventoryMigrationExecutor.statements(Files.readString(SQL.resolve("gas_m2_inventory_accounting_upgrade.sql")))) executeSql(c,ddl);
                for(String sql:seed()) executeSql(c,sql);
            }
            tool=GasInventoryMigrationExecutor.forRehearsal(ds,SQL,name);refreshBackup();
        }
        String schemaSql() throws Exception {
            StringBuilder sql=new StringBuilder();
            try(Connection c=connection()) {for(String table:allTables())sql.append(string(c,"show create table "+table,2)).append(";\n");}
            return sql.toString();
        }
        void refreshBackup() throws Exception {
            initial=tool.inspect();Path backupDir=Files.createDirectory(dir.resolve("backup-"+(++backupVersion)));
            // This fixture has only known synthetic seed rows and no migration yet. Not a general data exporter.
            assertNull(initial.stage());
            StringBuilder backup=new StringBuilder(schemaSql());
            for(String sql:seed()) backup.append(sql).append(";\n");
            Path archive=backupDir.resolve("synthetic-backup.sql");Files.writeString(archive,backup,StandardCharsets.UTF_8);
            String restoreName=createOwned();DruidDataSource restorePool=pool(restoreName);
            try(Connection c=restorePool.getConnection()) {checkTarget(c,restoreName);for(String sql:GasInventoryMigrationExecutor.statements(Files.readString(archive)))executeSql(c,sql);}
            restored=GasInventoryMigrationExecutor.forRehearsal(restorePool,SQL,restoreName).inspect();
            assertEquals(initial.sourceSha256(),restored.sourceSha256(),"restored schema/required source data must match before attesting restore");
            Files.writeString(backupDir.resolve("source.json"),json(initial));Files.writeString(backupDir.resolve("restored.json"),json(restored));
            restorePool.close();
            approval=new Approval(initial.manifestSha256(),archive,sha(Files.readAllBytes(archive)),"RESTORE_CHECKED:"+initial.manifestSha256(),"m2-rehearsal",true);
        }
        String createOwned() throws Exception {
            String schema="ry_m2_rehearsal_"+UUID.randomUUID().toString().replace("-","");
            String owner=UUID.randomUUID().toString();assertTrue(schema.matches("ry_m2_rehearsal_[0-9a-f]{32}"));
            try(Connection c=master.getConnection()) {
                checkTarget(c,"ry");assertEquals(0,GasM2MigrationRehearsalTest.scalar(c,"select count(*) from information_schema.schemata where schema_name='"+schema+"'"));
                executeSql(c,"create database `"+schema+"` character set utf8mb4");owned.put(schema,owner);
                Files.writeString(dir.resolve("owned-schemas.txt"),String.join("\n",owned.keySet()));
                executeSql(c,"create table `"+schema+"`._m2_rehearsal_owner (owner_token varchar(36) not null primary key) engine=InnoDB");
                executeSql(c,"insert into `"+schema+"`._m2_rehearsal_owner values('"+owner+"')");
            }
            return schema;
        }
        DruidDataSource pool(String schema) throws Exception {
            DruidDataSource p=master.cloneDruidDataSource();
            p.setUrl(url(schema));p.setName("m2-rehearsal-"+schema);p.setInitialSize(0);p.setMinIdle(0);p.setMaxActive(1);p.setMaxWait(30000);
            p.setProxyFilters(new ArrayList<>());p.setConnectionInitSqls(List.of());p.setValidationQuery("select 1");
            pools.add(p);return p;
        }
        Connection connection() throws Exception {Connection c=ds.getConnection();try{checkTarget(c,name);return c;}catch(Exception|AssertionError e){c.close();throw e;}}
        void execute(String sql) throws Exception {try(Connection c=connection()){executeSql(c,sql);}}
        long scalar(String sql) throws Exception {try(Connection c=connection()){return GasM2MigrationRehearsalTest.scalar(c,sql);}}
        String stage() throws Exception {try(Connection c=connection()){return string(c,"select stage from gas_inventory_accounting_migration",1);}}
        String projectionFingerprint() throws Exception {
            MessageDigest hash=MessageDigest.getInstance("SHA-256");
            try(Connection c=connection()) {
                for(String table:NEW) try(Statement st=c.createStatement();ResultSet r=st.executeQuery("select * from "+table+" order by 1")) {
                    hash.update(table.getBytes(StandardCharsets.UTF_8));
                    while(r.next()) for(int i=1;i<=r.getMetaData().getColumnCount();i++) {
                        String v=r.getString(i);hash.update((v==null?"N;":"V"+v.length()+":"+v+";").getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
            return HexFormat.of().formatHex(hash.digest());
        }
        void record(String result) throws Exception {Files.writeString(dir.resolve("result.txt"),result+"\n");}
        @Override public void close() throws Exception {
            for(DruidDataSource p:pools)p.close();
            List<String> dropped=new ArrayList<>();
            for(var item:owned.entrySet()) {
                String schema=item.getKey();assertTrue(schema.matches("ry_m2_rehearsal_[0-9a-f]{32}"));assertNotEquals("ry",schema);
                try(Connection c=master.getConnection()) {
                    checkTarget(c,"ry");
                    assertEquals(item.getValue(),string(c,"select owner_token from `"+schema+"`._m2_rehearsal_owner",1),"refuse cleanup without exact creation ownership");
                    executeSql(c,"drop database `"+schema+"`");
                    assertEquals(0,GasM2MigrationRehearsalTest.scalar(c,"select count(*) from information_schema.schemata where schema_name='"+schema+"'"));dropped.add(schema);
                }
            }
            Files.writeString(dir.resolve("cleanup.txt"),String.join("\n",dropped)+"\n");
        }
    }
    private static List<String> seed() {
        List<String> sql=new ArrayList<>(List.of(
            "insert into sys_user(user_id,login_name,user_name) values(99,'m2-rehearsal','synthetic')",
            "insert into gas_buyer(buyer_id,buyer_name) values(111,'m2-rehearsal')",
            "insert into gas_station(station_id,station_code,station_name,buyer_id,dept_id,qr_token) values(11,'M2-REHEARSAL','synthetic',111,77,'m2-rehearsal')",
            "insert into gas_gun(gun_id,station_id,gun_no,gas_type) values(1,11,1,'CNG')",
            "insert into gas_member(member_id,openid) values(1,'m2-rehearsal')",
            "insert into gas_buyer_merchant(merchant_id,buyer_id,channel,merchant_no) values(1,111,'LAKALA','m2-rehearsal')",
            "insert into gas_purchase_batch(batch_id,batch_no,buyer_id,station_id,gas_type,purchase_date,qty,unit_price,amount) values(1,'M2-REHEARSAL',111,11,'CNG','2026-01-01',1000,3.5,3500)",
            "insert into gas_purchase_receipt(receipt_id,batch_id,buyer_id,station_id,gas_type,qty,consumed,received_at) values(41,1,111,11,'CNG',1000,90,'2026-01-01')",
            "insert into gas_inventory_pool(pool_id,station_id,buyer_id,gas_type,total_in,reserved,consumed) values(1,11,111,'CNG',1000,60,90)",
            event(1,0,"IN",1000,41)));
        String[] states={"COMPLETED","COMPLETED","COMPLETED","PAID","REFUNDING","REFUNDED","CLOSED","PAID","REFUNDING","REFUNDED","CLOSED"};
        for(int i=1;i<=states.length;i++) {
            sql.add("insert into gas_order(order_id,order_no,source,status,buyer_id,station_id,gun_id,gun_no,gas_type,member_id,unit_price,order_amount,pay_amount,est_volume,actual_volume,merchant_id,redeem_staff_id,paid_at,completed_at,create_time) values("+i+",'M2-"+i+"','SELF','"+states[i-1]+"',111,11,1,1,'CNG',1,3.5,105,105,30,"+(i<=3?i*10+10:"null")+",1,"+(i<=3?99:"null")+",'2026-01-01',"+(i<=3?"'2026-01-01'":"null")+",'2026-01-01')");
            sql.add("insert into gas_pay_txn(txn_id,order_id,merchant_id,out_trade_no,amount,status,paid_at,create_time) values("+(5000+i)+","+i+",1,'M2-"+i+"',105,'SUCCESS','2026-01-01','2026-01-01')");
            if(i<=7)sql.add(event(1000+i,i,"RESERVE",30,0));
            if(i<=3)sql.add(event(2000+i,i,"CONSUME",i*10+10,41));
            if(i==1 || i==6 || i==7)sql.add(event(3000+i,i,"RELEASE",i==1?10:30,0));
        }
        return sql;
    }
    private static String event(int id,int order,String kind,int qty,int receipt) {return "insert into gas_inventory_ledger(ledger_id,pool_id,receipt_id,order_id,biz_type,qty,operator,create_time) values("+id+",1,"+receipt+","+order+",'"+kind+"',"+qty+",'m2-rehearsal','2026-01-01')";}
    private static List<String> allTables(){List<String> all=new ArrayList<>(OLD);all.addAll(NEW);return all;}
    private static void checkTarget(Connection c,String catalog) throws Exception {
        var uri=java.net.URI.create(c.getMetaData().getURL().substring(5));
        assertEquals("127.0.0.1",uri.getHost());assertEquals(3306,uri.getPort());assertEquals("/"+catalog,uri.getPath());assertEquals(catalog,c.getCatalog());
        assertEquals("MySQL",c.getMetaData().getDatabaseProductName());assertEquals(8,c.getMetaData().getDatabaseMajorVersion());
    }
    private static String url(String catalog){return "jdbc:mysql://127.0.0.1:3306/"+catalog+"?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";}
    private static void executeSql(Connection c,String sql) throws SQLException {try(Statement s=c.createStatement()){s.setQueryTimeout(30);s.execute(sql);}}
    private static long scalar(Connection c,String sql) throws SQLException {try(Statement s=c.createStatement();ResultSet r=s.executeQuery(sql)){assertTrue(r.next());return r.getLong(1);}}
    private static String string(Connection c,String sql,int column) throws SQLException {try(Statement s=c.createStatement();ResultSet r=s.executeQuery(sql)){return r.next()?r.getString(column):null;}}
    private static Object invoke(Object target,Method method,Object[] args) throws Throwable {try{return method.invoke(target,args);}catch(InvocationTargetException e){throw e.getCause();}}
    private static String sha(byte[] bytes) throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    private static String json(Object o) throws Exception{return new com.fasterxml.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(o);}
}
