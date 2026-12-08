package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

/** Fake-clock orchestration negatives: real restore loop + guarded fake JDBC, no MySQL. */
class GasM3DispatchExpiryTest {
    static class Fixture {
        final AtomicLong clock=new AtomicLong(GasM3InstallationGateTest.NOW);
        final GasM3InstallationGate.Window window=GasM3InstallationGateTest.window();
        final GasM3RestoreResources.State resource=GasM3RestoreResources.plan();
        final Connection raw=mock(Connection.class);
        final Statement statement=mock(Statement.class);
        final GasM3SourceWriteFence fence=mock(GasM3SourceWriteFence.class);
        Fixture() throws Exception {
            resource.databaseState="OWNED";resource.accountState="GRANTED";
            when(raw.getCatalog()).thenReturn(resource.schema);when(raw.getAutoCommit()).thenReturn(true);when(raw.createStatement()).thenReturn(statement);
        }
        Connection guarded(){return GasM3GuardedJdbc.wrap(raw,()->GasM3InstallationGate.validate(window,"PREPARE",clock.get(),null));}
        void expire(){clock.set(window.expiresAtMillis);}
        GasM3BackupArchive.Archive archive(int users) throws Exception {
            var a=GasM3BackupArchiveTest.archive();a.identityIds.put("sys_user",users==1?List.of("1"):List.of("1","2"));
            a.definitions.put("sys_user",a.definitions.get("sys_user")+" DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci");
            ObjectNode report=(ObjectNode)GasM3BackupArchive.JSON.readTree(a.sourceReport);
            ((ObjectNode)report.get("sys_user")).put("rows",users).put("ddlSha256",M3SourceSnapshot.sha(a.definitions.get("sys_user")));
            report.put("sys_user.safeFieldsSha256",GasM3BackupArchive.idDigest(a.identityIds.get("sys_user")));
            a.sourceReport=GasM3BackupArchive.JSON.writeValueAsString(report);return a;
        }
    }
    @Test void restoreStopsBeforeSecondCreateAfterFirstStatementExpiresWindow() throws Exception {
        Fixture f=new Fixture();when(f.statement.execute(anyString())).thenAnswer(i->{f.expire();return false;});
        assertThrows(AssertionError.class,()->GasM3BackupArchive.restoreAndVerify(f.guarded(),f.resource,f.archive(1),f.fence));
        verify(f.statement,times(1)).execute(anyString());verify(f.raw,never()).prepareStatement(anyString());
    }
    @Test void identityLoopStopsBeforeSecondInsertAfterFirstInsertExpiresWindow() throws Exception {
        Fixture f=new Fixture();PreparedStatement insert=mock(PreparedStatement.class);when(f.raw.prepareStatement(anyString())).thenReturn(insert);
        when(insert.executeUpdate()).thenAnswer(i->{f.expire();return 1;});
        assertThrows(AssertionError.class,()->GasM3BackupArchive.restoreAndVerify(f.guarded(),f.resource,f.archive(2),f.fence));
        verify(f.statement,times(18)).execute(anyString());verify(insert,times(1)).executeUpdate();verify(f.raw,times(1)).prepareStatement(anyString());
    }
    @Test void preparedStatementCannotExecuteAfterExpiryEvenIfPreparedEarlier() throws Exception {
        Fixture f=new Fixture();PreparedStatement raw=mock(PreparedStatement.class);when(f.raw.prepareStatement(anyString())).thenReturn(raw);
        PreparedStatement p=f.guarded().prepareStatement("fixture insert");f.expire();assertThrows(AssertionError.class,p::executeUpdate);verify(raw,never()).executeUpdate();p.close();verify(raw).close();
    }
    @Test void expiryImmediatelyBeforeLockPreventsLockTablesAndReleasesOwnedMutex() throws Exception {
        var model=new GasM3SourceWriteFenceTest.Model();var window=GasM3InstallationGateTest.window();
        assertThrows(AssertionError.class,()->GasM3SourceWriteFence.acquire(model.connection(false),model.connection(true),()->{
            long now=model.statements.contains("set session innodb_lock_wait_timeout=5")?window.expiresAtMillis:GasM3InstallationGateTest.NOW;
            GasM3InstallationGate.validate(window,"PREPARE",now,null);
        }));
        assertTrue(model.statements.stream().noneMatch(s->s.startsWith("lock tables ")));assertEquals(0,model.owner);
    }
    @Test void alreadyExpiredWindowDoesNotEvenInspectSourceConnections() throws Exception {
        Connection manager=mock(Connection.class),holder=mock(Connection.class);var w=GasM3InstallationGateTest.window();
        assertThrows(AssertionError.class,()->GasM3SourceWriteFence.acquire(manager,holder,()->GasM3InstallationGate.validate(w,"PREPARE",w.expiresAtMillis,null)));
        verifyNoInteractions(manager,holder);
    }
    @Test void closingOwnedConnectionsDoesNotRequireAnUnexpiredWindow() throws Exception {
        Fixture f=new Fixture();Connection guarded=f.guarded();f.expire();guarded.close();verify(f.raw).close();
    }
}
