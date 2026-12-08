package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static com.ruoyi.gas.M3SourceSnapshot.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.SecureRandom;
import java.sql.*;
import java.util.*;
import com.alibaba.druid.pool.DruidDataSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;

/** Explicit operator tool. No component scan, autoconfiguration, config caches, Quartz or business services.
 * Only connection credentials are resolved by Spring; source queries are the explicit approved read set.
 * Failed CREATE retains a journal for explicit cleanup, never hides the original error with automatic DROP.
 */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M3_BASELINE_TOOL",matches="true")
@SpringBootTest(classes=GasM3IsolatedBaselineToolTest.ToolContext.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class GasM3IsolatedBaselineToolTest
{
    @Configuration(proxyBeanMethods=false)
    static class ToolContext {
        @Bean(destroyMethod="close") DruidDataSource operatorConnection(
                @Value("${spring.datasource.druid.master.username}") String username,
                @Value("${spring.datasource.druid.master.password}") String password) {
            assertTrue(Set.of("CREATE","CLEANUP").contains(System.getenv("GAS_M3_BASELINE_ACTION")));
            assertNull(System.getProperty("gas.test.target.file"),"operator and runtime credentials must be separate");
            DruidDataSource ds=new DruidDataSource(); ds.setUrl(GasLocalTestTarget.url("ry"));
            ds.setUsername(username); ds.setPassword(password); ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
            ds.setInitialSize(0); ds.setMinIdle(0); ds.setMaxActive(1); ds.setConnectTimeout(5000); ds.setSocketTimeout(30000);
            return ds; // No connection is opened until the guarded operation method.
        }
    }
    @Autowired DruidDataSource master;
    private static final ObjectMapper JSON=new ObjectMapper();
    static class Resource {
        public String catalog,mode,state="PLANNED";
        public Resource() { }
        Resource(String catalog,String mode) {this.catalog=catalog;this.mode=mode;}
    }
    static class Journal {
        public String owner,username,password,state="CREATING",principal="PLANNED";
        public List<Resource> resources=new ArrayList<>();
        public List<String> failures=new ArrayList<>();
    }
    @Test void createOwnedBaselines() throws Exception {
        assertEquals("CREATE",System.getenv("GAS_M3_BASELINE_ACTION"));
        Path evidence=Files.createTempDirectory("gas-m3-owned-"); protectDirectory(evidence);
        Journal j=new Journal(); j.owner=UUID.randomUUID().toString().replace("-",""); j.username="gas_m3_"+j.owner.substring(0,16);
        byte[] random=new byte[36];new SecureRandom().nextBytes(random);
        j.password=Base64.getUrlEncoder().withoutPadding().encodeToString(random)+"aA9!";
        j.resources.add(new Resource("ry_m2_rehearsal_"+UUID.randomUUID().toString().replace("-",""),"LEGACY"));
        j.resources.add(new Resource("ry_m3_test_"+UUID.randomUUID().toString().replace("-",""),"ACTIVE"));
        persist(j,evidence);
        try(Connection c=master.getConnection()) {
            requireSource(c); requireProcessPrivilege(c); var before=snapshot(c);write(evidence.resolve("source-before.json"),before);
            Map<String,String> definitions=definitions(c);
            for(Resource r:j.resources) {
                assertEquals(0,count(c,"select count(*) from information_schema.schemata where schema_name=?",r.catalog));
                r.state="CREATE_STARTED";persist(j,evidence);
                execute(c,"create database `"+r.catalog+"` character set utf8mb4"); r.state="CREATED";persist(j,evidence);
                execute(c,"create table `"+r.catalog+"`._m3_test_owner(owner_token char(32) not null primary key,baseline_kind varchar(16) not null,test_username varchar(32) not null) engine=InnoDB");
                update(c,"insert into `"+r.catalog+"`._m3_test_owner values(?,?,?)",j.owner,r.mode,j.username);
                r.state="OWNED";persist(j,evidence);
                for(var definition:definitions.entrySet()) {
                    String ddl=definition.getValue().replaceFirst("CREATE TABLE `"+definition.getKey()+"`","CREATE TABLE `"+r.catalog+"`.`"+definition.getKey()+"`");
                    assertTrue(ddl.startsWith("CREATE TABLE `"+r.catalog+"`."));execute(c,ddl);
                }
                if(!definitions.containsKey("gas_redeem_verification")) {
                    String ddl=Files.readString(Path.of("..","sql","gas_m3_verification_upgrade.sql")).replaceAll("(?m)^\\s*--.*$","").trim();
                    assertTrue(ddl.startsWith("create table gas_redeem_verification ("));
                    execute(c,ddl.replaceFirst("create table gas_redeem_verification","create table `"+r.catalog+"`.gas_redeem_verification"));
                }
                copyPublic(c,r.catalog,"sys_role","role_id,role_name,role_key,role_sort,data_scope,status,del_flag");
                copyPublic(c,r.catalog,"sys_menu","menu_id,menu_name,parent_id,order_num,url,target,menu_type,visible,is_refresh,perms,icon");
                copyPublic(c,r.catalog,"sys_role_menu","role_id,menu_id");
                if(r.mode.equals("ACTIVE")) update(c,"insert into `"+r.catalog+"`.gas_inventory_accounting_migration(migration_key,target_version,stage,legacy_ledger_max_id,manifest_sha256,operator,prepared_at,verified_at,activated_at) values('M2_ACCOUNTING_V2',2,'ACTIVE',0,?,'TEST_ONLY_M3_NOT_A_MIGRATION',sysdate(6),sysdate(6),sysdate(6))",sha("TEST_ONLY:"+r.catalog+":"+j.owner));
                for(String table:List.of("sys_user","gas_member","gas_staff_binding","gas_order","gas_pay_txn")) assertEquals(0,count(c,"select count(*) from `"+r.catalog+"`.`"+table+"`"));
            }
            j.principal="CREATE_STARTED";persist(j,evidence);
            try(var s=c.prepareStatement("create user '"+j.username+"'@'127.0.0.1' identified by ? attribute ?")) {
                s.setString(1,j.password);s.setString(2,JSON.writeValueAsString(Map.of("gasM3Owner",j.owner)));
                try{s.execute();}catch(SQLException e){throw new IllegalStateException("PRIVATE_ACCOUNT_CREATE_FAILED "+safe(e));}
            }
            j.principal="CONFIRMED";persist(j,evidence);
            for(Resource r:j.resources) {
                Set<String> tables=new TreeSet<>(definitions.keySet());tables.add("gas_redeem_verification");tables.add("_m3_test_owner");
                for(String table:tables) {
                    String grants=Set.of("_m3_test_owner","gas_inventory_accounting_migration").contains(table)?"select":"select,insert,update,delete";
                    execute(c,"grant "+grants+" on `"+r.catalog+"`.`"+table+"` to '"+j.username+"'@'127.0.0.1'");
                }
                try(Connection probe=DriverManager.getConnection(GasLocalTestTarget.url(r.catalog),j.username,j.password)) {
                    assertEquals(r.catalog,probe.getCatalog());
                    try(var s=probe.createStatement();var rows=s.executeQuery("select current_user()")) {assertTrue(rows.next());assertEquals(j.username+"@127.0.0.1",rows.getString(1));}
                    SQLException denied=assertThrows(SQLException.class,()->{try(var s=probe.createStatement()){s.executeQuery("select migration_key from ry.gas_inventory_accounting_migration limit 0");}});
                    assertTrue(Set.of(1044,1142).contains(denied.getErrorCode()),"source access must be privilege-denied");
                }
                r.state="READY";persist(j,evidence);
            }
            verifyLiveFenceBeforePublishing(c,j,evidence);
            var after=snapshot(c);write(evidence.resolve("source-after.json"),after);assertEquals(before,after,"approved source report changed");
            for(Resource r:j.resources) write(evidence.resolve(r.mode.toLowerCase(Locale.ROOT)+".target.json"),Map.of(
                "catalog",r.catalog,"mode",r.mode,"owner",j.owner,"username",j.username,"password",j.password,"fixtureOnly",true,"journalFile",evidence.resolve("journal.json").toString()));
            j.state="READY";persist(j,evidence);
            System.out.println("M3 private baseline receipt: "+evidence.resolve("public.json"));
        } catch(Exception|AssertionError original) {
            j.state="CREATE_FAILED";j.failures.add("CREATE:"+safe(original));
            try{persist(j,evidence);}catch(Exception report){original.addSuppressed(new IllegalStateException("Cannot persist residual resource journal"));}
            System.out.println("M3 creation stopped; owned/uncertain resources retained: "+evidence.resolve("public.json"));
            throw original;
        }
    }
    /** Before any runtime target is published: prove existing sessions block DROP and new logins are fenced.
     * The deliberate probe's own connection is closed normally; no KILL or unrelated account is involved.
     */
    private static void verifyLiveFenceBeforePublishing(Connection c,Journal j,Path evidence) throws Exception {
        int previousFailures=j.failures.size();
        try(Connection probe=DriverManager.getConnection(GasLocalTestTarget.url(j.resources.get(0).catalog),j.username,j.password)) {
            assertThrows(IllegalStateException.class,()->cleanupResources(c,j,evidence));
            assertEquals("LOCKED",j.principal);
            for(Resource r:j.resources) {assertEquals(1,count(c,"select count(*) from information_schema.schemata where schema_name=?",r.catalog));verifyOwner(c,r,j);}
            SQLException lockedLogin=assertThrows(SQLException.class,()->{
                try(Connection unexpected=DriverManager.getConnection(GasLocalTestTarget.url(j.resources.get(0).catalog),j.username,j.password)) {fail("locked test principal accepted a new login");}
            });
            assertEquals(3118,lockedLogin.getErrorCode(),"MySQL must reject locked-account login");
            assertEquals(1,count(probe,"select 1"),"existing owned session must not be killed");
        }
        assertEquals(0,count(c,"select count(*) from information_schema.processlist where user=?",j.username));
        verifyPrincipalOwner(c,j);
        // Unlock is allowed only here, during CREATE, before credentials become a READY runtime target.
        execute(c,"alter user '"+j.username+"'@'127.0.0.1' account unlock");j.principal="CONFIRMED";j.state="CREATING";
        for(int i=previousFailures;i<j.failures.size();i++)j.failures.set(i,"EXPECTED_FENCE_PROBE:"+j.failures.get(i));
        persist(j,evidence);
        write(evidence.resolve("fence-probe.json"),Map.of("existingConnectionBlockedDrop",true,"newLoginRejected",true,"existingConnectionNotKilled",true,"ownedSchemasPreserved",true,"sourceAccessDeniedByRuntimeAccount",true));
    }
    @Test void cleanupOwnedBaselines() throws Exception {
        assertEquals("CLEANUP",System.getenv("GAS_M3_BASELINE_ACTION"));
        Path receipt=Path.of(Objects.requireNonNull(System.getProperty("gas.m3.receipt.file"))).toAbsolutePath().normalize();
        assertEquals("public.json",receipt.getFileName().toString());
        Path evidence=receipt.getParent();assertTrue(evidence.getFileName().toString().matches("gas-m3-owned-[0-9]+"));
        assertFalse(Files.isSymbolicLink(evidence));assertTrue(evidence.toRealPath().startsWith(Path.of(System.getProperty("java.io.tmpdir")).toRealPath()));
        assertFalse(Files.isSymbolicLink(evidence.resolve("journal.json")));
        Journal j;
        try{j=JSON.readValue(Files.readString(evidence.resolve("journal.json")),Journal.class);}
        catch(Exception e){throw new IllegalStateException("Owned journal rejected");}
        try(Connection c=master.getConnection()) {
            requireSource(c);var before=snapshot(c);
            cleanupResources(c,j,evidence);
            var after=snapshot(c);write(evidence.resolve("cleanup-source-after.json"),after);assertEquals(before,after,"approved source report changed during cleanup");
            write(evidence.resolve("cleanup.json"),Map.of("stage",j.state,"approvedSourceReportEqual",true,"schemas",j.resources.stream().map(r->r.catalog).toList()));
            System.out.println("M3 private cleanup receipt: "+evidence.resolve("cleanup.json"));
        }
    }
    /** Also exercised with fake JDBC in pure guard tests. Never kills sessions or falls back to prefix cleanup. */
    static void cleanupResources(Connection c,Journal j,Path evidence) throws Exception {
        validate(j);j.state="CLEANING";persist(j,evidence);
        List<String> errors=new ArrayList<>();
        for(Resource r:j.resources) try {
            long exists=count(c,"select count(*) from information_schema.schemata where schema_name=?",r.catalog);
            if(exists==0 && Set.of("PLANNED","CREATE_STARTED","DROP_STARTED","DROPPED","NOT_CREATED").contains(r.state)) {
                r.state=Set.of("DROP_STARTED","DROPPED").contains(r.state)?"DROPPED":"NOT_CREATED";continue;
            }
            assertEquals(1,exists,"unexpected missing private resource");
            assertFalse(Set.of("DROPPED","NOT_CREATED").contains(r.state),"private name unexpectedly reused");
            verifyOwner(c,r,j); // Missing owner means preserve/report, never reconstruct it here.
        } catch(Exception|AssertionError e){errors.add("OWNER:"+r.catalog+":"+safe(e));}
        try { requireProcessPrivilege(c); }
        catch(Exception|AssertionError e){errors.add("VISIBILITY:"+safe(e));}
        if(!errors.isEmpty()){stop(j,evidence,errors);return;}
        long principalExists=count(c,"select count(*) from information_schema.user_attributes where user=? and host='127.0.0.1'",j.username);
        if(principalExists==1) try { verifyPrincipalOwner(c,j); }
        catch(Exception|AssertionError e){errors.add("ACCOUNT_OWNER:"+safe(e));}
        if(Set.of("PLANNED","CREATE_STARTED").contains(j.principal)) {
            if(principalExists==0)j.principal="NOT_CREATED";else errors.add("PRINCIPAL_CREATE_OUTCOME_UNPROVEN");
        } else if(Set.of("DROPPED","NOT_CREATED").contains(j.principal)) {
            if(principalExists!=0)errors.add("PRINCIPAL_NAME_REUSED");
        } else if(principalExists==0 && "DROP_STARTED".equals(j.principal))j.principal="DROPPED";
        else if(principalExists!=1)errors.add("PRINCIPAL_MISSING_UNEXPECTEDLY");
        if(!errors.isEmpty()){stop(j,evidence,errors);return;}
        try {
            requireProcessPrivilege(c);
            if(principalExists==1) {
                j.principal="LOCK_STARTED";persist(j,evidence);
                execute(c,"alter user '"+j.username+"'@'127.0.0.1' account lock");
                j.principal="LOCKED";persist(j,evidence); // Prevent every new runtime login BEFORE observing existing sessions.
            }
            assertEquals(0,count(c,"select count(*) from information_schema.processlist where id<>connection_id() and (user=? or db in (?,?))",j.username,j.resources.get(0).catalog,j.resources.get(1).catalog),"owned test connections remain; leave account locked, never kill");
        } catch(Exception|AssertionError e){stop(j,evidence,List.of("FENCE:"+safe(e)));return;}
        for(Resource r:j.resources) {
            if(Set.of("DROPPED","NOT_CREATED").contains(r.state))continue;
            try {
                verifyOwner(c,r,j);r.state="DROP_STARTED";persist(j,evidence);
                execute(c,"drop database `"+r.catalog+"`");r.state="DROPPED";persist(j,evidence);
            } catch(Exception|AssertionError e){errors.add("DROP:"+r.catalog+":"+safe(e));}
        }
        if(!errors.isEmpty()){stop(j,evidence,errors);return;}
        if(!Set.of("DROPPED","NOT_CREATED").contains(j.principal)) try {
            verifyPrincipalOwner(c,j);
            j.principal="DROP_STARTED";persist(j,evidence);execute(c,"drop user '"+j.username+"'@'127.0.0.1'");j.principal="DROPPED";persist(j,evidence);
        } catch(Exception|AssertionError e){stop(j,evidence,List.of("DROP_PRINCIPAL:"+safe(e)));return;}
        j.password=null;j.state="CLEANED";persist(j,evidence);
        // Fixed derived paths, never arbitrary deletion paths taken from receipt contents.
        for(String name:List.of("legacy.target.json","active.target.json")) Files.deleteIfExists(evidence.resolve(name));
    }
    static void validate(Journal j) {
        assertNotNull(j);assertTrue(j.owner!=null && j.owner.matches("[0-9a-f]{32}"));
        assertEquals("gas_m3_"+j.owner.substring(0,16),j.username);assertEquals(2,j.resources.size());
        assertEquals(Set.of("LEGACY","ACTIVE"),new HashSet<>(j.resources.stream().map(r->r.mode).toList()));
        for(Resource r:j.resources) {
            String prefix=r.mode.equals("LEGACY")?"ry_m2_rehearsal_":"ry_m3_test_";
            assertTrue(r.catalog!=null && r.catalog.matches(prefix+"[0-9a-f]{32}"));
            assertTrue(Set.of("PLANNED","CREATE_STARTED","CREATED","OWNED","READY","DROP_STARTED","DROPPED","NOT_CREATED").contains(r.state));
        }
        assertTrue(Set.of("PLANNED","CREATE_STARTED","CONFIRMED","LOCK_STARTED","LOCKED","DROP_STARTED","DROPPED","NOT_CREATED").contains(j.principal));
    }
    static void requireProcessPrivilege(Connection c) throws Exception {
        boolean visible=false,accountsVisible=false;
        try(var s=c.createStatement();var r=s.executeQuery("show grants for current_user()")) {
            while(r.next()) {
                String grant=r.getString(1).toUpperCase(Locale.ROOT).replace("`","");
                int on=grant.indexOf(" ON ");if(on<0)continue;
                String privileges=grant.substring(0,on);boolean all=privileges.equals("GRANT ALL PRIVILEGES");
                visible|=grant.contains(" ON *.* ") && (all || privileges.matches(".*\\bPROCESS\\b.*"));
                accountsVisible|=(grant.contains(" ON *.* ") || grant.contains(" ON MYSQL.* ") || grant.contains(" ON MYSQL.USER "))
                        && (all || privileges.matches(".*\\bSELECT\\b.*"));
            }
        }
        assertTrue(visible && accountsVisible,"explicit PROCESS and mysql.user SELECT visibility are required; partial visibility is unsafe");
    }
    private static void verifyPrincipalOwner(Connection c,Journal j) throws Exception {
        try(var s=c.prepareStatement("select json_unquote(json_extract(attribute,'$.gasM3Owner')) from information_schema.user_attributes where user=? and host='127.0.0.1'")) {
            s.setString(1,j.username);
            try(var r=s.executeQuery()){assertTrue(r.next());assertTrue(j.owner.equals(r.getString(1)),"private principal owner mismatch");assertFalse(r.next());}
        }
    }
    private static void verifyOwner(Connection c,Resource r,Journal j) throws Exception {
        try(var s=c.createStatement();var rows=s.executeQuery("select owner_token,baseline_kind,test_username from `"+r.catalog+"`._m3_test_owner")) {
            assertTrue(rows.next());assertTrue(j.owner.equals(rows.getString(1)),"owner mismatch");assertEquals(r.mode,rows.getString(2));assertEquals(j.username,rows.getString(3));assertFalse(rows.next());
        }
    }
    private static void stop(Journal j,Path directory,List<String> errors) throws Exception {
        j.state="CLEANUP_BLOCKED";j.failures.addAll(errors);persist(j,directory);
        throw new IllegalStateException("Private cleanup blocked; exact residual journal retained");
    }
    static void persist(Journal j,Path directory) throws Exception {
        write(directory.resolve("journal.json"),j);
        List<Map<String,Object>> targets=new ArrayList<>();
        for(Resource r:j.resources)targets.add(Map.of("catalog",r.catalog,"mode",r.mode,"state",r.state,"targetFile",directory.resolve(r.mode.toLowerCase(Locale.ROOT)+".target.json").toString()));
        write(directory.resolve("public.json"),Map.of("stage",j.state,"fixtureOnly",true,"ownerSha256",sha(j.owner),"username",j.username,"principal",j.principal,"targets",targets,"failures",j.failures,
                "sourceReportScope","schema hashes, row counts, approved accounting fields, identity primary keys and ACTIVE receipt; NOT all fields or an identity backup"));
    }
    private static void copyPublic(Connection c,String schema,String table,String columns) throws Exception {execute(c,"insert into `"+schema+"`.`"+table+"`("+columns+") select "+columns+" from ry.`"+table+"`");}
    private static int update(Connection c,String sql,Object... args) throws Exception {try(var s=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);return s.executeUpdate();}}
    private static void execute(Connection c,String sql) throws Exception {try(var s=c.createStatement()){s.setQueryTimeout(30);s.execute(sql);}}
    private static String safe(Throwable e) {return e instanceof SQLException s?"SQLState="+s.getSQLState()+",code="+s.getErrorCode():e.getClass().getSimpleName();}
    private static void write(Path path,Object value) throws Exception {
        Path temporary=Files.createTempFile(path.getParent(),".write-",".tmp");
        try {
            Files.writeString(temporary,JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));
            // No non-atomic fallback: unsupported filesystems fail before the first DB connection.
            Files.move(temporary,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {Files.deleteIfExists(temporary);}
    }
    private static void protectDirectory(Path path) throws Exception {
        if(Files.getFileAttributeView(path,PosixFileAttributeView.class)!=null)Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rwx------"));
        else {
            AclFileAttributeView acl=Files.getFileAttributeView(path,AclFileAttributeView.class);assertNotNull(acl,"owner-only access required");
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(Files.getOwner(path)).setPermissions(EnumSet.allOf(AclEntryPermission.class)).setFlags(AclEntryFlag.FILE_INHERIT,AclEntryFlag.DIRECTORY_INHERIT).build()));
        }
    }
}
