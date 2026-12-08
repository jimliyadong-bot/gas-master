package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Opt-in PRIVATE protocol probes. Never LOCK, CREATE, INSERT, UPDATE or DELETE in ry.
 * This proves MySQL protocol semantics, not a source installation or 18-table backup.
 */
@SpringBootTest(classes=GasM3RestoreProtocolProbeTest.Context.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M3_PROTOCOL_PROBE",matches="true")
class GasM3RestoreProtocolProbeTest
{
    // Explicit-only lite @Bean source: no @Configuration/@Component for application scanning.
    static class Context {
        @Bean DriverManagerDataSource management(
            @Value("${spring.datasource.druid.master.username}") String user,
            @Value("${spring.datasource.druid.master.password}") String password) {
            assertTrue(Set.of("PROBE","CLEANUP").contains(System.getProperty("gas.m3.protocol.action","")));
            assertNull(System.getProperty("gas.test.target.file"));
            var ds=new DriverManagerDataSource();ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
            ds.setUrl(GasLocalTestTarget.url("ry")+"&autoReconnect=false&connectTimeout=5000&socketTimeout=10000");ds.setUsername(user);ds.setPassword(password);return ds;
        }
    }
    @Autowired DriverManagerDataSource management;
    static class Receipt {
        public String format="M3_PRIVATE_PROTOCOL_V1",phase="PLANNED",errorType;
        public GasM3RestoreResources.State resource=GasM3RestoreResources.plan();
        public Map<String,Object> facts=new TreeMap<>();
        public Receipt() { }
    }
    @Test void probeOwnedProtocol() throws Exception {
        assertEquals("PROBE",System.getProperty("gas.m3.protocol.action"));
        Path directory=GasM3InstallFiles.newProtocolDirectory();Receipt receipt=new Receipt();
        GasM3InstallFiles.write(directory.resolve("receipt.json"),receipt);
        String[] ephemeral=new String[3];
        try(Connection admin=management.getConnection()) {
            assertTrue(admin.getAutoCommit());M3SourceSnapshot.requireSource(admin);var before=M3SourceSnapshot.snapshot(admin);
            GasM3InstallFiles.write(directory.resolve("source-before.json"),before);
            execute(admin,"set session lock_wait_timeout=5");receipt.phase="PROBING";
            GasM3RestoreResources.Checkpoint checkpoint=state->GasM3InstallFiles.write(directory.resolve("receipt.json"),receipt);
            String schema=receipt.resource.schema;
            try(Connection writer=GasM3RestoreResources.create(admin,receipt.resource,"utf8mb4_general_ci",checkpoint,(url,user,password)->{
                ephemeral[0]=url;ephemeral[1]=user;ephemeral[2]=password;return DriverManager.getConnection(url,user,password);
            })) {
                assertTrue(writer.getAutoCommit());execute(writer,"create table `"+schema+"`.gas_order(id int primary key) engine=InnoDB");
                writer.setCatalog("information_schema");execute(writer,"set session lock_wait_timeout=1");execute(writer,"set session innodb_lock_wait_timeout=1");
                String lock="gas:m3:probe:"+receipt.resource.owner;long holderId;
                // DriverManagerDataSource creates a fresh physical connection; close is not pool recycle.
                try(Connection holder=management.getConnection()) {
                    assertTrue(holder.getAutoCommit());M3SourceSnapshot.requireSource(holder);holderId=M3SourceSnapshot.count(holder,"select connection_id()");
                    assertEquals(1,M3SourceSnapshot.count(holder,"select get_lock(?,0)",lock));holder.setAutoCommit(false);
                    execute(holder,"set session lock_wait_timeout=5");execute(holder,"lock tables `"+schema+"`.gas_order read");
                    assertEquals(Set.of("gas_order"),proof(admin,schema,holderId));
                    SQLException timeout=assertThrows(SQLException.class,()->execute(writer,"insert into `"+schema+"`.gas_order values(1)"));
                    receipt.facts.put("blockedWriterErrorCode",timeout.getErrorCode());assertEquals(1205,timeout.getErrorCode());
                    assertEquals(0,M3SourceSnapshot.count(admin,"select count(*) from `"+schema+"`.gas_order"));
                    String ddl=GasM3BackupArchive.candidate(Files.readString(Path.of("..","sql","gas_m3_verification_upgrade.sql")));
                    execute(admin,ddl.replaceFirst("create table gas_redeem_verification","create table `"+schema+"`.gas_redeem_verification"));
                    assertEquals(Set.of("gas_order"),proof(admin,schema,holderId));
                    receipt.facts.put("crossConnectionCreateWithReadLock",true);
                    receipt.facts.put("candidateDdlSha256",GasM3BackupArchive.CANDIDATE_SHA);
                    receipt.facts.put("candidateShowCreateSha256",M3SourceSnapshot.sha(GasM3BackupArchive.definition(admin,schema,"gas_redeem_verification")));
                    // Natural disconnection, not KILL: owned physical connection releases all its locks.
                }
                long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
                while((!proof(admin,schema,holderId).isEmpty() || M3SourceSnapshot.count(admin,"select is_free_lock(?)",lock)!=1) && System.nanoTime()<deadline)Thread.sleep(10);
                assertTrue(proof(admin,schema,holderId).isEmpty());assertEquals(1,M3SourceSnapshot.count(admin,"select is_free_lock(?)",lock));
                execute(writer,"insert into `"+schema+"`.gas_order values(1)");assertEquals(1,M3SourceSnapshot.count(writer,"select count(*) from `"+schema+"`.gas_order"));
                receipt.facts.put("physicalCloseReleasesLocksAndWriterRecovers",true);
                // Scoped SELECT without TRIGGER cannot see this real private trigger.
                // Do not grant global SELECT to this restricted account just for a probe.
                execute(admin,"create trigger `"+schema+"`.m3_visibility_probe before insert on `"+schema+"`.gas_order for each row set @m3_probe_seen=1");
                assertEquals(1,M3SourceSnapshot.count(admin,"select count(*) from information_schema.triggers where trigger_schema=?",schema));
                assertEquals(0,M3SourceSnapshot.count(writer,"select count(*) from information_schema.triggers where trigger_schema=?",schema));
                receipt.facts.put("scopedSelectDoesNotRevealTrigger",true);
                assertThrows(AssertionError.class,()->GasM3RestoreResources.cleanup(admin,receipt.resource,checkpoint));
                assertEquals("LOCKED",receipt.resource.accountState);assertEquals("OWNED",receipt.resource.databaseState);
                assertEquals(1,M3SourceSnapshot.count(writer,"select 1"));
                SQLException locked=assertThrows(SQLException.class,()->{
                    try(Connection unexpected=DriverManager.getConnection(ephemeral[0],ephemeral[1],ephemeral[2])){fail("locked account unexpectedly logged in");}
                });
                receipt.facts.put("lockedLoginErrorCode",locked.getErrorCode());assertEquals(3118,locked.getErrorCode());
                assertEquals(1,M3SourceSnapshot.count(admin,"select count(*) from information_schema.schemata where schema_name=?",schema));
                receipt.facts.put("existingSessionPreventsDropWithoutBeingKilled",true);
            }
            Arrays.fill(ephemeral,null);GasM3RestoreResources.cleanup(admin,receipt.resource,checkpoint);
            var after=M3SourceSnapshot.snapshot(admin);GasM3InstallFiles.write(directory.resolve("source-after.json"),after);assertEquals(before,after);
            receipt.facts.put("approvedSourceReportEqual",true);receipt.phase="PROTOCOL_PASSED_RESOURCES_CLEANED";
            GasM3InstallFiles.write(directory.resolve("receipt.json"),receipt);
            System.out.println("M3 private protocol receipt: "+directory.resolve("receipt.json"));
        } catch(Exception|AssertionError failure) {
            receipt.phase="FAILED_OR_UNCERTAIN";receipt.errorType=failure.getClass().getSimpleName();
            try{GasM3InstallFiles.write(directory.resolve("receipt.json"),receipt);}catch(Exception ignored){/* previous atomic checkpoint retained */}
            // Do not log a driver exception that might contain rendered CREATE USER arguments.
            throw new IllegalStateException("Private protocol stopped; resources are NOT automatically deleted. Receipt: "+directory.resolve("receipt.json"));
        } finally {Arrays.fill(ephemeral,null);}
    }
    @Test void cleanupOwnedProtocol() throws Exception {
        assertEquals("CLEANUP",System.getProperty("gas.m3.protocol.action"));
        Path directory=GasM3InstallFiles.protocolDirectory(System.getProperty("gas.m3.protocol.receipt.file"));
        Receipt receipt=GasM3InstallFiles.read(directory.resolve("receipt.json"),Receipt.class);
        assertEquals("M3_PRIVATE_PROTOCOL_V1",receipt.format);GasM3RestoreResources.validate(receipt.resource);
        try(Connection admin=management.getConnection()) {
            assertTrue(admin.getAutoCommit());M3SourceSnapshot.requireSource(admin);var before=M3SourceSnapshot.snapshot(admin);
            GasM3RestoreResources.cleanup(admin,receipt.resource,s->GasM3InstallFiles.write(directory.resolve("receipt.json"),receipt));
            assertEquals(before,M3SourceSnapshot.snapshot(admin));receipt.phase="RESOURCES_CLEANED_NO_PROTOCOL_ATTESTATION";
            GasM3InstallFiles.write(directory.resolve("receipt.json"),receipt);
        }
    }
    private static Set<String> proof(Connection admin,String schema,long holder) throws SQLException {
        assertTrue(schema.matches("ry_m3_restore_[0-9a-f]{32}"));Set<String> names=new TreeSet<>();
        try(var s=admin.prepareStatement(GasM3SourceWriteFence.PROOF.replace("'ry'","'"+schema+"'"))) {
            s.setLong(1,holder);try(var r=s.executeQuery()){while(r.next())names.add(r.getString(1));}return names;
        }
    }
    private static void execute(Connection c,String sql) throws SQLException {try(var s=c.createStatement()){s.execute(sql);}}
}
