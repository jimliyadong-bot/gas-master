package com.gas.gas;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gas.gas.GasM4IsolationGate.*;
import com.gas.gas.GasM4IsolationLifecycle.Operations;

/** Single-process local fixture adapter. No source catalog, pooling, application beans, RPC or scheduler. */
final class GasM4OwnedJdbc implements Operations,AutoCloseable {
    static final String OWNER="502e4eb1135341798eeeb0041a188969";
    static final String OPERATOR_URL="jdbc:mysql://127.0.0.1:3306/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&allowMultiQueries=false&autoReconnect=false&connectTimeout=5000&socketTimeout=15000";
    interface Connector {Connection open() throws SQLException;}
    final GasM4IsolationGate gate;final Approval approval;
    private final Connector connector;
    private final Supplier<Instant> clock;
    private final List<GasM4FixtureSchema.Ddl> ddl;
    private final SortedSet<String> tables=new TreeSet<>();
    private final Map<Lane,String> passwords=new EnumMap<>(Lane.class);
    private Connection operator;private String instance;
    final List<String> checks=new ArrayList<>();
    GasM4OwnedJdbc(GasM4IsolationGate gate,Approval approval,Connector connector,List<GasM4FixtureSchema.Ddl> ddl) {
        this(gate,approval,connector,ddl,Instant::now);
    }
    GasM4OwnedJdbc(GasM4IsolationGate gate,Approval approval,Connector connector,List<GasM4FixtureSchema.Ddl> ddl,Supplier<Instant> clock) {
        need(OWNER.equals(gate.owner()),"OWNER");this.gate=gate;this.approval=approval;this.connector=connector;this.ddl=List.copyOf(ddl);this.clock=clock;
        for(var item:ddl)if(item.create())need(tables.add(item.table()),"TABLE_DUPLICATE");need(tables.size()==54,"TABLES");tables.add(GasM4IsolationGate.OWNER_TABLE);
        for(Target t:gate.targets()){byte[] bytes=new byte[36];new SecureRandom().nextBytes(bytes);passwords.put(t.lane(),Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)+"aA9!");}
    }
    void permit() {Instant now=clock.get();gate.requireApproval(approval,now);need(now.plusSeconds(15).isBefore(approval.expiresAt()),"WINDOW_RESERVE");}
    private Connection root() throws Exception {
        permit();if(operator==null)operator=connector.open();
        permit(); // Opening the socket may have consumed the entire remaining window; no SQL before this check.
        need(OPERATOR_URL.equals(operator.getMetaData().getURL()) && (operator.getCatalog()==null || operator.getCatalog().isEmpty()),"OPERATOR_ENDPOINT");
        List<List<String>> stamp=rawQuery(operator,"select @@server_uuid,@@version,@@read_only,@@super_read_only,@@sql_mode,@@mandatory_roles");need(stamp.size()==1,"INSTANCE");
        var row=stamp.get(0);need(row.get(0)!=null && row.get(0).matches("[0-9a-fA-F-]{36}") && row.get(2).equals("0") && row.get(3).equals("0"),"INSTANCE");
        need(!row.get(4).contains("ANSI_QUOTES") && !row.get(4).contains("NO_BACKSLASH_ESCAPES"),"SQL_MODE");
        requireNoMandatoryRoles(row.get(5));
        String[] v=row.get(1).split("[-.]");int major=Integer.parseInt(v[0]),minor=Integer.parseInt(v[1]),patch=Integer.parseInt(v[2]);
        need(major==8 && (minor>0 || patch>=21),"MYSQL_VERSION");
        if(instance==null)instance=row.get(0);else need(instance.equals(row.get(0)),"INSTANCE_CHANGED");
        permit();return operator;
    }
    String instanceDigest() throws Exception {return GasM4FixtureSchema.hash(instance.getBytes(StandardCharsets.UTF_8));}
    private static List<List<String>> rawQuery(Connection c,String sql,Object... args) throws SQLException {
        try(var s=c.prepareStatement(sql)){bind(s,args);try(var rows=s.executeQuery()){
            List<List<String>> result=new ArrayList<>();while(rows.next()){List<String> row=new ArrayList<>();for(int i=1;i<=rows.getMetaData().getColumnCount();i++)row.add(rows.getString(i));result.add(row);}return result;}}
    }
    private static int rawUpdate(Connection c,String sql,Object... args) throws SQLException {
        try(var s=c.prepareStatement(sql)){bind(s,args);return s.executeUpdate();}
    }
    private static void bind(PreparedStatement s,Object[] args)throws SQLException{for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);}
    private List<List<String>> query(String sql,Object... args)throws Exception{return rawQuery(root(),sql,args);}
    private int update(String sql,Object... args)throws Exception{return rawUpdate(root(),sql,args);}
    private long count(String sql,Object...args)throws Exception {var rows=query(sql,args);need(rows.size()==1,"COUNT");return Long.parseLong(rows.get(0).get(0));}
    private String schema(Target t){gate.runtimeUrl(t);return "`"+t.catalog()+"`";}
    String table(Target t,String name){need(tables.contains(name),"TABLE_SCOPE");return schema(t)+".`"+name+"`";}
    private String account(Target t){gate.runtimeUrl(t);return "'"+t.username()+"'@'127.0.0.1'";}
    static void requireNoMandatoryRoles(String value) {need(value!=null && value.isBlank(),"MANDATORY_ROLES");}
    static void requireMetadataGrants(List<String> grants) {
        boolean process=false,users=false;
        for(String text:grants) {
            String g=text.toUpperCase(Locale.ROOT).replace("`","");
            need(!g.startsWith("REVOKE "),"PARTIAL_REVOKE_UNSUPPORTED");
            int on=g.indexOf(" ON ");if(on<0)continue;
            String p=g.substring(0,on);boolean all=p.equals("GRANT ALL PRIVILEGES");
            need(!p.contains("("),"COLUMN_GRANT_UNSUPPORTED");
            Set<String> privileges=new HashSet<>(Arrays.asList(p.replaceFirst("^GRANT ","").split(",\\s*")));
            process|=g.contains(" ON *.* ") && (all || privileges.contains("PROCESS"));
            users|=(g.contains(" ON *.* ") || g.contains(" ON MYSQL.* ") || g.contains(" ON MYSQL.USER ")) && (all || privileges.contains("SELECT"));
        }
        need(process && users,"METADATA_VISIBILITY");
    }
    @Override public void verifyInstanceAndVisibility()throws Exception {
        requireMetadataGrants(query("show grants for current_user()").stream().map(row->row.get(0)).toList());
        // Direct base-table access (no row-filtered information_schema view) proves effective access
        // to every required non-sensitive account column, including when no names currently exist.
        var a=gate.target(Lane.TEST);var b=gate.target(Lane.VERIFY);
        var base=query("select user,host,account_locked from mysql.user where user in (?,?) and host='127.0.0.1'",a.username(),b.username());
        var visible=query("select user,host from information_schema.user_attributes where user in (?,?) and host='127.0.0.1'",a.username(),b.username());
        Set<List<String>> expected=new HashSet<>();for(var row:base)need(expected.add(List.of(row.get(0),row.get(1))),"ACCOUNT_METADATA_DUPLICATE");
        need(expected.equals(new HashSet<>(visible)) && visible.size()==base.size(),"ACCOUNT_METADATA_HIDDEN");
    }
    @Override public boolean schemaAbsent(Target t)throws Exception {schema(t);return count("select count(*) from information_schema.schemata where schema_name=?",t.catalog())==0;}
    @Override public boolean accountAbsent(Target t)throws Exception {account(t);return count("select count(*) from mysql.user where user=? and host='127.0.0.1'",t.username())==0;}
    @Override public void createSchema(Target t)throws Exception {need(schemaAbsent(t),"NAME_OCCUPIED");update("create database "+schema(t)+" character set utf8mb4 collate utf8mb4_bin");}
    @Override public void markSchemaOwner(Target t)throws Exception {
        need(count("select count(*) from information_schema.tables where table_schema=?",t.catalog())==0,"SCHEMA_NOT_EMPTY");
        update("create table "+table(t,GasM4IsolationGate.OWNER_TABLE)+" (owner_token char(32) not null primary key,baseline_kind varchar(32) not null,lane varchar(16) not null,test_username varchar(32) not null,plan_sha256 char(64) not null) engine=InnoDB");
        need(update("insert into "+table(t,GasM4IsolationGate.OWNER_TABLE)+" values(?,?,?,?,?)",gate.owner(),GasM4IsolationGate.KIND,t.lane().name(),t.username(),gate.fingerprint())==1,"OWNER_INSERT");verifySchemaOwner(t);
    }
    @Override public void createOwnedAccount(Target t)throws Exception {
        need(accountAbsent(t),"ACCOUNT_OCCUPIED");
        String attributes=new ObjectMapper().writeValueAsString(Map.of("gasM4Owner",gate.owner(),"gasM4Plan",gate.fingerprint(),"gasM4Lane",t.lane().name()));
        update("create user "+account(t)+" identified by ? attribute ?",passwords.get(t.lane()),attributes);verifyAccountOwner(t);
    }
    @Override public void verifySchemaOwner(Target t)throws Exception {
        var rows=query("select owner_token,baseline_kind,lane,test_username,plan_sha256 from "+table(t,GasM4IsolationGate.OWNER_TABLE));need(rows.size()==1,"SCHEMA_OWNER");var r=rows.get(0);
        gate.requireOwnerEvidence(t,r.get(0),r.get(1),r.get(2),r.get(3),rows.size());need(gate.fingerprint().equals(r.get(4)),"OWNER_PLAN");
    }
    @Override public void verifyAccountOwner(Target t)throws Exception {
        var rows=query("select json_unquote(json_extract(attribute,'$.gasM4Owner')),json_unquote(json_extract(attribute,'$.gasM4Plan')),json_unquote(json_extract(attribute,'$.gasM4Lane')) from information_schema.user_attributes where user=? and host='127.0.0.1'",t.username());
        need(rows.size()==1 && rows.get(0).equals(List.of(gate.owner(),gate.fingerprint(),t.lane().name())),"ACCOUNT_OWNER");
    }
    @Override public void initialize(Target t)throws Exception {
        for(var item:ddl){verifySchemaOwner(t);if(!item.create())need(count("select count(*) from "+table(t,item.table()))==0,"ALTER_NOT_EMPTY");update(GasM4FixtureSchema.qualify(item,gate,t));}
        verifySchemaOwner(t);
        need(count("select count(*) from information_schema.tables where table_schema=? and table_type='BASE TABLE'",t.catalog())==55,"TABLE_COUNT");
        need(count("select count(*) from information_schema.columns where table_schema=? and table_name='gas_pay_txn' and column_name in ('merchant_no_snapshot','merchant_channel_snapshot','currency_snapshot','gateway_mode_snapshot')",t.catalog())==4,"ROUTE_COLUMNS");
        need(update("insert into "+table(t,"gas_inventory_accounting_migration")+"(migration_key,target_version,stage,legacy_ledger_max_id,manifest_sha256,operator,prepared_at,verified_at,activated_at) values('M2_ACCOUNTING_V2',2,'ACTIVE',0,?,'TEST_ONLY_M4_NOT_A_MIGRATION',now(6),now(6),now(6))",gate.fingerprint())==1,"MIGRATION_FIXTURE");
        for(String name:List.of("sys_user","sys_role","sys_role_menu","sys_job","gas_order","gas_pay_txn","gas_refund"))need(count("select count(*) from "+table(t,name))==0,"NO_SEEDS");
    }
    @Override public void grantAndVerify(Target t)throws Exception {
        for(String name:tables){verifyAccountOwner(t);verifySchemaOwner(t);update("grant "+(readOnly(name)?"select":"select,insert,update,delete")+" on "+table(t,name)+" to "+account(t));}
        try(var c=runtime(t)){verifyGrants(c,t);}
    }
    private boolean readOnly(String name){return Set.of(GasM4IsolationGate.OWNER_TABLE,"gas_inventory_accounting_migration").contains(name);}
    Connection runtime(Target t)throws Exception {
        permit();gate.runtimeUrl(t);Connection c=DriverManager.getConnection(gate.runtimeUrl(t),t.username(),passwords.get(t.lane()));
        try{runtimeGuard(c,t);return c;}catch(Exception e){c.close();throw e;}
    }
    private void runtimeGuard(Connection c,Target t)throws Exception {
        permit();var r=rawQuery(c,"select current_user(),@@server_uuid,current_role(),@@mandatory_roles");need(r.size()==1 && instance.equals(r.get(0).get(1)) && "NONE".equals(r.get(0).get(2)),"RUNTIME_INSTANCE_ROLE");
        requireNoMandatoryRoles(r.get(0).get(3));
        gate.requireRuntimeIdentity(t,c.getMetaData().getURL(),c.getCatalog(),r.get(0).get(0));permit();
    }
    void verifyGrants(Connection c,Target t)throws Exception {
        runtimeGuard(c,t);Set<String> actual=new TreeSet<>();
        for(var row:rawQuery(c,"show grants for current_user()"))need(actual.add(canonicalGrant(row.get(0))),"GRANT_DUPLICATE");
        Set<String> expected=new TreeSet<>();String to=" TO "+t.username()+"@127.0.0.1";
        expected.add("USAGE ON *.*"+to);
        for(String name:tables)expected.add((readOnly(name)?"SELECT":"DELETE,INSERT,SELECT,UPDATE")+" ON "+t.catalog()+"."+name+to);
        need(expected.equals(actual),"EXACT_RUNTIME_GRANTS");checks.add(t.lane()+":55_TABLE_GRANTS_EXACT");
    }
    static String canonicalGrant(String value) {
        String v=value.replace("`","").replace("'","");need(v.startsWith("GRANT "),"GRANT_FORMAT");int on=v.indexOf(" ON ");need(on>6,"GRANT_FORMAT");
        SortedSet<String> privileges=new TreeSet<>();for(String p:v.substring(6,on).split(","))privileges.add(p.trim());
        return String.join(",",privileges)+v.substring(on);
    }
    @Override public void lockAccount(Target t)throws Exception {verifyAccountOwner(t);update("alter user "+account(t)+" account lock");need(count("select count(*) from mysql.user where user=? and host='127.0.0.1' and account_locked='Y'",t.username())==1,"ACCOUNT_LOCK");}
    @Override public boolean ownedSessionsAbsent()throws Exception {
        verifyInstanceAndVisibility();var a=gate.target(Lane.TEST);var b=gate.target(Lane.VERIFY);
        return count("select count(*) from information_schema.processlist where id<>connection_id() and (user in (?,?) or db in (?,?))",a.username(),b.username(),a.catalog(),b.catalog())==0;
    }
    @Override public void dropSchema(Target t)throws Exception {verifySchemaOwner(t);need(ownedSessionsAbsent(),"SESSIONS");update("drop database "+schema(t));need(schemaAbsent(t),"DROP_SCHEMA_POST");}
    @Override public void dropAccount(Target t)throws Exception {verifyAccountOwner(t);need(ownedSessionsAbsent(),"SESSIONS");for(Target item:gate.targets())need(schemaAbsent(item),"SCHEMAS_REMAIN");update("drop user "+account(t));need(accountAbsent(t),"DROP_ACCOUNT_POST");}
    void assertLockedLogin(Target t)throws Exception {
        permit();try(Connection unexpected=DriverManager.getConnection(gate.runtimeUrl(t),t.username(),passwords.get(t.lane()))) {throw new IllegalStateException("M4_LOCK_ACCEPTED_LOGIN");}
        catch(SQLException e){need(e.getErrorCode()==3118,"LOCK_LOGIN_CODE");checks.add(t.lane()+":NEW_LOGIN_FENCED");}
    }
    void probeExisting(Connection c,Target t)throws Exception {runtimeGuard(c,t);need(rawQuery(c,"select 1").get(0).get(0).equals("1"),"EXISTING_CONNECTION");checks.add("EXISTING_CONNECTION_NOT_KILLED");}
    void probes(Target t)throws Exception {
        try(Connection c=runtime(t)) {
            verifyGrants(c,t);runtimeGuard(c,t);c.setAutoCommit(false);
            try {
                denied(c,t,"update "+table(t,GasM4IsolationGate.OWNER_TABLE)+" set baseline_kind=baseline_kind");
                denied(c,t,"update "+table(t,"gas_inventory_accounting_migration")+" set stage=stage");
                Target other=gate.target(t.lane()==Lane.TEST?Lane.VERIFY:Lane.TEST);
                denied(c,t,"select * from "+table(other,GasM4IsolationGate.OWNER_TABLE));
                denied(c,t,"create table "+schema(t)+".m4_forbidden_probe(id int)");
                String payment="insert into "+table(t,"gas_pay_txn")+"(order_id,merchant_id,out_trade_no,amount,status,create_time,merchant_no_snapshot) values(1,1,'M4_PARTIAL_ROUTE',10,'SUCCESS',now(),'M4_SYNTHETIC')";
                expectedSqlError(c,t,payment,3819);checks.add(t.lane()+":PARTIAL_ROUTE_REJECTED");
                String valid="insert into "+table(t,"gas_pay_txn")+"(order_id,merchant_id,out_trade_no,amount,status,create_time,merchant_no_snapshot,merchant_channel_snapshot,currency_snapshot,gateway_mode_snapshot) values(1,1,'M4_SYNTHETIC_PAY',10,'SUCCESS',now(),'M4_SYNTHETIC','LAKALA','CNY','REAL')";
                expectedSqlError(c,t,valid.replace("'CNY','REAL'", "'CNY','MOCK'"),3819);
                runtimeUpdate(c,t,valid);checks.add(t.lane()+":REAL_ROUTE_ACCEPTED");
                runtimeUpdate(c,t,refund(t,"M4_R1",1,"a".repeat(32)));
                expectedSqlError(c,t,refund(t,"M4_R_DUP",1,3,"b".repeat(32)),1062);checks.add(t.lane()+":ORDER_SLOT_INDEPENDENT");
                expectedSqlError(c,t,refund(t,"M4_TXN_DUP",3,1,"0".repeat(32)),1062);checks.add(t.lane()+":TRANSACTION_SLOT_INDEPENDENT");
                expectedSqlError(c,t,refund(t,"M4_KEY_DUP",2,"a".repeat(32)),1062);checks.add(t.lane()+":ACTIVE_AND_ACTOR_UNIQUENESS");
                try(Connection peer=runtime(t)) {
                    runtimeGuard(peer,t);peer.setAutoCommit(false);
                    try {runtimeUpdate(peer,t,"set session innodb_lock_wait_timeout=1");expectedSqlError(peer,t,refund(t,"M4_COMPETING",1,"c".repeat(32)),1205);}
                    finally {peer.rollback();}
                }
                checks.add(t.lane()+":CONCURRENT_UNIQUE_WRITE_BLOCKED");
                runtimeUpdate(c,t,"update "+table(t,"gas_refund")+" set status='SUCCESS',channel_status='SUCCESS',channel_refund_no='MOCK_SYNTHETIC_RECEIPT',refunded_at=now(6),finalized_at=now(6) where refund_no='M4_R1'");
                expectedSqlError(c,t,refund(t,"M4_AFTER_SUCCESS",1,4,"d".repeat(32)),1062);
                expectedSqlError(c,t,refund(t,"M4_SUCCESS_TXN",4,1,"0".repeat(32)),1062);checks.add(t.lane()+":SUCCESS_RETAINS_BOTH_SLOTS");
                runtimeUpdate(c,t,refund(t,"M4_FAILED",2,"e".repeat(32)));
                runtimeUpdate(c,t,"update "+table(t,"gas_refund")+" set status='FAILED',channel_status='FAILED_FINAL',finalized_at=now(6) where refund_no='M4_FAILED'");
                runtimeUpdate(c,t,refund(t,"M4_RETRY",2,"f".repeat(32)));checks.add(t.lane()+":FAILED_FINAL_RELEASES_SLOT");
            } finally {c.rollback();} // Always roll back/close our own transaction, including on expiry. Never COMMIT after expiry.
        }
        need(count("select count(*) from "+table(t,"gas_refund"))==0 && count("select count(*) from "+table(t,"gas_pay_txn"))==0,"ROLLBACK");checks.add(t.lane()+":TRANSACTION_ROLLBACK");
    }
    private String refund(Target t,String number,long order,String key) {return refund(t,number,order,order,key);}
    String refund(Target t,String number,long order,long txn,String key) {
        need(number.matches("M4_[A-Z0-9_]+") && order>0 && txn>0 && key.matches("[0-9a-f]{32}"),"PROBE_INPUT");
        return "insert into "+table(t,"gas_refund")+"(refund_no,order_id,txn_id,amount,reason,source,status,operator,create_time,request_key,actor_id,member_id,buyer_id,station_id,merchant_id,merchant_no,out_trade_no,paid_amount,currency) values('"+number+"',"+order+","+txn+",10,'synthetic fixture','CUSTOMER','PROCESSING','m4-fixture',now(),'"+key+"',1,1,1,1,1,'M4_SYNTHETIC','M4_PAY_"+txn+"',10,'CNY')";
    }
    private int runtimeUpdate(Connection c,Target t,String sql)throws Exception{runtimeGuard(c,t);return rawUpdate(c,sql);}
    private void expectedSqlError(Connection c,Target t,String sql,int code)throws Exception {
        runtimeGuard(c,t);try {rawUpdate(c,sql);}catch(SQLException e){need(e.getErrorCode()==code,"PROBE_SQL_CODE");return;}throw new IllegalStateException("M4_EXPECTED_SQL_REJECTION_MISSING");
    }
    private void denied(Connection c,Target t,String sql)throws Exception {
        runtimeGuard(c,t);try(var s=c.createStatement()){s.execute(sql);}
        catch(SQLException e){need(Set.of(1044,1142).contains(e.getErrorCode()),"DENIAL_CODE");checks.add(t.lane()+":RUNTIME_PRIVILEGE_DENIED");return;}
        throw new IllegalStateException("M4_PRIVILEGE_UNEXPECTEDLY_ALLOWED");
    }
    @Override public void close(){passwords.clear();if(operator!=null)try{operator.close();}catch(SQLException ignored) { }}
    static void need(boolean condition,String code){if(!condition)throw new IllegalStateException("M4_"+code);}
}
