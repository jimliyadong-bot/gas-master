package com.ruoyi.gas;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import com.ruoyi.gas.GasM4IsolationGate.*;
import com.ruoyi.gas.GasM4IsolationLifecycle.*;

/** Explicit one-shot CREATE -> synthetic SQL probes -> fence -> CLEANUP in one process/window.
 * No component scan/autoconfiguration, no application datasource/Quartz/gateway. Only credentials
 * are resolved in-process from operator configuration; its configured URL is NEVER used.
 * Not a business-service/HTTP integration test or production M4 installer. No automatic restart.
 */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M4_DATABASE_TOOL",matches="true")
@SpringBootTest(classes=GasM4DatabaseToolTest.ToolContext.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class GasM4DatabaseToolTest {
    @Configuration(proxyBeanMethods=false) static class ToolContext { }
    @Autowired Environment environment;
    @Test void isolatedDatabaseRoundTrip() throws Exception {
        GasM4IsolationGate gate=new GasM4IsolationGate(GasM4OwnedJdbc.OWNER);
        GasM4OwnedJdbc.need(gate.owner().equals(System.getProperty("gas.m4.approved.owner")),"EXPLICIT_OWNER_REQUIRED");
        GasM4OwnedJdbc.need(System.getProperty("gas.test.target.file")==null,"NO_LEGACY_TARGET");
        Approval approval=new Approval(gate.fingerprint(),Instant.parse(System.getProperty("gas.m4.window.start")),Instant.parse(System.getProperty("gas.m4.window.end")));
        gate.requireApproval(approval,Instant.now());
        var ddl=GasM4FixtureSchema.load(Path.of("..","sql")); // Hash-check all files BEFORE any DB connection.
        Path claim=Path.of(System.getProperty("java.io.tmpdir")).toRealPath().resolve("gas-m4-executed-"+gate.owner());
        Files.createDirectory(claim);protect(claim); // CREATE_NEW, never replace/reuse an earlier execution claim.
        Map<String,Object> report=new LinkedHashMap<>();report.put("owner",gate.owner());report.put("planSha256",gate.fingerprint());
        report.put("startsAt",approval.startsAt().toString());report.put("expiresAt",approval.expiresAt().toString());
        report.put("scope","SINGLE_PROCESS_SYNTHETIC_SQL_ONLY_NO_SOURCE_ACCESS_NO_CHANNEL_NO_SCHEDULER");
        report.put("schemas",gate.targets().stream().map(Target::catalog).toList());
        report.put("accounts",gate.targets().stream().map(t->t.username()+"@127.0.0.1").toList());
        report.put("status","PREPARED");publish(claim,report);
        try(var journal=GasM4IsolationJournal.create(gate,approval)) {
            report.put("privateEvidenceDirectory",journal.directory().toString());publish(claim,report);
            String username=environment.getRequiredProperty("spring.datasource.druid.master.username");
            String password=environment.getRequiredProperty("spring.datasource.druid.master.password");
            try(var operations=new GasM4OwnedJdbc(gate,approval,()->DriverManager.getConnection(GasM4OwnedJdbc.OPERATOR_URL,username,password),ddl)) {
                var lifecycle=new GasM4IsolationLifecycle(gate,approval,Instant::now,journal,operations);
                try {
                    lifecycle.create();GasM4OwnedJdbc.need(lifecycle.snapshot().phase()==Phase.READY,"NOT_READY");
                    report.put("instanceSha256",operations.instanceDigest());report.put("status","READY");publish(claim,report);
                    for(Target target:gate.targets())operations.probes(target);
                    // Deliberate non-destructive live fence proof: own open connection blocks DROP.
                    Target test=gate.target(Lane.TEST);
                    try(Connection held=operations.runtime(test)) {
                        boolean blocked=false;
                        try {lifecycle.cleanup();}catch(IllegalStateException expected){blocked=true;}
                        GasM4OwnedJdbc.need(blocked && lifecycle.snapshot().phase()==Phase.STOPPED,"FENCE_DID_NOT_BLOCK");
                        for(Target target:gate.targets()) {
                            GasM4OwnedJdbc.need(lifecycle.snapshot().schemas().get(target.lane())==State.READY && lifecycle.snapshot().accounts().get(target.lane())==State.LOCKED,"FENCE_STATE");
                            operations.verifySchemaOwner(target);operations.assertLockedLogin(target);
                        }
                        operations.probeExisting(held,test);operations.checks.add("LIVE_SESSION_BLOCKED_ALL_DROPS");
                    }
                    lifecycle.cleanup();GasM4OwnedJdbc.need(lifecycle.snapshot().phase()==Phase.CLEANED,"NOT_CLEANED");
                    for(Target target:gate.targets())GasM4OwnedJdbc.need(operations.schemaAbsent(target) && operations.accountAbsent(target),"RESIDUAL_RESOURCES");
                    report.put("status","CLEANED");report.put("checks",List.copyOf(operations.checks));report.put("tablesPerSchema",55);
                    report.put("finishedAt",Instant.now().toString());report.put("sourceFiles",GasM4FixtureSchema.SOURCES.stream().map(s->Map.of("file",s.file(),"sha256",s.hash())).toList());
                    report.put("states",Map.of("schemas",lifecycle.snapshot().schemas(),"accounts",lifecycle.snapshot().accounts()));publish(claim,report);
                    System.out.println("M4 database receipt: "+claim.resolve("public.json"));
                } catch(Exception failure) {
                    report.put("status","STOPPED_RESOURCES_RETAINED");report.put("error",safe(failure));
                    report.put("states",Map.of("schemas",lifecycle.snapshot().schemas(),"accounts",lifecycle.snapshot().accounts()));
                    try{publish(claim,report);}catch(Exception ignored) { }
                    throw new IllegalStateException("M4_DATABASE_STOPPED_SEE_PUBLIC_RECEIPT");
                }
            }
        } catch(Exception failure) {
            report.put("error",safe(failure));if(!"CLEANED".equals(report.get("status")))report.put("status","STOPPED_RESOURCES_RETAINED");
            try{publish(claim,report);}catch(Exception ignored) { }
            System.out.println("M4 database stopped; receipt: "+claim.resolve("public.json"));
            throw new IllegalStateException("M4_DATABASE_STOPPED_SEE_PUBLIC_RECEIPT");
        }
    }
    private static String safe(Exception e) {
        if(e instanceof SQLException s)return "SQLSTATE_"+(s.getSQLState()!=null && s.getSQLState().matches("[A-Z0-9]{5}")?s.getSQLState():"UNKNOWN")+"_CODE_"+s.getErrorCode();
        return e instanceof IllegalStateException && e.getMessage()!=null && e.getMessage().matches("M4_[A-Z0-9_]+")?e.getMessage():"M4_TOOL_FAILURE";
    }
    private static void protect(Path directory)throws Exception {
        var view=Files.getFileAttributeView(directory,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(view!=null) {
            var acl=List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(Files.getOwner(directory)).setPermissions(EnumSet.allOf(AclEntryPermission.class)).setFlags(AclEntryFlag.FILE_INHERIT,AclEntryFlag.DIRECTORY_INHERIT).build());
            view.setAcl(acl);GasM4OwnedJdbc.need(view.getAcl().equals(acl),"CLAIM_ACL");
        } else Files.setPosixFilePermissions(directory,PosixFilePermissions.fromString("rwx------"));
    }
    private static void publish(Path directory,Map<String,Object> value)throws Exception {
        byte[] bytes=new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsBytes(value);
        Path temporary=Files.createTempFile(directory,".public-",".tmp");
        try(var channel=FileChannel.open(temporary,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);}
        Files.move(temporary,directory.resolve("public.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
}
