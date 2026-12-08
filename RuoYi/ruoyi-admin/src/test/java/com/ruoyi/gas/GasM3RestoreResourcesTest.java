package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Fake JDBC ownership/fencing guards; no database operations or restore attestations. */
class GasM3RestoreResourcesTest
{
    @Test void journalContainsNoCredentialAndNamesAreDerivedFromOwner() {
        var state=GasM3RestoreResources.plan();GasM3RestoreResources.validate(state);
        assertEquals(Set.of("owner","schema","account","databaseState","accountState"),new HashSet<>(Arrays.stream(state.getClass().getFields()).map(f->f.getName()).toList()));
        assertEquals(18,new HashSet<>(GasM3RestoreResources.TABLES).size());assertTrue(state.account.length()<=32);
        state.schema="ry";assertThrows(AssertionError.class,()->GasM3RestoreResources.validate(state));
    }
    @Test void cleanupLocksAccountThenDeletesOnlyOwnedResources() throws Exception {
        Model m=new Model();m.cleanup();assertFalse(m.database);assertFalse(m.account);
        assertTrue(m.writes.get(0).endsWith(" account lock"));assertTrue(m.writes.get(1).startsWith("drop database `ry_m3_restore_"));assertTrue(m.writes.get(2).startsWith("drop user 'gas_m3_restore_"));
        assertEquals("DROPPED",m.state.databaseState);assertEquals("DROPPED",m.state.accountState);m.cleanup();assertEquals(3,m.writes.size());
    }
    @Test void wrongDatabaseOwnerDoesNotLockOrDelete() throws Exception {Model m=new Model();m.ownerMatches=false;assertThrows(AssertionError.class,m::cleanup);assertTrue(m.writes.isEmpty());}
    @Test void missingOwnerIsNotReconstructed() throws Exception {Model m=new Model();m.ownerPresent=false;assertThrows(AssertionError.class,m::cleanup);assertTrue(m.writes.isEmpty());}
    @Test void wrongAccountOwnerDoesNotLockOrDelete() throws Exception {Model m=new Model();m.accountMatches=false;assertThrows(AssertionError.class,m::cleanup);assertTrue(m.writes.isEmpty());}
    @Test void insufficientProcessVisibilityCannotLookLikeZeroSessions() throws Exception {Model m=new Model();m.fullVisibility=false;assertThrows(AssertionError.class,m::cleanup);assertTrue(m.writes.isEmpty());}
    @Test void remainingSessionPreservesLockedResourcesAndNeverKills() throws Exception {
        Model m=new Model();m.sessions=1;assertThrows(AssertionError.class,m::cleanup);assertTrue(m.database && m.account && m.locked);assertEquals(1,m.writes.size());assertEquals("LOCKED",m.state.accountState);
    }
    @Test void unconfirmedAccountLockBlocksDrop() throws Exception {Model m=new Model();m.lockEffective=false;assertThrows(AssertionError.class,m::cleanup);assertTrue(m.database && m.account);assertEquals(1,m.writes.size());}
    @Test void reusedDroppedDatabaseNameIsRejectedEvenIfMarkerMatches() throws Exception {Model m=new Model();m.state.databaseState="DROPPED";assertThrows(AssertionError.class,m::cleanup);assertTrue(m.writes.isEmpty());}
    @Test void reusedDroppedAccountNameIsRejected() throws Exception {Model m=new Model();m.state.accountState="DROPPED";assertThrows(AssertionError.class,m::cleanup);assertTrue(m.writes.isEmpty());}
    @Test void unknownCreationOutcomeIsNotAutomaticallyDeleted() throws Exception {
        Model m=new Model();m.state.databaseState="CREATE_STARTED";assertThrows(AssertionError.class,m::cleanup);assertTrue(m.writes.isEmpty());
        m.state.databaseState="OWNED";m.state.accountState="CREATE_STARTED";assertThrows(AssertionError.class,m::cleanup);assertTrue(m.writes.isEmpty());
    }
    @Test void alreadyDroppedDatabaseCanFinishAccountCleanup() throws Exception {
        Model m=new Model();m.database=false;m.state.databaseState="DROP_STARTED";m.cleanup();assertEquals("DROPPED",m.state.databaseState);assertFalse(m.account);assertTrue(m.writes.stream().noneMatch(s->s.startsWith("drop database")));
    }
    @Test void unexplainedMissingOwnedResourceBlocksOtherDrops() throws Exception {Model m=new Model();m.account=false;assertThrows(AssertionError.class,m::cleanup);assertTrue(m.database);assertTrue(m.writes.isEmpty());}
    @Test void failedPreDropJournalWritePreventsDatabaseDrop() throws Exception {
        Model m=new Model();assertThrows(java.io.IOException.class,()->GasM3RestoreResources.cleanup(m.connection(),m.state,state->{if(state.databaseState.equals("DROP_STARTED"))throw new java.io.IOException("fixture journal failed");}));
        assertTrue(m.database && m.account && m.locked);assertEquals(1,m.writes.size());
    }
    @Test void plannedAbsentResourcesDoNotCauseDeleteStatements() throws Exception {
        Model m=new Model();m.database=false;m.account=false;m.state.databaseState="PLANNED";m.state.accountState="PLANNED";m.cleanup();assertTrue(m.writes.isEmpty());assertEquals("NOT_CREATED",m.state.databaseState);
    }
    static final class Model {
        GasM3RestoreResources.State state=GasM3RestoreResources.plan();
        boolean database=true,account=true,ownerMatches=true,ownerPresent=true,accountMatches=true,fullVisibility=true,locked,lockEffective=true;
        int sessions;List<String> writes=new ArrayList<>();
        Model(){state.databaseState="OWNED";state.accountState="GRANTED";}
        void cleanup() throws Exception {GasM3RestoreResources.cleanup(connection(),state,s->{});}
        Connection connection() throws Exception {
            Connection c=mock(Connection.class);
            when(c.prepareStatement(anyString())).thenAnswer(call->{String sql=call.getArgument(0);PreparedStatement s=mock(PreparedStatement.class);when(s.executeQuery()).thenAnswer(i->rows(query(sql)));return s;});
            when(c.createStatement()).thenAnswer(call->{Statement s=mock(Statement.class);when(s.executeQuery(anyString())).thenAnswer(i->rows(query(i.getArgument(0))));when(s.execute(anyString())).thenAnswer(i->{String sql=i.getArgument(0);writes.add(sql);
                if(sql.equals("alter user '"+state.account+"'@'127.0.0.1' account lock"))locked=lockEffective;
                else if(sql.equals("drop database `"+state.schema+"`")){assertTrue(locked);database=false;}
                else if(sql.equals("drop user '"+state.account+"'@'127.0.0.1'")){assertFalse(database);account=false;}
                else throw new AssertionError("unexpected write: "+sql);return false;});return s;});
            return c;
        }
        List<List<Object>> query(String sql) {
            if(sql.equals("show grants for current_user()"))return List.of(List.of(fullVisibility?"GRANT ALL PRIVILEGES ON *.* TO 'operator'@'localhost'":"GRANT SELECT ON ry.* TO 'operator'@'localhost'"));
            if(sql.contains("information_schema.schemata"))return List.of(List.of(database?1:0));
            if(sql.startsWith("select count(*) from information_schema.user_attributes"))return List.of(List.of(account?1:0));
            if(sql.startsWith("select json_unquote"))return List.of(List.of(accountMatches?state.owner:"another-owner"));
            if(sql.startsWith("select owner_token"))return ownerPresent?List.of(List.of(ownerMatches?state.owner:"another-owner",state.account,"BACKUP_RESTORE_ONLY")):List.of();
            if(sql.contains("mysql.user"))return List.of(List.of(locked?1:0));
            if(sql.contains("information_schema.processlist"))return List.of(List.of(sessions));
            throw new AssertionError("unexpected read: "+sql);
        }
        ResultSet rows(List<List<Object>> values) throws Exception {
            ResultSet r=mock(ResultSet.class);int[] cursor={-1};when(r.next()).thenAnswer(i->++cursor[0]<values.size());
            when(r.getLong(anyInt())).thenAnswer(i->((Number)values.get(cursor[0]).get((int)i.getArgument(0)-1)).longValue());when(r.getString(anyInt())).thenAnswer(i->String.valueOf(values.get(cursor[0]).get((int)i.getArgument(0)-1)));when(r.wasNull()).thenReturn(false);return r;
        }
    }
}
