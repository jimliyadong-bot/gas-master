package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Fresh, single-purpose backup-restore resource. No password is stored in State.
 * Management and restore connections are separate; only the latter restores data.
 * A failed step is retained for explicit cleanup/reconciliation, never silently retried.
 */
final class GasM3RestoreResources
{
    static final List<String> TABLES=List.of("sys_user","gas_buyer","gas_gun","gas_member","gas_buyer_merchant","gas_station","gas_purchase_batch","gas_purchase_receipt","gas_inventory_pool","gas_inventory_ledger","gas_order","gas_pay_txn","gas_order_log","gas_inventory_consumption","gas_inventory_allocation","gas_inventory_reservation","gas_inventory_reserve_task","gas_inventory_accounting_migration");
    static final String OWNER_TABLE="_m3_restore_owner";
    static class State {
        public String owner,schema,account,databaseState="PLANNED",accountState="PLANNED";
        public State() { }
    }
    @FunctionalInterface interface Checkpoint {void save(State state) throws Exception;}
    @FunctionalInterface interface RestoreConnector {Connection connect(String url,String user,String password) throws Exception;}
    static State plan() {
        State state=new State();state.owner=UUID.randomUUID().toString().replace("-","");
        state.schema="ry_m3_restore_"+state.owner;state.account="gas_m3_restore_"+state.owner.substring(0,16);return state;
    }
    static void validate(State state) {
        assertNotNull(state);assertTrue(state.owner!=null && state.owner.matches("[0-9a-f]{32}"));
        assertEquals("ry_m3_restore_"+state.owner,state.schema);assertEquals("gas_m3_restore_"+state.owner.substring(0,16),state.account);
        assertTrue(Set.of("PLANNED","CREATE_STARTED","CREATED","OWNED","DROP_STARTED","DROPPED","NOT_CREATED").contains(state.databaseState));
        assertTrue(Set.of("PLANNED","CREATE_STARTED","OWNED","GRANTED","LOCK_STARTED","LOCKED","DROP_STARTED","DROPPED","NOT_CREATED").contains(state.accountState));
    }
    /** Caller persists the initial PLANNED state before opening management connections. */
    static Connection create(Connection admin,State state,String collation,Checkpoint checkpoint) throws Exception {
        return create(admin,state,collation,checkpoint,DriverManager::getConnection);
    }
    static Connection create(Connection admin,State state,String collation,Checkpoint checkpoint,RestoreConnector connector) throws Exception {
        validate(state);assertEquals("PLANNED",state.databaseState);assertEquals("PLANNED",state.accountState);
        assertTrue(collation!=null && collation.matches("utf8mb4_[a-zA-Z0-9_]+"));
        GasM3IsolatedBaselineToolTest.requireProcessPrivilege(admin);
        assertTrue(text(admin,"select @@mandatory_roles").isBlank(),"mandatory roles require separate privilege review");
        assertEquals(0,number(admin,"select count(*) from information_schema.schemata where schema_name=?",state.schema));
        assertEquals(0,number(admin,"select count(*) from information_schema.user_attributes where user=? and host='127.0.0.1'",state.account));
        state.databaseState="CREATE_STARTED";checkpoint.save(state);
        execute(admin,"create database `"+state.schema+"` character set utf8mb4 collate "+collation);
        state.databaseState="CREATED";checkpoint.save(state);
        execute(admin,"create table `"+state.schema+"`."+OWNER_TABLE+"(owner_token char(32) character set ascii collate ascii_bin primary key,account_name varchar(32) not null,purpose varchar(40) not null) engine=InnoDB");
        update(admin,"insert into `"+state.schema+"`."+OWNER_TABLE+" values(?,?,'BACKUP_RESTORE_ONLY')",state.owner,state.account);
        state.databaseState="OWNED";checkpoint.save(state);
        String password=UUID.randomUUID().toString()+UUID.randomUUID()+"Aa9!";
        state.accountState="CREATE_STARTED";checkpoint.save(state);
        update(admin,"create user '"+state.account+"'@'127.0.0.1' identified by ? account lock attribute ?",password,new ObjectMapper().writeValueAsString(Map.of("gasM3RestoreOwner",state.owner)));
        state.accountState="OWNED";checkpoint.save(state);
        List<String> writable=new ArrayList<>(TABLES);writable.add("gas_redeem_verification");
        for(String table:writable)execute(admin,"grant create,insert,select on `"+state.schema+"`.`"+table+"` to '"+state.account+"'@'127.0.0.1'");
        execute(admin,"grant select on `"+state.schema+"`."+OWNER_TABLE+" to '"+state.account+"'@'127.0.0.1'");
        verifyExactGrants(admin,state);
        state.accountState="GRANTED";checkpoint.save(state);
        execute(admin,"alter user '"+state.account+"'@'127.0.0.1' account unlock");
        Connection restore=connector.connect(GasLocalTestTarget.url(state.schema)+"&autoReconnect=false&connectTimeout=5000&socketTimeout=10000",state.account,password);
        try {
            assertEquals(state.schema,restore.getCatalog());
            try(var s=restore.createStatement();var r=s.executeQuery("select current_user()")){assertTrue(r.next());assertEquals(state.account+"@127.0.0.1",r.getString(1));}
            assertTrue("NONE".equalsIgnoreCase(text(restore,"select current_role()")),"unexpected effective restore role");
            verifyDatabaseOwner(restore,state);
            SQLException denied=assertThrows(SQLException.class,()->number(restore,"select count(*) from ry.gas_order"));
            assertEquals(1142,denied.getErrorCode(),"source access must be denied by an actual table privilege check");
            return restore;
        } catch(Exception|AssertionError original) {try{restore.close();}catch(Exception close){original.addSuppressed(close);}throw original;}
    }
    /** Caller must first close the restore connection/pool. Never KILL, and never delete by prefix. */
    static void cleanup(Connection admin,State state,Checkpoint checkpoint) throws Exception {
        validate(state);GasM3IsolatedBaselineToolTest.requireProcessPrivilege(admin);
        long database=number(admin,"select count(*) from information_schema.schemata where schema_name=?",state.schema);
        long account=number(admin,"select count(*) from information_schema.user_attributes where user=? and host='127.0.0.1'",state.account);
        if(database==0) {
            assertTrue(Set.of("PLANNED","CREATE_STARTED","DROP_STARTED","DROPPED","NOT_CREATED").contains(state.databaseState),"owned database unexpectedly missing");
            state.databaseState=Set.of("DROP_STARTED","DROPPED").contains(state.databaseState)?"DROPPED":"NOT_CREATED";
        } else {
            assertEquals(1,database);assertEquals("OWNED",state.databaseState,"unproven creation/drop outcome requires read-only reconciliation");verifyDatabaseOwner(admin,state);
        }
        if(account==0) {
            assertTrue(Set.of("PLANNED","CREATE_STARTED","DROP_STARTED","DROPPED","NOT_CREATED").contains(state.accountState),"owned account unexpectedly missing");
            state.accountState=Set.of("DROP_STARTED","DROPPED").contains(state.accountState)?"DROPPED":"NOT_CREATED";
        } else {
            assertEquals(1,account);assertTrue(Set.of("OWNED","GRANTED","LOCK_STARTED","LOCKED").contains(state.accountState),"unproven or reused account requires read-only reconciliation");verifyAccountOwner(admin,state);
        }
        checkpoint.save(state);
        if(account==1) {
            state.accountState="LOCK_STARTED";checkpoint.save(state);execute(admin,"alter user '"+state.account+"'@'127.0.0.1' account lock");
            state.accountState="LOCKED";checkpoint.save(state);
            assertEquals(1,number(admin,"select count(*) from mysql.user where user=? and host='127.0.0.1' and account_locked='Y'",state.account));
        }
        assertEquals(0,number(admin,"select count(*) from information_schema.processlist where id<>connection_id() and (user=? or db=?)",state.account,state.schema),"restore sessions remain: preserve resources, never kill");
        if(database==1) {
            verifyDatabaseOwner(admin,state);state.databaseState="DROP_STARTED";checkpoint.save(state);
            execute(admin,"drop database `"+state.schema+"`");state.databaseState="DROPPED";checkpoint.save(state);
        }
        if(account==1) {
            verifyAccountOwner(admin,state);state.accountState="DROP_STARTED";checkpoint.save(state);
            execute(admin,"drop user '"+state.account+"'@'127.0.0.1'");state.accountState="DROPPED";checkpoint.save(state);
        }
        assertEquals(0,number(admin,"select count(*) from information_schema.schemata where schema_name=?",state.schema));
        assertEquals(0,number(admin,"select count(*) from information_schema.user_attributes where user=? and host='127.0.0.1'",state.account));
    }
    private static void verifyExactGrants(Connection c,State state) throws SQLException {
        Map<String,Set<String>> expected=new HashMap<>();
        for(String table:TABLES)expected.put((state.schema+"."+table).toUpperCase(Locale.ROOT),Set.of("CREATE","INSERT","SELECT"));
        expected.put((state.schema+".gas_redeem_verification").toUpperCase(Locale.ROOT),Set.of("CREATE","INSERT","SELECT"));
        expected.put((state.schema+"."+OWNER_TABLE).toUpperCase(Locale.ROOT),Set.of("SELECT"));
        Set<String> seen=new HashSet<>();
        try(var s=c.createStatement();var rows=s.executeQuery("show grants for '"+state.account+"'@'127.0.0.1'")) {
            while(rows.next()) {
                String grant=rows.getString(1).toUpperCase(Locale.ROOT).replace("`","").replace("\\_","_");
                int on=grant.indexOf(" ON "),to=grant.indexOf(" TO ");
                assertTrue(grant.startsWith("GRANT ") && on>6 && to>on,"unexpected role or grant shape");
                assertFalse(grant.contains("WITH GRANT OPTION"));
                Set<String> permissions=new HashSet<>(Arrays.stream(grant.substring(6,on).split(",")).map(String::trim).toList());
                String target=grant.substring(on+4,to);
                if(target.equals("*.*")){assertEquals(Set.of("USAGE"),permissions);continue;}
                assertTrue(expected.containsKey(target),"unexpected restore grant target");assertEquals(expected.get(target),permissions);assertTrue(seen.add(target));
            }
        }
        assertEquals(expected.keySet(),seen,"missing exact restore grants");
    }
    private static String text(Connection c,String sql) throws SQLException {try(var s=c.createStatement();var r=s.executeQuery(sql)){assertTrue(r.next());String value=r.getString(1);assertNotNull(value);assertFalse(r.next());return value;}}
    private static void verifyDatabaseOwner(Connection c,State state) throws Exception {
        try(var s=c.createStatement();var r=s.executeQuery("select owner_token,account_name,purpose from `"+state.schema+"`."+OWNER_TABLE)) {
            assertTrue(r.next());assertEquals(state.owner,r.getString(1));assertEquals(state.account,r.getString(2));assertEquals("BACKUP_RESTORE_ONLY",r.getString(3));assertFalse(r.next());
        }
    }
    private static void verifyAccountOwner(Connection c,State state) throws Exception {
        try(var s=c.prepareStatement("select json_unquote(json_extract(attribute,'$.gasM3RestoreOwner')) from information_schema.user_attributes where user=? and host='127.0.0.1'")) {
            s.setString(1,state.account);try(var r=s.executeQuery()){assertTrue(r.next());assertEquals(state.owner,r.getString(1));assertFalse(r.next());}
        }
    }
    private static long number(Connection c,String sql,Object... args) throws SQLException {
        try(var s=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);try(var r=s.executeQuery()){assertTrue(r.next());long n=r.getLong(1);assertFalse(r.wasNull());assertFalse(r.next());return n;}}
    }
    private static void update(Connection c,String sql,Object... args) throws SQLException {try(var s=c.prepareStatement(sql)){for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);s.execute();}}
    private static void execute(Connection c,String sql) throws SQLException {try(var s=c.createStatement()){s.execute(sql);}}
}
