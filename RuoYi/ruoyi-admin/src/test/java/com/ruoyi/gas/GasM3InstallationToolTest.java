package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Separate operator actions. No automatic PREPARE->INSTALL, retry, rollback or application boot. */
@SpringBootTest(classes=GasM3InstallationToolTest.Context.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M3_INSTALLATION_TOOL",matches="true")
class GasM3InstallationToolTest {
    // Explicit-only lite configuration; not discoverable by application component scanning.
    static class Context {
        @Bean DriverManagerDataSource management(@Value("${spring.datasource.druid.master.username}") String user,
                @Value("${spring.datasource.druid.master.password}") String password) {
            assertTrue(Set.of("PREPARE","INSTALL","CLEANUP").contains(System.getProperty("gas.m3.install.action","")));
            assertNull(System.getProperty("gas.test.target.file"));
            var ds=new DriverManagerDataSource();ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
            ds.setUrl(GasLocalTestTarget.url("ry")+"&autoReconnect=false&connectTimeout=5000&socketTimeout=10000");ds.setUsername(user);ds.setPassword(password);return ds;
        }
    }
    @Autowired DriverManagerDataSource management;
    static class Receipt {
        public String format="M3_LOCAL_INSTALL_V1",phase="PLANNED",backupSha256,expectedM3Definition,protocolSha256,errorType;
        public GasM3RestoreResources.State resource=GasM3RestoreResources.plan();
        public GasM3InstallationGate.Window prepareWindow,installWindow,cleanupWindow;
        public Receipt() { }
    }
    @Test void prepareBackup() throws Exception {
        action("PREPARE");Receipt receipt=new Receipt();receipt.prepareWindow=GasM3InstallationGate.load("PREPARE",null);
        // A successful protocol receipt is a prerequisite, not an authorization for this action.
        Path protocolDirectory=GasM3InstallFiles.protocolDirectory(System.getProperty("gas.m3.protocol.receipt.file"));
        var protocol=GasM3InstallFiles.read(protocolDirectory.resolve("receipt.json"),GasM3RestoreProtocolProbeTest.Receipt.class);
        requireProtocol(protocol);receipt.protocolSha256=GasM3InstallationGate.digest(protocolDirectory.resolve("receipt.json"));
        Path directory=GasM3InstallationGate.createDirectory(receipt.resource.owner);save(directory,receipt);
        try {
            try(Connection rawManager=management.getConnection();Connection holder=management.getConnection();
                    var fence=GasM3SourceWriteFence.acquire(rawManager,holder,()->window(receipt.prepareWindow,"PREPARE",null))) {
                GasM3GuardedJdbc.Check dispatch=()->guard(fence,receipt.prepareWindow,"PREPARE",false,null);
                Connection manager=GasM3GuardedJdbc.wrap(rawManager,dispatch);
                guard(fence,receipt.prepareWindow,"PREPARE",false,null);execute(manager,"set session lock_wait_timeout=5");
                String ddl=Files.readString(Path.of("..","sql","gas_m3_verification_upgrade.sql"));
                var archive=GasM3BackupArchive.capture(manager,fence,ddl);
                Path backup=directory.resolve("archive.json");GasM3InstallFiles.write(backup,archive);
                receipt.backupSha256=GasM3InstallationGate.digest(backup);receipt.phase="BACKUP_CAPTURED";save(directory,receipt);
                var replay=GasM3InstallFiles.read(backup,GasM3BackupArchive.Archive.class);GasM3BackupArchive.validate(replay);
                GasM3RestoreResources.Checkpoint checkpoint=state->{guard(fence,receipt.prepareWindow,"PREPARE",false,null);save(directory,receipt);};
                try(Connection restore=GasM3RestoreResources.create(manager,receipt.resource,replay.collation,checkpoint,(url,user,password)->{
                    dispatch.run();return GasM3GuardedJdbc.wrap(DriverManager.getConnection(url,user,password),dispatch);
                })) {
                    receipt.expectedM3Definition=GasM3BackupArchive.restoreAndVerify(restore,receipt.resource,replay,fence);
                    guard(fence,receipt.prepareWindow,"PREPARE",false,null);GasM3BackupArchive.assertSourceUnchanged(manager,replay,false);
                    receipt.phase="RESTORE_VERIFIED";save(directory,receipt);
                }
                guard(fence,receipt.prepareWindow,"PREPARE",false,null);
                GasM3RestoreResources.cleanup(manager,receipt.resource,checkpoint);
                guard(fence,receipt.prepareWindow,"PREPARE",false,null);GasM3BackupArchive.assertSourceUnchanged(manager,replay,false);
                assertEquals(receipt.backupSha256,GasM3InstallationGate.digest(backup));
                receipt.phase="VERIFIED_AWAITING_CONNECTION_CLOSE";save(directory,receipt);
            }
            // Successful physical closes are required before producing an INSTALL-eligible receipt.
            receipt.phase="BACKUP_VERIFIED_RESOURCES_CLEANED";save(directory,receipt);
            System.out.println("M3 prepared receipt: "+directory.resolve("receipt.json"));
        } catch(Exception|AssertionError failure) {stop(directory,receipt,failure);}
    }
    @Test void installNewTable() throws Exception {
        action("INSTALL");Path directory=GasM3InstallationGate.directory(System.getProperty("gas.m3.install.receipt.file"));
        Receipt receipt=load(directory);requirePrepared(receipt);
        var window=GasM3InstallationGate.load("INSTALL",receipt.prepareWindow.id);
        Path backup=directory.resolve("archive.json");assertEquals(receipt.backupSha256,GasM3InstallationGate.digest(backup));
        var archive=GasM3InstallFiles.read(backup,GasM3BackupArchive.Archive.class);GasM3BackupArchive.validate(archive);
        String ddl=GasM3BackupArchive.candidate(Files.readString(Path.of("..","sql","gas_m3_verification_upgrade.sql")));
        boolean ownsJournal=false;
        try {
            try(Connection rawManager=management.getConnection();Connection holder=management.getConnection();
                    var fence=GasM3SourceWriteFence.acquire(rawManager,holder,()->window(window,"INSTALL",receipt.prepareWindow.id))) {
                boolean[] created={false};
                Connection manager=GasM3GuardedJdbc.wrap(rawManager,()->guard(fence,window,"INSTALL",created[0],receipt.prepareWindow.id));
                // Reread under the shared installation mutex, so stale concurrent callers cannot proceed.
                Receipt current=load(directory);requirePrepared(current);
                assertEquals(receipt.backupSha256,current.backupSha256);assertEquals(receipt.expectedM3Definition,current.expectedM3Definition);
                guard(fence,window,"INSTALL",false,receipt.prepareWindow.id);
                GasM3BackupArchive.assertSourceUnchanged(manager,archive,false);
                assertEquals(0,M3SourceSnapshot.count(manager,"select count(*) from information_schema.tables where table_schema='ry' and table_name='gas_redeem_verification'"));
                assertEquals(0,M3SourceSnapshot.count(manager,"select count(*) from information_schema.schemata where schema_name=?",receipt.resource.schema));
                assertEquals(0,M3SourceSnapshot.count(manager,"select count(*) from information_schema.user_attributes where user=? and host='127.0.0.1'",receipt.resource.account));
                execute(manager,"set session lock_wait_timeout=5");ownsJournal=true;receipt.installWindow=window;receipt.phase="INSTALL_STARTED";save(directory,receipt);
                guard(fence,window,"INSTALL",false,receipt.prepareWindow.id);
                execute(manager,ddl); // Exactly one new-table CREATE, never IF NOT EXISTS or retry.
                created[0]=true;
                guard(fence,window,"INSTALL",true,receipt.prepareWindow.id);
                assertEquals(receipt.expectedM3Definition,GasM3BackupArchive.definition(manager,"ry","gas_redeem_verification"));
                assertEquals(0,M3SourceSnapshot.count(manager,"select count(*) from ry.gas_redeem_verification"));
                assertEquals(4,M3SourceSnapshot.count(manager,"select count(*) from information_schema.table_constraints where constraint_schema='ry' and table_name='gas_redeem_verification' and constraint_type='CHECK' and enforced='YES'"));
                GasM3BackupArchive.assertSourceUnchanged(manager,archive,true);
                assertEquals(receipt.backupSha256,GasM3InstallationGate.digest(backup));guard(fence,window,"INSTALL",true,receipt.prepareWindow.id);
                receipt.phase="INSTALLED_AWAITING_CONNECTION_CLOSE";save(directory,receipt);
            }
            receipt.phase="INSTALLED";save(directory,receipt);System.out.println("M3 installation receipt: "+directory.resolve("receipt.json"));
        } catch(Exception|AssertionError failure) {
            if(ownsJournal)stop(directory,receipt,failure);
            throw new IllegalStateException("INSTALL preconditions failed; existing receipt not overwritten");
        }
    }
    @Test void cleanupRestoreResources() throws Exception {
        action("CLEANUP");Path directory=GasM3InstallationGate.directory(System.getProperty("gas.m3.install.receipt.file"));
        Receipt receipt=load(directory);assertTrue(Set.of("FAILED_OR_UNCERTAIN","BACKUP_CAPTURED","RESTORE_VERIFIED","PLANNED").contains(receipt.phase));
        assertNull(receipt.installWindow,"uncertain source installation needs read-only reconciliation, not restore cleanup");
        var window=GasM3InstallationGate.load("CLEANUP",null);
        boolean ownsJournal=false;
        try {
            try(Connection rawManager=management.getConnection();Connection holder=management.getConnection();
                    var fence=GasM3SourceWriteFence.acquire(rawManager,holder,()->window(window,"CLEANUP",null))) {
                Connection manager=GasM3GuardedJdbc.wrap(rawManager,()->guard(fence,window,"CLEANUP",false,null));
                assertEquals(GasM3BackupArchive.JSON.writeValueAsString(receipt),GasM3BackupArchive.JSON.writeValueAsString(load(directory)),"receipt changed before cleanup lock");
                guard(fence,window,"CLEANUP",false,null);ownsJournal=true;execute(manager,"set session lock_wait_timeout=5");
                String before=GasM3BackupArchive.report(manager);receipt.cleanupWindow=window;
                GasM3RestoreResources.cleanup(manager,receipt.resource,s->{guard(fence,window,"CLEANUP",false,null);save(directory,receipt);});
                assertEquals(before,GasM3BackupArchive.report(manager));guard(fence,window,"CLEANUP",false,null);
                receipt.phase="CLEANED_AWAITING_CONNECTION_CLOSE";save(directory,receipt);
            }
            receipt.phase="RESOURCES_CLEANED_NO_BACKUP_ATTESTATION";save(directory,receipt);
        } catch(Exception|AssertionError failure) {
            if(ownsJournal)stop(directory,receipt,failure);
            throw new IllegalStateException("CLEANUP preconditions failed; existing receipt not overwritten");
        }
    }
    static void requireProtocol(GasM3RestoreProtocolProbeTest.Receipt p) {
        assertEquals("M3_PRIVATE_PROTOCOL_V1",p.format);assertEquals("PROTOCOL_PASSED_RESOURCES_CLEANED",p.phase);
        GasM3RestoreResources.validate(p.resource);assertEquals("DROPPED",p.resource.databaseState);assertEquals("DROPPED",p.resource.accountState);
        assertEquals(GasM3BackupArchive.CANDIDATE_SHA,p.facts.get("candidateDdlSha256"));
        for(String fact:List.of("approvedSourceReportEqual","crossConnectionCreateWithReadLock","physicalCloseReleasesLocksAndWriterRecovers","scopedSelectDoesNotRevealTrigger","existingSessionPreventsDropWithoutBeingKilled"))assertEquals(Boolean.TRUE,p.facts.get(fact));
        assertEquals(1205,((Number)p.facts.get("blockedWriterErrorCode")).intValue());assertEquals(3118,((Number)p.facts.get("lockedLoginErrorCode")).intValue());
    }
    static void requirePrepared(Receipt r) {
        assertEquals("M3_LOCAL_INSTALL_V1",r.format);GasM3RestoreResources.validate(r.resource);
        assertEquals("BACKUP_VERIFIED_RESOURCES_CLEANED",r.phase);assertEquals("DROPPED",r.resource.databaseState);assertEquals("DROPPED",r.resource.accountState);
        assertNotNull(r.prepareWindow);assertEquals("PREPARE",r.prepareWindow.action);
        assertTrue(r.backupSha256!=null && r.backupSha256.matches("[0-9a-f]{64}"));assertTrue(r.protocolSha256!=null && r.protocolSha256.matches("[0-9a-f]{64}"));
        assertTrue(r.expectedM3Definition!=null && r.expectedM3Definition.startsWith("CREATE TABLE `gas_redeem_verification`"));
    }
    private static Receipt load(Path directory) throws Exception {
        Receipt r=GasM3InstallFiles.read(directory.resolve("receipt.json"),Receipt.class);assertEquals("M3_LOCAL_INSTALL_V1",r.format);
        GasM3RestoreResources.validate(r.resource);assertEquals("m3-"+r.resource.owner,directory.getFileName().toString());return r;
    }
    private static void guard(GasM3SourceWriteFence f,GasM3InstallationGate.Window w,String action,boolean installed,String previous) throws Exception {
        window(w,action,previous);f.assertHeld(installed);window(w,action,previous);
    }
    private static void window(GasM3InstallationGate.Window w,String action,String previous) {
        GasM3InstallationGate.validate(w,action,System.currentTimeMillis(),previous);
    }
    private static void action(String expected){assertEquals(expected,System.getProperty("gas.m3.install.action"));}
    private static void save(Path directory,Receipt r) throws Exception {GasM3InstallFiles.write(directory.resolve("receipt.json"),r);}
    private static void stop(Path directory,Receipt r,Throwable error) throws Exception {
        r.phase="FAILED_OR_UNCERTAIN";r.errorType=error.getClass().getSimpleName();
        try{save(directory,r);}catch(Exception ignored){/* keep last atomic checkpoint */}
        throw new IllegalStateException("M3 action stopped; no automatic retry or rollback. Receipt: "+directory.resolve("receipt.json"));
    }
    private static void execute(Connection c,String sql) throws SQLException {try(var s=c.createStatement()){s.execute(sql);}}
}
