package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.anyString;
import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import com.ruoyi.gas.GasM4IsolationGate.*;

/** JDBC stand-ins only. No driver connection or real SQL. */
class GasM4JdbcGateRegressionTest {
    static class Fixture implements AutoCloseable {
        final GasM4IsolationGate gate=new GasM4IsolationGate(GasM4OwnedJdbc.OWNER);
        final Instant start=Instant.parse("2026-01-01T00:00:00Z");
        final AtomicReference<Instant> now=new AtomicReference<>(start);
        final Approval approval=new Approval(gate.fingerprint(),start,start.plusSeconds(3600));
        final List<GasM4FixtureSchema.Ddl> ddl=GasM4FixtureSchema.load(Path.of("..","sql"));
        final List<String> sql=new ArrayList<>();
        List<List<String>> base=List.of(),view=List.of();
        List<String> adminGrants=List.of("GRANT ALL PRIVILEGES ON *.* TO operator@localhost");
        String mandatory="",runtimeMandatory="";
        boolean expireOnOpen,denyBase;
        final Connection root=connection(false);
        final GasM4OwnedJdbc operations=new GasM4OwnedJdbc(gate,approval,()->{if(expireOnOpen)now.set(approval.expiresAt());return root;},ddl,now::get);
        Fixture()throws Exception { }
        Connection connection(boolean runtime)throws SQLException {
            Connection c=mock(Connection.class);DatabaseMetaData metadata=mock(DatabaseMetaData.class);
            when(c.getMetaData()).thenReturn(metadata);
            Target t=gate.target(Lane.TEST);
            when(metadata.getURL()).thenReturn(runtime?gate.runtimeUrl(t):GasM4OwnedJdbc.OPERATOR_URL);
            when(c.getCatalog()).thenReturn(runtime?t.catalog():null);
            when(c.prepareStatement(anyString())).thenAnswer(invocation->{
                String statement=invocation.getArgument(0);sql.add(statement);
                PreparedStatement s=mock(PreparedStatement.class);
                when(s.executeQuery()).thenAnswer(call->{
                    if(statement.startsWith("select @@server_uuid"))return rows(List.of(List.of("12345678-1234-1234-1234-123456789012","8.0.36","0","0","",mandatory)));
                    if(statement.startsWith("select current_user()"))return rows(List.of(List.of(t.username()+"@127.0.0.1","12345678-1234-1234-1234-123456789012","NONE",runtimeMandatory)));
                    if(statement.equals("show grants for current_user()"))return rows((runtime?runtimeGrants():adminGrants).stream().map(List::of).toList());
                    if(statement.startsWith("select user,host,account_locked from mysql.user")){if(denyBase)throw new SQLException("fixture denied","42000",1142);return rows(base);}
                    if(statement.startsWith("select user,host from information_schema.user_attributes"))return rows(view);
                    if(statement.startsWith("select count(*) from mysql.user"))return rows(List.of(List.of(String.valueOf(base.size()))));
                    throw new AssertionError("Unexpected query shape in offline fixture");
                });
                when(s.executeUpdate()).thenThrow(new AssertionError("No mutation is allowed in these fixtures"));return s;
            });return c;
        }
        List<String> runtimeGrants() {
            String to=" TO `"+gate.target(Lane.TEST).username()+"`@`127.0.0.1`";List<String> result=new ArrayList<>();result.add("GRANT USAGE ON *.*"+to);
            Set<String> names=new TreeSet<>();for(var d:ddl)if(d.create())names.add(d.table());names.add(GasM4IsolationGate.OWNER_TABLE);
            for(String name:names)result.add("GRANT "+(Set.of(GasM4IsolationGate.OWNER_TABLE,"gas_inventory_accounting_migration").contains(name)?"SELECT":"SELECT, INSERT, UPDATE, DELETE")+" ON `"+gate.target(Lane.TEST).catalog()+"`.`"+name+"`"+to);
            return result;
        }
        static ResultSet rows(List<List<String>> data)throws SQLException {
            ResultSet r=mock(ResultSet.class);ResultSetMetaData metadata=mock(ResultSetMetaData.class);AtomicInteger index=new AtomicInteger(-1);
            when(r.next()).thenAnswer(call->index.incrementAndGet()<data.size());when(r.getMetaData()).thenReturn(metadata);
            when(metadata.getColumnCount()).thenReturn(data.isEmpty()?0:data.get(0).size());
            when(r.getString(anyInt())).thenAnswer(call->data.get(index.get()).get((Integer)call.getArgument(0)-1));return r;
        }
        @Override public void close(){operations.close();}
    }
    @Test void connectionCrossingWindowReturnsWithoutAnySql()throws Exception {
        try(var f=new Fixture()) {
            f.expireOnOpen=true;assertThrows(IllegalStateException.class,f.operations::verifyInstanceAndVisibility);
            assertTrue(f.sql.isEmpty());verify(f.root,never()).prepareStatement(anyString());
        }
    }
    @Test void rootMandatoryRolesRejectBeforeGrantInspectionOrNamePreflight()throws Exception {
        try(var f=new Fixture()) {
            f.mandatory="`inherited_role`@`%`";
            assertThrows(IllegalStateException.class,f.operations::verifyInstanceAndVisibility);
            assertEquals(1,f.sql.size());assertTrue(f.sql.get(0).startsWith("select @@server_uuid"));
        }
    }
    @Test void inactiveMandatoryRoleRejectsDespiteExactlyMatchingExplicitRuntimeGrants()throws Exception {
        try(var f=new Fixture()) {
            f.operations.verifyInstanceAndVisibility();Connection runtime=f.connection(true);
            f.operations.verifyGrants(runtime,f.gate.target(Lane.TEST)); // Positive control: same exact explicit grants.
            f.runtimeMandatory="`inherited_role`@`%`";int before=f.sql.size();
            assertThrows(IllegalStateException.class,()->f.operations.verifyGrants(runtime,f.gate.target(Lane.TEST)));
            assertEquals(before+1,f.sql.size()); // Only current_user/role/mandatory_roles check, no accepting SHOW GRANTS.
        }
    }
    @Test void partialRevokeCannotBeAddedBackByGlobalSelectText()throws Exception {
        try(var f=new Fixture()) {
            f.adminGrants=List.of("GRANT SELECT, PROCESS ON *.* TO operator@localhost","REVOKE SELECT ON `mysql`.* FROM operator@localhost");
            assertThrows(IllegalStateException.class,f.operations::verifyInstanceAndVisibility);
            assertFalse(f.sql.stream().anyMatch(s->s.startsWith("select user,host")));
        }
    }
    @Test void columnSelectCannotMasqueradeAsFullMetadataGrant()throws Exception {
        try(var f=new Fixture()) {
            f.adminGrants=List.of("GRANT PROCESS ON *.* TO operator@localhost","GRANT SELECT (User, Host) ON `mysql`.`user` TO operator@localhost");
            assertThrows(IllegalStateException.class,f.operations::verifyInstanceAndVisibility);
        }
    }
    @Test void actualBaseTableAccessIsRequiredEvenWhenGrantTextLooksSufficient()throws Exception {
        try(var f=new Fixture()) {
            f.denyBase=true;assertThrows(SQLException.class,f.operations::verifyInstanceAndVisibility);
            assertTrue(f.sql.stream().anyMatch(s->s.startsWith("select user,host,account_locked from mysql.user")));
            assertFalse(f.sql.stream().anyMatch(s->s.startsWith("select user,host from information_schema")));
        }
    }
    @Test void hiddenExistingAccountBlocksBeforeLifecycleCanMutate()throws Exception {
        try(var f=new Fixture()) {
            f.base=List.of(List.of(f.gate.target(Lane.TEST).username(),"127.0.0.1","N"));f.view=List.of();
            var lifecycle=new GasM4IsolationLifecycle(f.gate,f.approval,f.now::get,snapshot->{},f.operations);
            assertThrows(IllegalStateException.class,lifecycle::create);
            assertEquals(GasM4IsolationLifecycle.Phase.STOPPED,lifecycle.snapshot().phase());
            assertTrue(lifecycle.snapshot().schemas().values().stream().allMatch(s->s==GasM4IsolationLifecycle.State.PLANNED));
            assertFalse(f.operations.accountAbsent(f.gate.target(Lane.TEST)),"Existence comes from the unfiltered base table, never the hidden view");
        }
    }
    @Test void matchingNonSensitiveMetadataPassesWithoutReadingAuthenticationColumns()throws Exception {
        try(var f=new Fixture()) {
            String user=f.gate.target(Lane.TEST).username();f.base=List.of(List.of(user,"127.0.0.1","N"));f.view=List.of(List.of(user,"127.0.0.1"));
            f.operations.verifyInstanceAndVisibility();assertFalse(f.operations.accountAbsent(f.gate.target(Lane.TEST)));
            assertTrue(f.sql.stream().noneMatch(s->s.contains("authentication_string") || s.contains("password")));
        }
    }
    @Test void orderAndTransactionSlotProbeInputsAreIndependentlyVariable()throws Exception {
        try(var f=new Fixture()) {
            Target t=f.gate.target(Lane.TEST);
            String order=f.operations.refund(t,"M4_ORDER",1,3,"b".repeat(32));
            String txn=f.operations.refund(t,"M4_TXN",3,1,"c".repeat(32));
            assertTrue(order.contains("values('M4_ORDER',1,3,10,"));assertTrue(txn.contains("values('M4_TXN',3,1,10,"));
            assertThrows(IllegalStateException.class,()->f.operations.refund(t,"M4_BAD",1,0,"d".repeat(32)));
            assertTrue(f.sql.isEmpty());
        }
    }
}
