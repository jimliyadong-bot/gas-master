package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Create-path protocol tests with an injected fake connector, never DriverManager/MySQL. */
class GasM3RestoreCreateTest
{
    @Test void grantsOnlyNineteenNamedTablesAndReadOnlyOwner() throws Exception {
        Model m=new Model();Connection result=m.create(s->{});assertSame(m.restore,result);
        List<String> grants=m.writes.stream().filter(s->s.startsWith("grant ")).toList();assertEquals(20,grants.size());
        for(String table:GasM3RestoreResources.TABLES)assertTrue(grants.contains(m.grant("create,insert,select",table)));
        assertTrue(grants.contains(m.grant("create,insert,select","gas_redeem_verification")));
        assertTrue(grants.contains("grant select on `"+m.state.schema+"`."+GasM3RestoreResources.OWNER_TABLE+" to '"+m.state.account+"'@'127.0.0.1'"));
        assertTrue(grants.stream().noneMatch(s->s.contains(" on *.*") || s.contains(" on `ry`.") || s.contains("grant option")));
        assertEquals("GRANTED",m.state.accountState);verify(m.restore,never()).close();result.close();
    }
    @Test void checkpointBeforeDatabaseCreateStopsAllWrites() throws Exception {
        Model m=new Model();assertThrows(java.io.IOException.class,()->m.create(s->{if(s.databaseState.equals("CREATE_STARTED"))throw new java.io.IOException("checkpoint");}));assertTrue(m.writes.isEmpty());
    }
    @Test void checkpointBeforeAccountCreateDoesNotCreateAccount() throws Exception {
        Model m=new Model();assertThrows(java.io.IOException.class,()->m.create(s->{if(s.accountState.equals("CREATE_STARTED"))throw new java.io.IOException("checkpoint");}));assertTrue(m.database);assertFalse(m.account);assertFalse(m.connected);
    }
    @Test void checkpointBeforeGrantsStopsAuthorization() throws Exception {
        Model m=new Model();assertThrows(java.io.IOException.class,()->m.create(s->{if(s.accountState.equals("OWNED"))throw new java.io.IOException("checkpoint");}));assertTrue(m.account);assertTrue(m.writes.stream().noneMatch(s->s.startsWith("grant ")));assertFalse(m.connected);
    }
    @Test void checkpointBeforeUnlockStopsLogin() throws Exception {
        Model m=new Model();assertThrows(java.io.IOException.class,()->m.create(s->{if(s.accountState.equals("GRANTED"))throw new java.io.IOException("checkpoint");}));assertFalse(m.unlocked);assertFalse(m.connected);
    }
    @Test void failedDatabaseCreationRetainsStartedState() throws Exception {
        Model m=new Model();m.failPrefix="create database";assertThrows(SQLException.class,()->m.create(s->{}));assertEquals("CREATE_STARTED",m.state.databaseState);assertFalse(m.account);assertNoDrops(m);
    }
    @Test void failedAccountCreationRetainsOwnerAndUnknownAccountOutcome() throws Exception {
        Model m=new Model();m.failPrefix="create user";assertThrows(SQLException.class,()->m.create(s->{}));assertEquals("OWNED",m.state.databaseState);assertEquals("CREATE_STARTED",m.state.accountState);assertNoDrops(m);
    }
    @Test void partialGrantFailureIsNotRetriedOrCleanedSilently() throws Exception {
        Model m=new Model();m.failPrefix="grant create,insert,select";assertThrows(SQLException.class,()->m.create(s->{}));assertEquals("OWNED",m.state.accountState);assertFalse(m.unlocked);assertNoDrops(m);
    }
    @Test void connectionFailureRetainsResourcesWithoutPasswordInState() throws Exception {
        Model m=new Model();m.failConnect=true;assertThrows(SQLException.class,()->m.create(s->{}));assertTrue(m.database && m.account && m.unlocked);assertEquals("GRANTED",m.state.accountState);assertNoDrops(m);
    }
    @Test void wrongActualIdentityClosesRestoreConnection() throws Exception {Model m=new Model();m.wrongIdentity=true;assertThrows(AssertionError.class,()->m.create(s->{}));verify(m.restore).close();assertNoDrops(m);}
    @Test void wrongCatalogClosesRestoreConnection() throws Exception {Model m=new Model();m.wrongCatalog=true;assertThrows(AssertionError.class,()->m.create(s->{}));verify(m.restore).close();assertNoDrops(m);}
    @Test void unexpectedSourceAccessSuccessClosesRestoreConnection() throws Exception {Model m=new Model();m.denialCode=0;assertThrows(AssertionError.class,()->m.create(s->{}));verify(m.restore).close();assertNoDrops(m);}
    @Test void unrelatedSqlErrorDoesNotProveSourceAccessDenied() throws Exception {Model m=new Model();m.denialCode=1146;assertThrows(AssertionError.class,()->m.create(s->{}));verify(m.restore).close();assertNoDrops(m);}
    @Test void mandatoryRolesBlockBeforeAnyCreation() throws Exception {Model m=new Model();m.mandatoryRoles=true;assertThrows(AssertionError.class,()->m.create(s->{}));assertTrue(m.writes.isEmpty());}
    @Test void extraGrantBlocksBeforeUnlock() throws Exception {Model m=new Model();m.extraGrant=true;assertThrows(AssertionError.class,()->m.create(s->{}));assertFalse(m.unlocked);assertFalse(m.connected);assertNoDrops(m);}
    @Test void effectiveRoleClosesConnection() throws Exception {Model m=new Model();m.activeRole=true;assertThrows(AssertionError.class,()->m.create(s->{}));verify(m.restore).close();assertNoDrops(m);}
    private static void assertNoDrops(Model m){assertTrue(m.writes.stream().noneMatch(s->s.startsWith("drop ")));}
    static class Model {
        final GasM3RestoreResources.State state=GasM3RestoreResources.plan();
        final List<String> writes=new ArrayList<>();Connection restore;
        boolean database,account,unlocked,connected,failConnect,wrongIdentity,wrongCatalog,mandatoryRoles,extraGrant,activeRole;int denialCode=1142;String failPrefix;
        Connection create(GasM3RestoreResources.Checkpoint checkpoint) throws Exception {
            restore=connection(true);
            return GasM3RestoreResources.create(connection(false),state,"utf8mb4_general_ci",checkpoint,(url,user,password)->{
                assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:3306/"+state.schema+"?"));assertTrue(url.contains("autoReconnect=false"));assertEquals(state.account,user);assertNotNull(password);
                connected=true;if(failConnect)throw new SQLException("fixture connect failed");return restore;
            });
        }
        String grant(String privileges,String table){return "grant "+privileges+" on `"+state.schema+"`.`"+table+"` to '"+state.account+"'@'127.0.0.1'";}
        Connection connection(boolean restricted) throws Exception {
            Connection c=mock(Connection.class);when(c.getCatalog()).thenAnswer(i->wrongCatalog?"ry":state.schema);
            when(c.createStatement()).thenAnswer(call->{Statement s=mock(Statement.class);when(s.executeQuery(anyString())).thenAnswer(i->rows(query(i.getArgument(0),restricted)));when(s.execute(anyString())).thenAnswer(i->{write(i.getArgument(0));return false;});return s;});
            when(c.prepareStatement(anyString())).thenAnswer(call->{String sql=call.getArgument(0);PreparedStatement s=mock(PreparedStatement.class);when(s.executeQuery()).thenAnswer(i->rows(query(sql,restricted)));when(s.execute()).thenAnswer(i->{write(sql);return false;});return s;});return c;
        }
        void write(String sql) throws SQLException {
            writes.add(sql);if(failPrefix!=null && sql.startsWith(failPrefix))throw new SQLException("fixture write failed");
            if(sql.startsWith("create database"))database=true;else if(sql.startsWith("create user"))account=true;else if(sql.endsWith(" account unlock"))unlocked=true;
        }
        List<List<Object>> query(String sql,boolean restricted) throws SQLException {
            if(sql.equals("select @@mandatory_roles"))return List.of(List.of(mandatoryRoles?"unexpected_role":""));
            if(sql.equals("select current_role()"))return List.of(List.of(activeRole?"unexpected_role":"NONE"));
            if(sql.startsWith("show grants for '") ) {
                List<List<Object>> result=new ArrayList<>();result.add(List.of("GRANT USAGE ON *.* TO 'restore'@'127.0.0.1'"));
                for(String grant:writes)if(grant.startsWith("grant "))result.add(List.of(grant));
                if(extraGrant)result.add(List.of("GRANT UPDATE ON ry.* TO 'restore'@'127.0.0.1'"));return result;
            }
            if(sql.equals("show grants for current_user()"))return List.of(List.of("GRANT ALL PRIVILEGES ON *.* TO 'operator'@'localhost'"));
            if(sql.contains("information_schema.schemata"))return List.of(List.of(database?1:0));
            if(sql.contains("information_schema.user_attributes"))return List.of(List.of(account?1:0));
            if(sql.equals("select current_user()"))return List.of(List.of(wrongIdentity?"unexpected@127.0.0.1":state.account+"@127.0.0.1"));
            if(sql.startsWith("select owner_token"))return List.of(List.of(state.owner,state.account,"BACKUP_RESTORE_ONLY"));
            if(sql.equals("select count(*) from ry.gas_order")){assertTrue(restricted);if(denialCode!=0)throw new SQLException("fixture source denial","42000",denialCode);return List.of(List.of(0));}
            throw new AssertionError("unexpected read: "+sql);
        }
        ResultSet rows(List<List<Object>> values) throws Exception {
            ResultSet r=mock(ResultSet.class);int[] cursor={-1};when(r.next()).thenAnswer(i->++cursor[0]<values.size());when(r.getLong(anyInt())).thenAnswer(i->((Number)values.get(cursor[0]).get((int)i.getArgument(0)-1)).longValue());when(r.getString(anyInt())).thenAnswer(i->String.valueOf(values.get(cursor[0]).get((int)i.getArgument(0)-1)));when(r.wasNull()).thenReturn(false);return r;
        }
    }
}
