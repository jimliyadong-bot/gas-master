package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import com.ruoyi.gas.GasM3IsolatedBaselineToolTest.Journal;
import com.ruoyi.gas.GasM3IsolatedBaselineToolTest.Resource;

/** Fake JDBC policy tests only. No application context, credentials, network or database. */
class GasM3BaselineGuardTest
{
    Path directory;
    Connection connection;
    Journal journal;
    final List<String> writes=new ArrayList<>();
    final Set<String> existing=new HashSet<>();
    boolean fullVisibility=true,accountExists=true,locked=false,missingOwner=false;
    String rowOwner="a".repeat(32),principalOwner="a".repeat(32);
    int sessions=0,failSecondDrop=0;
    @BeforeEach void setup() throws Exception {
        directory=Files.createTempDirectory("gas-m3-guard-");
        journal=new Journal();journal.owner="a".repeat(32);journal.username="gas_m3_"+"a".repeat(16);
        journal.password="not-a-real-credential";journal.state="READY";journal.principal="CONFIRMED";
        journal.resources.add(new Resource("ry_m2_rehearsal_"+"b".repeat(32),"LEGACY"));
        journal.resources.add(new Resource("ry_m3_test_"+"c".repeat(32),"ACTIVE"));
        for(Resource r:journal.resources){r.state="READY";existing.add(r.catalog);}
        connection=mock(Connection.class);
        when(connection.createStatement()).thenAnswer(call->{
            Statement s=mock(Statement.class);
            when(s.executeQuery(anyString())).thenAnswer(q->{
                String sql=q.getArgument(0);
                if(sql.startsWith("show grants"))return rows(new String[]{fullVisibility?"GRANT ALL PRIVILEGES ON *.* TO 'operator'@'localhost'":"GRANT USAGE ON *.* TO 'operator'@'localhost'"});
                if(sql.startsWith("select owner_token")) {
                    if(missingOwner)throw new SQLException("missing owner","42S02",1146);
                    String mode=sql.contains("ry_m2_rehearsal_")?"LEGACY":"ACTIVE";
                    return rows(new String[]{rowOwner,mode,journal.username});
                }
                throw new AssertionError("unexpected fake query");
            });
            when(s.execute(anyString())).thenAnswer(q->{
                String sql=q.getArgument(0);writes.add(sql);
                if(sql.startsWith("alter user ")) {locked=true;return false;}
                if(sql.startsWith("drop database ")) {
                    assertTrue(locked,"must fence new runtime connections before DROP");
                    String schema=journal.resources.stream().map(r->r.catalog).filter(sql::contains).findFirst().orElseThrow();
                    if(schema.contains("m3_test") && failSecondDrop-- > 0)throw new SQLException("injected drop failure","HY000",12345);
                    assertTrue(existing.remove(schema));return false;
                }
                if(sql.startsWith("drop user ")) {assertTrue(existing.isEmpty());accountExists=false;return false;}
                throw new AssertionError("unexpected fake mutation");
            });return s;
        });
        when(connection.prepareStatement(anyString())).thenAnswer(call->{
            String sql=call.getArgument(0);Map<Integer,Object> args=new HashMap<>();PreparedStatement s=mock(PreparedStatement.class);
            doAnswer(a->{args.put(a.getArgument(0),a.getArgument(1));return null;}).when(s).setObject(anyInt(),any());
            doAnswer(a->{args.put(a.getArgument(0),a.getArgument(1));return null;}).when(s).setString(anyInt(),anyString());
            when(s.executeQuery()).thenAnswer(q->{
                if(sql.contains("information_schema.schemata"))return rows(new String[]{existing.contains(args.get(1))?"1":"0"});
                if(sql.startsWith("select json_unquote"))return accountExists?rows(new String[]{principalOwner}):rows();
                if(sql.contains("information_schema.user_attributes"))return rows(new String[]{accountExists?"1":"0"});
                if(sql.contains("information_schema.processlist")) {
                    assertTrue(!accountExists || locked,"session observation must happen after account lock");
                    return rows(new String[]{String.valueOf(sessions)});
                }
                throw new AssertionError("unexpected fake prepared query");
            });return s;
        });
    }
    @AfterEach void cleanupFiles() throws Exception {
        if(directory!=null)try(var paths=Files.walk(directory)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}
    }
    private ResultSet rows(String[]... values) throws Exception {
        ResultSet r=mock(ResultSet.class);AtomicInteger index=new AtomicInteger(-1);
        when(r.next()).thenAnswer(call->index.incrementAndGet()<values.length);
        when(r.getString(anyInt())).thenAnswer(call->values[index.get()][(int)call.getArgument(0)-1]);
        when(r.getLong(anyInt())).thenAnswer(call->Long.parseLong(values[index.get()][(int)call.getArgument(0)-1]));return r;
    }
    private void cleanup() throws Exception {GasM3IsolatedBaselineToolTest.cleanupResources(connection,journal,directory);}
    @Test void wrongCatalogIsRejectedBeforeAnySql() {
        journal.resources.get(0).catalog="ry";
        assertThrows(AssertionError.class,this::cleanup);verifyNoInteractions(connection);
    }
    @Test void wrongOwnerPreservesEveryResourceAndWritesResidualReceipt() throws Exception {
        rowOwner="d".repeat(32);assertThrows(IllegalStateException.class,this::cleanup);
        assertTrue(writes.isEmpty());assertEquals(2,existing.size());assertEquals("CLEANUP_BLOCKED",journal.state);
        assertTrue(Files.readString(directory.resolve("public.json")).contains("OWNER:"));
        assertFalse(Files.readString(directory.resolve("public.json")).contains(journal.password));
    }
    @Test void missingOwnerAfterCreateIsReportedNotReconstructedOrDropped() {
        journal.resources.get(0).state="CREATED";missingOwner=true;
        assertThrows(IllegalStateException.class,this::cleanup);assertTrue(writes.isEmpty());assertEquals(2,existing.size());
    }
    @Test void incompleteProcessVisibilityCannotMasqueradeAsZeroConnections() {
        fullVisibility=false;assertThrows(IllegalStateException.class,this::cleanup);assertTrue(writes.isEmpty());
    }
    @Test void existingConnectionsBlockDropsButKeepNewConnectionsFenced() throws Exception {
        sessions=1;assertThrows(IllegalStateException.class,this::cleanup);
        assertTrue(locked);assertEquals(1,writes.size());assertTrue(writes.get(0).startsWith("alter user "));
        assertEquals(2,existing.size());assertEquals("LOCKED",journal.principal);
        sessions=0;cleanup();assertEquals("CLEANED",journal.state);assertFalse(accountExists);
    }
    @Test void partialDropHasDurableStateAndCanBeSafelyResumed() throws Exception {
        failSecondDrop=1;assertThrows(IllegalStateException.class,this::cleanup);
        assertEquals("DROPPED",journal.resources.get(0).state);assertEquals("DROP_STARTED",journal.resources.get(1).state);
        assertTrue(accountExists);assertTrue(locked);assertEquals(1,existing.size());
        cleanup();assertEquals("CLEANED",journal.state);assertTrue(existing.isEmpty());assertFalse(accountExists);assertNull(journal.password);
        long firstDrops=writes.stream().filter(s->s.startsWith("drop database") && s.contains("m2_rehearsal")).count();assertEquals(1,firstDrops);
        cleanup();assertEquals(1,writes.stream().filter(s->s.startsWith("drop user")).count());
    }
    @Test void accountWithDifferentOwnerCannotBeLockedOrDropped() {
        principalOwner="d".repeat(32);assertThrows(IllegalStateException.class,this::cleanup);assertTrue(writes.isEmpty());
    }
    @Test void recreatedDatabaseNameIsNotSilentlyAdopted() {
        journal.resources.get(0).state="DROPPED";assertThrows(IllegalStateException.class,this::cleanup);assertTrue(writes.isEmpty());
    }
    @Test void recreatedAccountNameIsNotSilentlyAdopted() {
        journal.principal="DROPPED";assertThrows(IllegalStateException.class,this::cleanup);assertTrue(writes.isEmpty());
    }
    @Test void operatorBootstrapHasOnlyExplicitNonScanningConfiguration() {
        var boot=GasM3IsolatedBaselineToolTest.class.getAnnotation(org.springframework.boot.test.context.SpringBootTest.class);
        assertArrayEquals(new Class<?>[]{GasM3IsolatedBaselineToolTest.ToolContext.class},boot.classes());
        assertNull(GasM3IsolatedBaselineToolTest.ToolContext.class.getAnnotation(org.springframework.context.annotation.ComponentScan.class));
        assertNull(GasM3IsolatedBaselineToolTest.ToolContext.class.getAnnotation(org.springframework.boot.autoconfigure.EnableAutoConfiguration.class));
    }
}
