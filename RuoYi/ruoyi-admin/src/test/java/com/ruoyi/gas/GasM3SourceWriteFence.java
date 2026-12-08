package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;

/** Operator-tool component, not application code. No global/instance lock and no KILL.
 * A dedicated physical connection holds READ locks on every existing ry base table.
 * A separate management connection performs the single NEW-table DDL: CREATE TABLE is
 * prohibited on the LOCK TABLES connection itself. Neither connection may transparently reconnect.
 * This protects existing tables, NOT the schema namespace or against an administrator killing
 * the holder. Every operation must recheck this fence; uncertain DDL must never be retried blindly.
 */
final class GasM3SourceWriteFence implements AutoCloseable
{
    static final String LOCK_NAME="gas:m3:install:ry";
    static final String TABLES="select table_name from information_schema.tables where table_schema='ry' and table_type='BASE TABLE' order by table_name";
    static final String PROOF="select ml.object_name from performance_schema.metadata_locks ml join performance_schema.threads t on t.thread_id=ml.owner_thread_id where t.processlist_id=? and ml.object_schema='ry' and ml.object_type='TABLE' and ml.lock_type='SHARED_READ_ONLY' and ml.lock_status='GRANTED'";
    private final Connection manager,holder;
    private final long managerId,holderId;
    private final SortedSet<String> tables;
    private boolean named,closed;

