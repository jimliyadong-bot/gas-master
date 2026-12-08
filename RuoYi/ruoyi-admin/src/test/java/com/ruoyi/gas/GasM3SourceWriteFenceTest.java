package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Pure JDBC protocol guards only: these do NOT prove real MySQL locking or permit installation. */
class GasM3SourceWriteFenceTest
{
    @Test void holdsEveryExistingSourceTableAndReleasesOnlyItsOwnLocks() throws Exception {
        Model m=new Model();try(var fence=m.acquire()){fence.assertHeld(false);assertEquals(m.tables,m.lockedTables);}
        assertTrue(m.statements.stream().anyMatch(sql->sql.startsWith("lock tables `ry`.")));
        assertTrue(m.statements.contains("unlock tables"));assertEquals(0,m.owner);
        assertTrue(m.statements.stream().noneMatch(sql->sql.contains("kill") || sql.contains("flush") || sql.contains("global")));
    }
    @Test void rejectsWrongCatalogBeforeAnyLock() throws Exception {Model m=new Model();m.catalog="another_project";assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void rejectsInactiveAccountingBeforeAnyLock() throws Exception {Model m=new Model();m.active=false;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void rejectsSamePhysicalConnection() throws Exception {Model m=new Model();m.holderId=m.managerId;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void rejectsOpenTransaction() throws Exception {Model m=new Model();m.autocommit=false;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void requiresFullCrossSchemaMetadataVisibility() throws Exception {Model m=new Model();m.globalSelect=false;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void partialRevokesCannotHideCrossProjectDependencies() throws Exception {Model m=new Model();m.partialRevoke=true;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void globalSelectWithoutTriggerVisibilityIsRejectedBeforeLocking() throws Exception {Model m=new Model();m.triggerPrivilege=false;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void dependencyChangesWhileWaitingForInstallerLockAreRejected() throws Exception {Model m=new Model();m.addTriggerOnMutex=true;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.stream().noneMatch(s->s.startsWith("lock tables ")));assertEquals(0,m.owner);}
    @Test void activeMarkerIsRecheckedAfterTableLocksAreHeld() throws Exception {Model m=new Model();m.deactivateOnMutex=true;assertThrows(AssertionError.class,m::acquire);assertTrue(m.lockedTables.isEmpty());assertEquals(0,m.owner);}
    @Test void rejectsCrossProjectForeignKeys() throws Exception {Model m=new Model();m.foreignKeys=1;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void rejectsTriggersBeforeTheyCanImplicitlyLockOtherTables() throws Exception {Model m=new Model();m.triggers=1;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void rejectsUnreviewedIdentifiers() throws Exception {Model m=new Model();m.tables.add("bad`name");assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());}
    @Test void competingInstallerDoesNotUnlockTheOtherHolder() throws Exception {Model m=new Model();m.allowNamed=false;m.owner=99;assertThrows(AssertionError.class,m::acquire);assertTrue(m.statements.isEmpty());assertEquals(99,m.owner);}
    @Test void failedReadLockAcquisitionPreservesExceptionAndReleasesNamedLock() throws Exception {
        Model m=new Model();m.failLock=true;SQLException e=assertThrows(SQLException.class,m::acquire);assertEquals("fixture lock timeout",e.getMessage());assertEquals(0,m.owner);assertTrue(m.statements.contains("unlock tables"));
    }
    @Test void missingMetadataVisibilityFailsClosedAndReleasesOwnedLocks() throws Exception {
        Model m=new Model();m.denyProof=true;assertThrows(SQLException.class,m::acquire);assertEquals(0,m.owner);assertTrue(m.lockedTables.isEmpty());
    }
    @Test void missingReadLockIsNotReplacedWithAConnectionCountGuess() throws Exception {
        Model m=new Model();try(var f=m.acquire()){m.lockedTables.remove("gas_order");assertThrows(AssertionError.class,()->f.assertHeld(false));}
    }
    @Test void reconnectedManagerCannotContinue() throws Exception {
        Model m=new Model();try(var f=m.acquire()){m.managerId++;assertThrows(AssertionError.class,()->f.assertHeld(false));}
    }
    @Test void reconnectedHolderCannotContinueOrCleanWithReplacementConnection() throws Exception {
        Model m=new Model();var f=m.acquire();m.holderId++;assertThrows(AssertionError.class,()->f.assertHeld(false));assertThrows(AssertionError.class,f::close);assertFalse(m.statements.contains("unlock tables"));
    }
    @Test void lostNamedLockStopsOperations() throws Exception {
        Model m=new Model();var f=m.acquire();m.owner=99;assertThrows(AssertionError.class,()->f.assertHeld(false));assertThrows(AssertionError.class,f::close);assertEquals(99,m.owner);
    }
    @Test void unexpectedNamespaceChangesStopOperations() throws Exception {
        Model m=new Model();try(var f=m.acquire()){m.tables.add("unexpected_table");assertThrows(AssertionError.class,()->f.assertHeld(false));assertThrows(AssertionError.class,()->f.assertHeld(true));}
    }
    @Test void onlyExplicitPostCreateCheckAllowsTheNewM3Table() throws Exception {
        Model m=new Model();try(var f=m.acquire()){assertThrows(AssertionError.class,()->f.assertHeld(true));m.tables.add("gas_redeem_verification");assertThrows(AssertionError.class,()->f.assertHeld(false));f.assertHeld(true);}
    }
    @Test void closedFenceCannotAuthorizeFurtherOperations() throws Exception {Model m=new Model();var f=m.acquire();f.close();assertThrows(AssertionError.class,()->f.assertHeld(false));f.close();}

    static final class Model {
        String catalog="ry";long managerId=11,holderId=12,owner;int foreignKeys,triggers;
        boolean active=true,autocommit=true,allowNamed=true,globalSelect=true,triggerPrivilege=true,partialRevoke,failLock,denyProof,addTriggerOnMutex,deactivateOnMutex;
        SortedSet<String> tables=new TreeSet<>(Set.of("sys_user","gas_order","gas_inventory_accounting_migration")),lockedTables=new TreeSet<>();
        List<String> statements=new ArrayList<>();
        GasM3SourceWriteFence acquire() throws Exception {return GasM3SourceWriteFence.acquire(connection(false),connection(true));}
        Connection connection(boolean holder) throws Exception {
            Connection c=mock(Connection.class);DatabaseMetaData meta=mock(DatabaseMetaData.class);
            when(c.getMetaData()).thenReturn(meta);when(meta.getDatabaseProductName()).thenReturn("MySQL");when(meta.getDatabaseProductVersion()).thenReturn("8.3.0");
            when(meta.getURL()).thenReturn("jdbc:mysql://127.0.0.1:3306/ry?autoReconnect=false");when(c.getCatalog()).thenAnswer(i->catalog);when(c.getAutoCommit()).thenAnswer(i->autocommit);
            when(c.prepareStatement(anyString())).thenAnswer(call->{String sql=call.getArgument(0);PreparedStatement s=mock(PreparedStatement.class);when(s.executeQuery()).thenAnswer(i->rows(query(sql,holder)));return s;});
            when(c.createStatement()).thenAnswer(call->{Statement s=mock(Statement.class);when(s.executeQuery("show grants for current_user()")).thenAnswer(i->rows(partialRevoke?List.of("GRANT SELECT, TRIGGER ON *.* TO 'operator'@'localhost'","REVOKE SELECT ON other_project.* FROM 'operator'@'localhost'"):List.of(globalSelect?(triggerPrivilege?"GRANT SELECT, TRIGGER ON *.* TO 'operator'@'localhost'":"GRANT SELECT ON *.* TO 'operator'@'localhost'"):"GRANT SELECT, TRIGGER ON ry.* TO 'operator'@'localhost'")));when(s.execute(anyString())).thenAnswer(i->{String sql=i.getArgument(0);statements.add(sql);
                if(sql.startsWith("lock tables ")){if(failLock)throw new SQLException("fixture lock timeout");lockedTables=new TreeSet<>(tables);}
                else if(sql.equals("unlock tables"))lockedTables.clear();
                else assertTrue(sql.equals("set session lock_wait_timeout=5") || sql.equals("set session innodb_lock_wait_timeout=5"));return false;});return s;});
            return c;
        }
        List<?> query(String sql,boolean holder) throws SQLException {
            if(sql.equals("select connection_id()"))return List.of(holder?holderId:managerId);
            if(sql.startsWith("select get_lock")){if(allowNamed){owner=holderId;if(addTriggerOnMutex)triggers=1;if(deactivateOnMutex)active=false;return List.of(1);}return List.of(0);}
            if(sql.startsWith("select is_used_lock"))return List.of(owner);
            if(sql.startsWith("select release_lock")){if(owner==holderId){owner=0;return List.of(1);}return List.of(0);}
            if(sql.equals(GasM3SourceWriteFence.TABLES))return new ArrayList<>(tables);
            if(sql.equals(GasM3SourceWriteFence.PROOF)){if(denyProof)throw new SQLException("fixture insufficient visibility");return new ArrayList<>(lockedTables);}
            if(sql.contains("information_schema.key_column_usage"))return List.of(foreignKeys);
            if(sql.contains("information_schema.triggers"))return List.of(triggers);
            if(sql.contains("from gas_inventory_accounting_migration where"))return List.of(active?1:0);
            throw new AssertionError("unreviewed SQL in pure fence test: "+sql);
        }
        ResultSet rows(List<?> values) throws Exception {
            ResultSet r=mock(ResultSet.class);int[] cursor={-1};when(r.next()).thenAnswer(i->++cursor[0]<values.size());
            when(r.getLong(1)).thenAnswer(i->((Number)values.get(cursor[0])).longValue());when(r.getString(1)).thenAnswer(i->String.valueOf(values.get(cursor[0])));when(r.wasNull()).thenReturn(false);return r;
        }
    }
}