    private GasM3SourceWriteFence(Connection manager,Connection holder,GasM3GuardedJdbc.Check window) throws Exception {
        this.manager=manager;this.holder=holder;
        manager=GasM3GuardedJdbc.wrap(manager,window);holder=GasM3GuardedJdbc.wrap(holder,window);
        M3SourceSnapshot.requireSource(manager);M3SourceSnapshot.requireSource(holder);
        assertTrue(manager.getAutoCommit() && holder.getAutoCommit(),"dedicated fresh autocommit connections required");
        managerId=number(manager,"select connection_id()");holderId=number(holder,"select connection_id()");
        assertNotEquals(managerId,holderId,"holder must be a separate physical connection");
        tables=names(manager,TABLES);
        assertTrue(tables.containsAll(Set.of("sys_user","gas_order","gas_inventory_accounting_migration")),"incomplete source table set");
        for(String table:tables)assertTrue(table.matches("[a-z][a-z0-9_]*"),"unreviewed source identifier");
        requireGlobalMetadataVisibility(manager);
        // LOCK TABLES can implicitly lock related tables. Refuse cross-schema FKs/triggers rather
        // than risk blocking another project's tables; do not inspect trigger bodies or auth data.
        assertEquals(0,number(manager,"select count(*) from information_schema.key_column_usage where referenced_table_schema is not null and ((table_schema='ry' and referenced_table_schema<>'ry') or (table_schema<>'ry' and referenced_table_schema='ry'))"),"cross-project foreign keys require separate review");
        assertEquals(0,number(manager,"select count(*) from information_schema.triggers where trigger_schema='ry'"),"source triggers require separate review");
    }
    static GasM3SourceWriteFence acquire(Connection manager,Connection holder) throws Exception {
        return acquire(manager,holder,()->{});
    }
    static GasM3SourceWriteFence acquire(Connection manager,Connection holder,GasM3GuardedJdbc.Check window) throws Exception {
        window.run();
        GasM3SourceWriteFence fence=new GasM3SourceWriteFence(manager,holder,window);
        manager=GasM3GuardedJdbc.wrap(manager,window);holder=GasM3GuardedJdbc.wrap(holder,window);
        try {
            window.run();
            assertEquals(1,number(holder,"select get_lock(?,0)",LOCK_NAME),"another installer owns the project lock");fence.named=true;
            // Repeat dependency checks under the cooperative installer lock; constructor-time
            // observations alone can become stale while another installer owns that lock.
            requireGlobalMetadataVisibility(manager);
            assertEquals(fence.tables,names(manager,TABLES),"source namespace changed before locking");
            assertEquals(0,number(manager,"select count(*) from information_schema.key_column_usage where referenced_table_schema is not null and ((table_schema='ry' and referenced_table_schema<>'ry') or (table_schema<>'ry' and referenced_table_schema='ry'))"));
            assertEquals(0,number(manager,"select count(*) from information_schema.triggers where trigger_schema='ry'"));
            holder.setAutoCommit(false); // Keep InnoDB's internal locks as well as explicit metadata locks.
            execute(holder,"set session lock_wait_timeout=5");
            execute(holder,"set session innodb_lock_wait_timeout=5");
            StringJoiner locks=new StringJoiner(",","lock tables ","");
            for(String table:fence.tables)locks.add("`ry`.`"+table+"` read");
            window.run(); // Never acquire project table locks on an expired attestation.
            execute(holder,locks.toString());
            fence.assertHeld(false);M3SourceSnapshot.requireSource(manager);return fence;
        } catch(Exception|AssertionError original) {
            try{fence.close();}catch(Exception|AssertionError cleanup){original.addSuppressed(cleanup);}throw original;
        }
    }
    /** Call before every operation and after it. true is valid only AFTER the approved CREATE. */
    void assertHeld(boolean m3Created) throws Exception {
        assertFalse(closed,"fence already closed");
        assertEquals(managerId,number(manager,"select connection_id()"),"management connection changed; never resume writes");
        assertEquals(holderId,number(holder,"select connection_id()"),"holder connection changed; never resume writes");
        assertEquals(holderId,number(manager,"select is_used_lock(?)",LOCK_NAME),"installation lock lost");
        assertEquals(tables,names(manager,PROOF,holderId),"existing-table READ lock proof missing or visibility insufficient");
        SortedSet<String> expected=new TreeSet<>(tables);if(m3Created)expected.add("gas_redeem_verification");
        assertEquals(expected,names(manager,TABLES),"unexpected source namespace change");
    }
    @Override public void close() throws Exception {
        if(closed)return;closed=true;
        if(!named)return;
        // A replacement connection must not be used for cleanup or resuming the operation.
        assertEquals(holderId,number(holder,"select connection_id()"),"holder changed; preserve uncertain receipt");
        execute(holder,"unlock tables");
        holder.setAutoCommit(true);
        assertEquals(1,number(holder,"select release_lock(?)",LOCK_NAME),"named lock release not confirmed");
    }
    private static void requireGlobalMetadataVisibility(Connection c) throws SQLException {
        boolean globalSelect=false,sourceTrigger=false;
        try(var s=c.createStatement();var r=s.executeQuery("show grants for current_user()")) {
            while(r.next()) {
                String grant=r.getString(1).toUpperCase(Locale.ROOT).replace("`","");
                assertFalse(grant.startsWith("REVOKE "),"partial revokes make cross-schema metadata visibility uncertain");
                int on=grant.indexOf(" ON ");if(on<0)continue;
                String privileges=grant.substring(0,on);
                globalSelect|=grant.contains(" ON *.* ") && (privileges.equals("GRANT ALL PRIVILEGES") || privileges.matches(".*\\bSELECT\\b.*"));
                sourceTrigger|=(grant.contains(" ON *.* ") || grant.contains(" ON RY.* ")) && (privileges.equals("GRANT ALL PRIVILEGES") || privileges.matches(".*\\bTRIGGER\\b.*"));
            }
        }
        assertTrue(globalSelect,"explicit global SELECT visibility is required to exclude hidden cross-schema dependencies");
        assertTrue(sourceTrigger,"explicit TRIGGER privilege on all ry tables is required before checking trigger absence");
    }
    private static SortedSet<String> names(Connection c,String sql,Object... args) throws SQLException {
        SortedSet<String> result=new TreeSet<>();
        try(var s=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);try(var r=s.executeQuery()){while(r.next())assertTrue(result.add(r.getString(1)),"duplicate metadata row");}}
        return result;
    }
    private static long number(Connection c,String sql,Object... args) throws SQLException {
        try(var s=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);try(var r=s.executeQuery()){assertTrue(r.next());long value=r.getLong(1);assertFalse(r.wasNull(),"missing lock/connection result");assertFalse(r.next());return value;}}
    }
    private static void execute(Connection c,String sql) throws SQLException {try(var s=c.createStatement()){s.execute(sql);}}
}
