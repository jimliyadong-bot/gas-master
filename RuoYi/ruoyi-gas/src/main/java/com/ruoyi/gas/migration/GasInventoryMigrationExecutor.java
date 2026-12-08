package com.ruoyi.gas.migration;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/**
 * OFFLINE operator tool, deliberately not a Spring bean/controller/job.
 * Inspect never writes. Backfill and activation require DIFFERENT process-level approvals,
 * a reviewed manifest, local backup hash and an operator attestation of restore verification.
 * Existing business rows are only SELECTed. No DROP/TRUNCATE/old-table UPDATE, automatic repair,
 * backup restoration or automatic activation. Never run against a shared valuable database.
 */
public final class GasInventoryMigrationExecutor
{
    public static final String KEY="M2_ACCOUNTING_V2";
    private static final String DDL_SHA="5d981026ac83dba16f142897188ec49745e007b3aac70fed0abf848654cdf285";
    private static final String PREFLIGHT_SHA="73afa3d009f1e91d1e2b4c4cdd6bf8b58cca73305a2aa5eb18c1470537c7544d";
    private static final List<String> NEW_TABLES=List.of("gas_inventory_consumption","gas_inventory_allocation","gas_inventory_reservation","gas_inventory_reserve_task","gas_inventory_accounting_migration");
    // Accounting columns only: no raw callback bodies, credentials, phones or authentication material.
    private static final Map<String,String> OLD_COLUMNS=new LinkedHashMap<>();
    static {
        OLD_COLUMNS.put("sys_user","user_id"); // existence only; never read authentication fields
        OLD_COLUMNS.put("gas_buyer","buyer_id,status");
        OLD_COLUMNS.put("gas_gun","gun_id,station_id,gas_type");
        OLD_COLUMNS.put("gas_member","member_id");
        OLD_COLUMNS.put("gas_buyer_merchant","merchant_id,buyer_id,status");
        OLD_COLUMNS.put("gas_station","station_id,buyer_id,dept_id,status");
        OLD_COLUMNS.put("gas_purchase_batch","batch_id,buyer_id,station_id,gas_type,qty,unit_price,amount,version");
        OLD_COLUMNS.put("gas_purchase_receipt","receipt_id,batch_id,buyer_id,station_id,gas_type,qty,consumed,adjusted,received_at,version");
        OLD_COLUMNS.put("gas_inventory_pool","pool_id,station_id,buyer_id,gas_type,total_in,reserved,consumed,adjusted");
        OLD_COLUMNS.put("gas_inventory_ledger","ledger_id,pool_id,receipt_id,order_id,biz_type,qty,operator,create_time");
        OLD_COLUMNS.put("gas_order","order_id,source,status,buyer_id,station_id,gun_id,gas_type,member_id,unit_price,order_amount,pay_amount,est_volume,actual_volume,merchant_id,redeem_staff_id,paid_at,completed_at,closed_at");
        OLD_COLUMNS.put("gas_pay_txn","txn_id,order_id,merchant_id,amount,status,create_time");
        OLD_COLUMNS.put("gas_order_log","log_id,order_id,from_status,to_status,action,create_time");
    }

    public record PoolBalance(long poolId,long stationId,String gasType,BigDecimal totalIn,BigDecimal reserved,BigDecimal consumed,BigDecimal adjusted,BigDecimal balance) {}
    public record Report(String manifestSha256,String sourceSha256,long ledgerWatermark,Map<String,Long> counts,List<PoolBalance> pools,String stage) {}
    public record Approval(String manifestSha256,Path backupFile,String backupSha256,String restoreAttestation,String operator,boolean maintenanceWindow) {}
    private final DataSource datasource;
    private final String catalog;
    private final List<String> preflight;
    private final List<String> ddl;
    private final String implementationSha;

    public GasInventoryMigrationExecutor(DataSource datasource,Path sqlDirectory) throws Exception
    {
        this(datasource,sqlDirectory,"ry");
    }

    /** Explicitly isolated rehearsal only. Does not create/drop databases or enable the ry write flags. */
    public static GasInventoryMigrationExecutor forRehearsal(DataSource datasource,Path sqlDirectory,String catalog) throws Exception
    {
        requirePermission("GAS_ALLOW_M2_REHEARSAL");
        require(catalog!=null && catalog.matches("ry_m2_rehearsal_[0-9a-f]{32}"),"INVALID_REHEARSAL_TARGET");
        return new GasInventoryMigrationExecutor(datasource,sqlDirectory,catalog);
    }

    private GasInventoryMigrationExecutor(DataSource datasource,Path sqlDirectory,String catalog) throws Exception
    {
        this.catalog=catalog;
        this.datasource=Objects.requireNonNull(datasource);
        this.ddl=statements(checked(sqlDirectory.resolve("gas_m2_inventory_accounting_upgrade.sql"),DDL_SHA));
        this.preflight=statements(checked(sqlDirectory.resolve("gas_m2_inventory_accounting_preflight.sql"),PREFLIGHT_SHA));
        require(ddl.size()==5 && preflight.size()==14,"SCRIPT_CONTRACT_CHANGED");
        require(preflight.stream().allMatch(s -> s.startsWith("select ") || s.startsWith("with ")),"NOT_READ_ONLY_SCRIPT");
        try(InputStream in=GasInventoryMigrationExecutor.class.getResourceAsStream("GasInventoryMigrationExecutor.class")) {
            require(in!=null,"IMPLEMENTATION_HASH_UNAVAILABLE"); this.implementationSha=hex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));
        }
    }

    /** Consistent read-only snapshot; no prepare marker, backup creation or data mutation. */
    public Report inspect() throws Exception
    {
        try(Connection c=connect()) {
            c.setReadOnly(true); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
            try {
                verifySchema(c);
                Report report=snapshot(c,false);
                require(!"ACTIVE".equals(report.stage()),"ALREADY_ACTIVE_DO_NOT_MIGRATE");
                preflight(c);
                if("VERIFIED".equals(report.stage())) { require(manifest(c).equals(report.manifestSha256()),"VERIFIED_SOURCE_DRIFT"); verifyMappings(c); }
                else requireEmptyTargets(c,false);
                // MySQL rejects even EXPLAIN INSERT inside READ ONLY. Validate SELECT and target
                // metadata separately; never weaken the read-only transaction to plan a write.
                for(String sql:mappingStatements()) {
                    String target=sql.substring("insert into ".length(),sql.indexOf('('));
                    String columns=sql.substring(sql.indexOf('(')+1,sql.indexOf(')'));
                    rows(c,"select "+columns+" from "+target+" limit 0");
                    String source=sql.substring(sql.indexOf("select "));
                    rows(c,"explain "+source);
                    try(Statement s=statement(c);ResultSet r=s.executeQuery(source+" limit 0")) {
                        require(columns.split(",").length==r.getMetaData().getColumnCount(),"MAPPING_COLUMN_COUNT");
                    }
                }
                for(String sql:verificationQueries()) rows(c,"explain "+sql);
                c.rollback();
                return report;
            } finally { c.rollback(); }
        }
    }

    public Report backfill(Approval approval) throws Exception
    {
        writePermission("GAS_ALLOW_M2_BACKFILL"); validateApproval(approval);
        try(Connection c=connect()) {
            acquire(c);
            try {
                c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
                verifySchema(c); maintenance(c);
                rows(c,"select migration_key from gas_inventory_accounting_migration for update");
                Report before=snapshot(c,true);
                require(before.manifestSha256().equals(approval.manifestSha256()),"APPROVED_MANIFEST_CHANGED");
                preflight(c);
                if("VERIFIED".equals(before.stage())) {
                    require(manifest(c).equals(before.manifestSha256()),"VERIFIED_SOURCE_DRIFT"); lockTargets(c); verifyMappings(c); c.rollback(); return before;
                }
                require(before.stage()==null || "PREPARED".equals(before.stage()),"MIGRATION_STAGE_FORBIDS_BACKFILL");
                requireEmptyTargets(c,true);
                if(before.stage()==null) {
                    update(c,"insert into gas_inventory_accounting_migration(migration_key,target_version,stage,legacy_ledger_max_id,manifest_sha256,operator,prepared_at) values(?,2,'PREPARED',?,?,?,sysdate(6))",KEY,before.ledgerWatermark(),before.manifestSha256(),approval.operator());
                } else require(manifest(c).equals(before.manifestSha256()),"PREPARED_SOURCE_DRIFT");
                // Keep a PREPARED record if mapping later fails. No mappings have been written yet.
                c.commit();
                maintenance(c);
                lockMarker(c,"PREPARED");
                Report locked=snapshot(c,true); // full source locking reads pin rows AND insertion gaps until commit
                require(locked.manifestSha256().equals(before.manifestSha256()),"SOURCE_CHANGED_BETWEEN_PHASES");
                preflight(c); requireEmptyTargets(c,true);
                for(String sql:mappingStatements()) execute(c,sql);
                verifyMappings(c);
                require(snapshot(c,true).manifestSha256().equals(before.manifestSha256()),"LEGACY_ACCOUNTING_CHANGED");
                update(c,"update gas_inventory_accounting_migration set stage='VERIFIED',verified_at=sysdate(6) where migration_key=? and stage='PREPARED' and manifest_sha256=?",KEY,before.manifestSha256());
                c.commit();
                return new Report(before.manifestSha256(),before.sourceSha256(),before.ledgerWatermark(),before.counts(),before.pools(),"VERIFIED");
            } finally { c.rollback(); release(c); }
        }
    }

    /** Separate explicitly approved cutover; does not start applications or perform payment IO. */
    public void activate(Approval approval) throws Exception
    {
        writePermission("GAS_ALLOW_M2_ACTIVATE"); validateApproval(approval);
        try(Connection c=connect()) {
            acquire(c);
            try {
                c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setAutoCommit(false);
                verifySchema(c); maintenance(c); lockMarker(c,"VERIFIED");
                Report current=snapshot(c,true);
                require(current.manifestSha256().equals(approval.manifestSha256()) && manifest(c).equals(current.manifestSha256()),"ACTIVATION_SOURCE_DRIFT");
                preflight(c); lockTargets(c); verifyMappings(c);
                update(c,"update gas_inventory_accounting_migration set stage='ACTIVE',activated_at=sysdate(6) where migration_key=? and stage='VERIFIED' and manifest_sha256=?",KEY,current.manifestSha256());
                c.commit();
            } finally { c.rollback(); release(c); }
        }
    }

    private Connection connect() throws Exception
    {
        Connection c=datasource.getConnection();
        try {
            var uri=java.net.URI.create(c.getMetaData().getURL().substring(5));
            require("127.0.0.1".equals(uri.getHost()) && uri.getPort()==3306 && ("/"+catalog).equals(uri.getPath()) && catalog.equals(c.getCatalog()),"UNAPPROVED_TARGET");
            require("MySQL".equals(c.getMetaData().getDatabaseProductName()) && c.getMetaData().getDatabaseMajorVersion()==8,"MYSQL8_REQUIRED");
            require(c.getAutoCommit(),"CALLER_TRANSACTION_NOT_ALLOWED");
            execute(c,"set session innodb_lock_wait_timeout=15");
            execute(c,"set session lock_wait_timeout=15");
            return c;
        } catch(Exception e) { c.close(); throw e; }
    }

    private Report snapshot(Connection c,boolean lock) throws Exception
    {
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        field(digest,implementationSha); field(digest,DDL_SHA); field(digest,PREFLIGHT_SHA);
        Map<String,Long> counts=new LinkedHashMap<>(); List<PoolBalance> pools=new ArrayList<>();
        for(var entry:OLD_COLUMNS.entrySet()) {
            String table=entry.getKey(), columns=entry.getValue();
            field(digest,table); field(digest,createTable(c,table));
            long count=0;
            try(Statement s=statement(c);ResultSet r=s.executeQuery("select "+columns+" from "+table+" order by "+columns.split(",")[0]+(lock?" for share":""))) {
                while(r.next()) {
                    require(++count<=100000,"DATASET_REQUIRES_SEPARATE_BATCH_DESIGN");
                    for(int i=1;i<=r.getMetaData().getColumnCount();i++) field(digest,r.getString(i));
                    if("gas_inventory_pool".equals(table)) pools.add(new PoolBalance(r.getLong(1),r.getLong(2),r.getString(4),r.getBigDecimal(5),r.getBigDecimal(6),r.getBigDecimal(7),r.getBigDecimal(8),r.getBigDecimal(5).add(r.getBigDecimal(8)).subtract(r.getBigDecimal(7))));
                }
            }
            counts.put(table,count); field(digest,Long.toString(count));
        }
        for(String table:NEW_TABLES) { field(digest,table); field(digest,stableCreate(createTable(c,table))); }
        String sourceSha=hex(digest.digest());
        MessageDigest manifest=MessageDigest.getInstance("SHA-256");
        field(manifest,"127.0.0.1:3306/"+catalog); field(manifest,sourceSha);
        return new Report(hex(manifest.digest()),sourceSha,scalar(c,"select coalesce(max(ledger_id),0) from gas_inventory_ledger"),Collections.unmodifiableMap(counts),List.copyOf(pools),stage(c));
    }

    private void preflight(Connection c) throws Exception
    {
        for(int i=2;i<preflight.size();i++) require(rows(c,preflight.get(i))==0,"PREFLIGHT_Q"+(i-1)+"_BLOCKED");
        List<String> extra=additionalPreflightQueries();
        for(int i=0;i<extra.size();i++) require(rows(c,extra.get(i))==0,"ADDITIONAL_PREFLIGHT_"+i);
    }

    public static List<String> additionalPreflightQueries()
    {
        return List.of(
            "select t.txn_id from gas_pay_txn t left join gas_order o on o.order_id=t.order_id where t.status='SUCCESS' and (o.order_id is null or o.status not in ('PAID','COMPLETED','REFUNDING','REFUNDED','CLOSED'))",
            "select o.order_id from gas_order o left join gas_gun g on g.gun_id=o.gun_id left join gas_member m on m.member_id=o.member_id left join gas_buyer_merchant b on b.merchant_id=o.merchant_id where g.gun_id is null or m.member_id is null or g.station_id<>o.station_id or g.gas_type<>o.gas_type or (o.status in ('PAID','COMPLETED','REFUNDING','REFUNDED') and (b.merchant_id is null or b.buyer_id<>o.buyer_id))",
            "select ledger_id from gas_inventory_ledger where create_time is null or operator is null or trim(operator)='' or (biz_type in ('IN','RESERVE','RELEASE','CONSUME') and qty<=0)",
            "select s.buyer_id from (select buyer_id from gas_station union select buyer_id from gas_inventory_pool union select buyer_id from gas_order union select buyer_id from gas_buyer_merchant union select buyer_id from gas_purchase_batch union select buyer_id from gas_purchase_receipt) s left join gas_buyer b on b.buyer_id=s.buyer_id where b.buyer_id is null",
            "select o.order_id from gas_order o left join sys_user u on u.user_id=o.redeem_staff_id where o.status='COMPLETED' and u.user_id is null"
        );
    }

    /** Exactly four append-only projections; no balance change and no synthetic CONSUME_TOTAL. */
    public static List<String> mappingStatements()
    {
        return List.of(
            "insert into gas_inventory_consumption(order_id,pool_id,accounting_version,actual_qty,pending_qty,total_ledger_id,occurred_at,operator,create_time,update_time) select o.order_id,min(l.pool_id),1,o.actual_volume,0,null,o.completed_at,min(l.operator),sysdate(6),sysdate(6) from gas_order o join gas_inventory_ledger l on l.order_id=o.order_id and l.biz_type='CONSUME' where o.status='COMPLETED' group by o.order_id,o.actual_volume,o.completed_at",
            "insert into gas_inventory_allocation(order_id,pool_id,receipt_id,qty,allocation_kind,source_ledger_id,allocated_at,operator,create_time) select order_id,pool_id,receipt_id,qty,'LEGACY',ledger_id,create_time,operator,sysdate(6) from gas_inventory_ledger where biz_type='CONSUME'",
            "insert into gas_inventory_reservation(order_id,pool_id,accounting_version,reserved_qty,ended_qty,reserve_ledger_id,end_kind,end_ledger_id,reserved_at,ended_at,create_time,update_time) select o.order_id,l.pool_id,1,l.qty,case when o.status in ('COMPLETED','CLOSED','REFUNDED') then l.qty else 0 end,l.ledger_id,case when o.status='COMPLETED' then 'LEGACY_CONSUME' when o.status in ('CLOSED','REFUNDED') then 'LEGACY_RELEASE' else null end,null,l.create_time,case when o.status='COMPLETED' then o.completed_at when o.status in ('CLOSED','REFUNDED') then (select max(e.create_time) from gas_inventory_ledger e where e.order_id=o.order_id and e.biz_type='RELEASE') else null end,sysdate(6),sysdate(6) from gas_order o join gas_inventory_ledger l on l.order_id=o.order_id and l.biz_type='RESERVE'",
            "insert into gas_inventory_reserve_task(order_id,pool_id,pay_txn_id,expected_qty,task_status,failure_count,next_retry_at,completed_at,create_time,update_time) select o.order_id,p.pool_id,t.txn_id,o.est_volume,case when r.order_id is not null then 'DONE' when o.status='PAID' then 'PENDING' when o.status='REFUNDING' then 'PAUSED' else 'CANCELLED' end,0,case when r.order_id is null and o.status='PAID' then sysdate(6) else null end,case when r.order_id is not null or o.status='REFUNDED' then sysdate(6) else null end,sysdate(6),sysdate(6) from gas_order o join gas_inventory_pool p on p.station_id=o.station_id and p.gas_type=o.gas_type join gas_pay_txn t on t.order_id=o.order_id and t.status='SUCCESS' left join gas_inventory_reservation r on r.order_id=o.order_id where o.status in ('PAID','COMPLETED','REFUNDING','REFUNDED')"
        );
    }

    private void verifyMappings(Connection c) throws Exception
    {
        require(scalar(c,"select count(*) from gas_inventory_consumption")==scalar(c,"select count(*) from gas_order where status='COMPLETED'"),"CONSUMPTION_CARDINALITY");
        require(scalar(c,"select count(*) from gas_inventory_allocation")==scalar(c,"select count(*) from gas_inventory_ledger where biz_type='CONSUME'"),"ALLOCATION_CARDINALITY");
        require(scalar(c,"select count(*) from gas_inventory_reservation")==scalar(c,"select count(*) from gas_inventory_ledger where biz_type='RESERVE'"),"RESERVATION_CARDINALITY");
        require(scalar(c,"select count(*) from gas_inventory_reserve_task")==scalar(c,"select count(*) from gas_order where status in ('PAID','COMPLETED','REFUNDING','REFUNDED')"),"TASK_CARDINALITY");
        List<String> checks=verificationQueries();
        for(int i=0;i<checks.size();i++) require(rows(c,checks.get(i))==0,"MAPPING_INVARIANT_"+i);
    }

    public static List<String> verificationQueries()
    {
        return List.of(
            "select c.order_id from gas_inventory_consumption c left join gas_order o on o.order_id=c.order_id left join gas_inventory_pool p on p.pool_id=c.pool_id where o.order_id is null or p.pool_id is null or o.status<>'COMPLETED' or c.accounting_version<>1 or c.pending_qty<>0 or c.total_ledger_id is not null or c.actual_qty<>o.actual_volume or c.occurred_at<>o.completed_at or not(binary c.operator <=> (select binary min(l.operator) from gas_inventory_ledger l where l.order_id=c.order_id and l.biz_type='CONSUME')) or o.station_id<>p.station_id or o.gas_type<>p.gas_type or o.buyer_id<>p.buyer_id or c.actual_qty<>(select coalesce(sum(a.qty),0) from gas_inventory_allocation a where a.order_id=c.order_id)",
            "select a.allocation_id from gas_inventory_allocation a left join gas_inventory_ledger l on l.ledger_id=a.source_ledger_id left join gas_inventory_consumption c on c.order_id=a.order_id where l.ledger_id is null or c.order_id is null or l.biz_type<>'CONSUME' or a.allocation_kind<>'LEGACY' or a.order_id<>l.order_id or a.pool_id<>l.pool_id or a.pool_id<>c.pool_id or a.receipt_id<>l.receipt_id or a.qty<>l.qty or a.allocated_at<>l.create_time or binary a.operator<>binary l.operator",
            "select r.order_id from gas_inventory_reservation r left join gas_inventory_ledger l on l.ledger_id=r.reserve_ledger_id left join gas_order o on o.order_id=r.order_id where l.ledger_id is null or o.order_id is null or l.biz_type<>'RESERVE' or l.order_id<>r.order_id or l.pool_id<>r.pool_id or r.accounting_version<>1 or r.reserved_qty<>l.qty or r.reserved_at<>l.create_time or r.end_ledger_id is not null or r.ended_qty<>case when o.status in ('COMPLETED','CLOSED','REFUNDED') then r.reserved_qty else 0 end or not(r.end_kind <=> case when o.status='COMPLETED' then 'LEGACY_CONSUME' when o.status in ('CLOSED','REFUNDED') then 'LEGACY_RELEASE' else null end) or not(r.ended_at <=> case when o.status='COMPLETED' then o.completed_at when o.status in ('CLOSED','REFUNDED') then (select max(e.create_time) from gas_inventory_ledger e where e.order_id=o.order_id and e.biz_type='RELEASE') else null end)",
            "select p.pool_id from gas_inventory_pool p where p.reserved<>(select coalesce(sum(r.reserved_qty-r.ended_qty),0) from gas_inventory_reservation r where r.pool_id=p.pool_id) or p.consumed<>(select coalesce(sum(c.actual_qty),0) from gas_inventory_consumption c where c.pool_id=p.pool_id) or p.total_in+p.adjusted-p.consumed<>(select coalesce(sum(r.qty+r.adjusted-r.consumed),0) from gas_purchase_receipt r where r.station_id=p.station_id and r.gas_type=p.gas_type)",
            "select r.receipt_id from gas_purchase_receipt r where r.consumed<>(select coalesce(sum(a.qty),0) from gas_inventory_allocation a where a.receipt_id=r.receipt_id)",
            "select t.order_id from gas_inventory_reserve_task t left join gas_order o on o.order_id=t.order_id left join gas_pay_txn p on p.txn_id=t.pay_txn_id left join gas_inventory_pool pool on pool.pool_id=t.pool_id left join gas_inventory_reservation r on r.order_id=t.order_id where o.order_id is null or p.txn_id is null or pool.pool_id is null or p.order_id<>t.order_id or p.status<>'SUCCESS' or o.status not in ('PAID','COMPLETED','REFUNDING','REFUNDED') or not(p.amount <=> o.pay_amount) or not(p.merchant_id <=> o.merchant_id) or pool.station_id<>o.station_id or pool.gas_type<>o.gas_type or t.expected_qty<>o.est_volume or t.failure_count<>0 or t.last_error_code is not null or t.last_attempt_at is not null or (t.task_status<>'PENDING' and t.next_retry_at is not null) or (t.task_status='PENDING' and (t.next_retry_at is null or t.next_retry_at>sysdate(6))) or (t.task_status in ('DONE','CANCELLED') and t.completed_at is null) or (t.task_status in ('PENDING','PAUSED') and t.completed_at is not null) or t.task_status<>case when r.order_id is not null then 'DONE' when o.status='PAID' then 'PENDING' when o.status='REFUNDING' then 'PAUSED' else 'CANCELLED' end",
            "select o.order_id from gas_order o left join gas_inventory_reserve_task t on t.order_id=o.order_id where o.status in ('PAID','COMPLETED','REFUNDING','REFUNDED') and t.order_id is null"
        );
    }

    private void lockTargets(Connection c) throws Exception
    {
        for(String table:NEW_TABLES.subList(0,4)) rows(c,"select "+(table.endsWith("allocation")?"allocation_id":"order_id")+" from "+table+" for update");
    }
    private void requireEmptyTargets(Connection c,boolean lock) throws Exception
    {
        for(String table:NEW_TABLES.subList(0,4)) require(rows(c,"select "+(table.endsWith("allocation")?"allocation_id":"order_id")+" from "+table+(lock?" for update":""))==0,"NONEMPTY_MAPPING_TARGET");
    }
    private void maintenance(Connection c) throws Exception
    {
        require(scalar(c,"select count(*) from information_schema.user_privileges where privilege_type='PROCESS' and grantee=concat(quote(substring_index(current_user(),'@',1)),'@',quote(substring_index(current_user(),'@',-1)))")==1,"PROCESS_VISIBILITY_REQUIRED");
        // Original ry policy remains strict. A private random rehearsal schema must not require
        // stopping unrelated local projects; its other sessions/events are still rejected.
        String sessionScope="ry".equals(catalog)?"":" and db='"+catalog+"'";
        String eventScope="ry".equals(catalog)?"":" and event_schema='"+catalog+"'";
        require(scalar(c,"select count(*) from information_schema.processlist where id<>connection_id() and user not in ('event_scheduler','system user')"+sessionScope)==0,"OTHER_DATABASE_SESSION");
        require(scalar(c,"select count(*) from information_schema.events where status='ENABLED'"+eventScope)==0,"VISIBLE_DATABASE_EVENT_ENABLED");
    }
    private void lockMarker(Connection c,String expected) throws Exception
    {
        try(Statement s=statement(c);ResultSet r=s.executeQuery("select stage from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2' for update")) {
            require(r.next() && expected.equals(r.getString(1)),"WRONG_MIGRATION_STAGE");
        }
    }
    private String stage(Connection c) throws Exception
    {
        try(Statement s=statement(c);ResultSet r=s.executeQuery("select stage from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2'")) { return r.next()?r.getString(1):null; }
    }
    private String manifest(Connection c) throws Exception
    {
        try(Statement s=statement(c);ResultSet r=s.executeQuery("select manifest_sha256 from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2'")) { require(r.next(),"MISSING_MANIFEST"); return r.getString(1); }
    }
    private String lockName() { return "ry".equals(catalog)?"gas_m2_accounting_migration":"gas_m2_"+catalog; }
    private void acquire(Connection c) throws Exception { require(scalar(c,"select get_lock('"+lockName()+"',0)")==1,"MIGRATION_LOCK_BUSY"); }
    private void release(Connection c) throws Exception { scalar(c,"select release_lock('"+lockName()+"')"); }
    private void writePermission(String normalFlag) { requirePermission("ry".equals(catalog)?normalFlag:"GAS_ALLOW_M2_REHEARSAL"); }

    private void verifySchema(Connection c) throws Exception
    {
        for(int i=0;i<NEW_TABLES.size();i++) {
            String table=NEW_TABLES.get(i),definition=ddl.get(i);
            require(scalar(c,"select count(*) from information_schema.tables where table_schema=database() and table_name='"+table+"' and engine='InnoDB'")==1,"NEW_TABLE_ENGINE");
            Map<String,String> expected=new LinkedHashMap<>(),actual=new LinkedHashMap<>();
            var columns=Pattern.compile("(?m)^    (\\w+) (bigint|tinyint|int|decimal|varchar|char|datetime)(?:\\(([^)]+)\\))? ([^\\n]+)").matcher(definition);
            while(columns.find()) {
                String tail=columns.group(4); var defaultMatch=Pattern.compile("default (-?\\d+(?:\\.\\d+)?)").matcher(tail);
                String value=defaultMatch.find()?defaultMatch.group(1):null;
                expected.put(columns.group(1),columnSignature(columns.group(2),columns.group(3)==null?"":columns.group(3),tail.contains("not null")?"NO":"YES",tail.contains("collate ascii_bin")?"ascii_bin":"",value,tail.contains("auto_increment")?"auto_increment":""));
            }
            try(Statement s=statement(c);ResultSet r=s.executeQuery("select column_name,data_type,is_nullable,character_maximum_length,numeric_precision,numeric_scale,datetime_precision,collation_name,column_default,extra from information_schema.columns where table_schema=database() and table_name='"+table+"' order by ordinal_position")) {
                while(r.next()) { String type=r.getString(2); String size=switch(type) {case "varchar","char" -> r.getString(4);case "decimal" -> r.getString(5)+","+r.getString(6);case "datetime" -> r.getString(7);default -> "";}; actual.put(r.getString(1),columnSignature(type,size,r.getString(3),r.getString(8),r.getString(9),r.getString(10))); }
            }
            require(!expected.isEmpty() && expected.equals(actual),"NEW_TABLE_COLUMNS");
            Map<String,String> keys=new LinkedHashMap<>(),realKeys=new LinkedHashMap<>();
            var indexes=Pattern.compile("(?m)^    (primary key|unique key (\\w+)|key (\\w+)) \\(([^)]+)\\)").matcher(definition);
            while(indexes.find()) keys.put(indexes.group(2)!=null?indexes.group(2):indexes.group(3)!=null?indexes.group(3):"PRIMARY",(indexes.group(3)==null?"0":"1")+"|"+indexes.group(4).replace(" ",""));
            try(Statement s=statement(c);ResultSet r=s.executeQuery("select index_name,column_name,non_unique from information_schema.statistics where table_schema=database() and table_name='"+table+"' order by index_name,seq_in_index")) {
                while(r.next()) {String name=r.getString(1);realKeys.put(name,realKeys.containsKey(name)?realKeys.get(name)+","+r.getString(2):r.getString(3)+"|"+r.getString(2));}
            }
            require(keys.equals(realKeys),"NEW_TABLE_KEYS");
            Map<String,String> expectedChecks=new LinkedHashMap<>(),actualChecks=new LinkedHashMap<>();
            var constraints=Pattern.compile("constraint (ck_m2_\\w+) check \\(").matcher(definition);
            while(constraints.find()) {
                int start=constraints.end()-1,end=closingParen(definition,start);
                expectedChecks.put(constraints.group(1),canonicalCheck(definition.substring(start+1,end)));
            }
            try(Statement s=statement(c);ResultSet r=s.executeQuery("select t.constraint_name,c.check_clause,t.enforced from information_schema.table_constraints t join information_schema.check_constraints c on c.constraint_schema=t.constraint_schema and c.constraint_name=t.constraint_name where t.constraint_schema=database() and t.table_name='"+table+"' and t.constraint_type='CHECK'")) {
                while(r.next()) {require("YES".equals(r.getString(3)),"CHECK_NOT_ENFORCED");actualChecks.put(r.getString(1),canonicalCheck(r.getString(2)));}
            }
            require(expectedChecks.equals(actualChecks),"CHECK_DEFINITION_CHANGED:"+table);
        }
        for(String table:OLD_COLUMNS.keySet()) require(scalar(c,"select count(*) from information_schema.tables where table_schema=database() and table_name='"+table+"' and engine='InnoDB'")==1,"LEGACY_TABLE_ENGINE");
    }

    public static String columnSignature(String type,String size,String nullable,String collation,String defaultValue,String extra)
    {
        String value=defaultValue;
        if(value!=null && value.matches("-?\\d+(?:\\.\\d+)?")) value=new BigDecimal(value).stripTrailingZeros().toPlainString();
        return type+"|"+size+"|"+nullable+"|"+("ascii_bin".equals(collation)?collation:"")+"|"+(value==null?"N":"V:"+value)+"|"+extra;
    }

    /** Normalize MySQL's redundant parentheses/charset prefixes, preserving boolean grouping and literal case. */
    public static String canonicalCheck(String expression)
    {
        // MySQL 8.3 CHECK_CLAUSE escapes its SQL string representation. Decode ONE layer,
        // retaining inner SQL escapes; blindly replacing every backslash would change literals.
        StringBuilder decoded=new StringBuilder();
        for(int i=0;i<expression.length();i++) {
            char ch=expression.charAt(i);
            if(ch=='\\' && i+1<expression.length() && (expression.charAt(i+1)=='\\' || expression.charAt(i+1)=='\'')) decoded.append(expression.charAt(++i));
            else decoded.append(ch);
        }
        return canonicalCheckExpression(decoded.toString());
    }
    private static String canonicalCheckExpression(String expression)
    {
        String text=stripSqlIdentifierQuotes(expression).trim();
        while(text.startsWith("(") && closingParen(text,0)==text.length()-1) text=text.substring(1,text.length()-1).trim();
        for(String op:List.of("or","and")) {
            int depth=0,start=0;boolean quoted=false;List<String> parts=new ArrayList<>();
            for(int i=0;i<text.length();i++) {
                char ch=text.charAt(i);
                if(quoted && ch=='\\' && i+1<text.length()) {i++;continue;}
                if(ch=='\'' && quoted && i+1<text.length() && text.charAt(i+1)=='\'') {i++;continue;}
                if(ch=='\'') quoted=!quoted;
                if(quoted) continue;
                if(ch=='(')depth++;if(ch==')')depth--;
                if(depth==0 && text.regionMatches(true,i,op,0,op.length()) && i>0 && Character.isWhitespace(text.charAt(i-1)) && i+op.length()<text.length() && Character.isWhitespace(text.charAt(i+op.length()))) {
                    parts.add(canonicalCheckExpression(text.substring(start,i)));start=i+op.length();i=start-1;
                }
            }
            if(!parts.isEmpty()) {parts.add(canonicalCheckExpression(text.substring(start)));return op+parts;}
        }
        StringBuilder atom=new StringBuilder();boolean quoted=false;
        for(int i=0;i<text.length();i++) {
            char ch=text.charAt(i);
            if(quoted && ch=='\\' && i+1<text.length()) {atom.append(ch).append(text.charAt(++i));continue;}
            if(ch=='\'')quoted=!quoted;
            if(quoted || !Character.isWhitespace(ch))atom.append(quoted?ch:Character.toLowerCase(ch));
        }
        return atom.toString();
    }
    private static String stripSqlIdentifierQuotes(String text)
    {
        StringBuilder result=new StringBuilder();boolean quoted=false;
        for(int i=0;i<text.length();i++) {
            char ch=text.charAt(i);
            if(quoted) {
                result.append(ch);
                if(ch=='\\' && i+1<text.length()) result.append(text.charAt(++i));
                else if(ch=='\'' && i+1<text.length() && text.charAt(i+1)=='\'') result.append(text.charAt(++i));
                else if(ch=='\'') quoted=false;
            } else if(ch=='\'') {quoted=true;result.append(ch);}
            else if(ch!='`') {
                boolean prefix=false;
                for(String charset:List.of("_ascii","_utf8mb4","_utf8mb3")) {
                    if(text.regionMatches(true,i,charset,0,charset.length()) && i+charset.length()<text.length() && text.charAt(i+charset.length())=='\'') {i+=charset.length()-1;prefix=true;break;}
                }
                if(!prefix) result.append(ch);
            }
        }
        return result.toString();
    }
    private static int closingParen(String text,int start)
    {
        int depth=0;boolean quoted=false;
        for(int i=start;i<text.length();i++) {char ch=text.charAt(i);if(quoted && ch=='\\' && i+1<text.length()) {i++;continue;} if(ch=='\'' && quoted && i+1<text.length() && text.charAt(i+1)=='\'') {i++;continue;} if(ch=='\'')quoted=!quoted;if(!quoted){if(ch=='(')depth++;if(ch==')' && --depth==0)return i;}}
        throw new IllegalStateException("M2_MIGRATION_UNBALANCED_CHECK");
    }

    private static void validateApproval(Approval a) throws Exception
    {
        require(a!=null && a.maintenanceWindow() && a.operator()!=null && !a.operator().isBlank() && a.operator().length()<=64,"MAINTENANCE_APPROVAL_REQUIRED");
        require(a.manifestSha256()!=null && a.manifestSha256().matches("[0-9a-f]{64}"),"MANIFEST_REQUIRED");
        require(("RESTORE_CHECKED:"+a.manifestSha256()).equals(a.restoreAttestation()),"RESTORE_ATTESTATION_REQUIRED");
        require(a.backupFile()!=null && a.backupFile().toString().matches("^[A-Za-z]:[\\\\/].*") && !Files.isSymbolicLink(a.backupFile()),"LOCAL_BACKUP_REQUIRED");
        require(Files.isRegularFile(a.backupFile()) && Files.size(a.backupFile())>0,"BACKUP_MISSING");
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        try(InputStream in=Files.newInputStream(a.backupFile())) { byte[] bytes=new byte[8192]; int n; while((n=in.read(bytes))!=-1) hash.update(bytes,0,n); }
        require(hex(hash.digest()).equals(a.backupSha256()),"BACKUP_HASH_MISMATCH");
    }
    private static void requirePermission(String flag) { if(!"true".equals(System.getenv(flag))) throw new SecurityException(flag+" must be separately approved and set explicitly"); }
    private static String checked(Path path,String sha) throws Exception { String text=Files.readString(path,StandardCharsets.UTF_8); require(hex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))).equals(sha),"REVIEWED_SQL_CHANGED"); return text; }
    public static List<String> statements(String source)
    {
        String text=source.lines().filter(s->!s.stripLeading().startsWith("--")).collect(java.util.stream.Collectors.joining("\n"));
        require(!text.contains("/*"),"UNSUPPORTED_SQL_COMMENT");
        List<String> result=new ArrayList<>(); StringBuilder part=new StringBuilder(); boolean quoted=false;
        for(int i=0;i<text.length();i++) { char ch=text.charAt(i); if(ch=='\'' && quoted && i+1<text.length() && text.charAt(i+1)=='\'') {part.append("''");i++;continue;} if(ch=='\'') quoted=!quoted; if(ch==';' && !quoted) {if(!part.toString().isBlank())result.add(part.toString().trim());part.setLength(0);} else part.append(ch); }
        require(!quoted && part.toString().isBlank(),"UNTERMINATED_SQL"); return result;
    }
    private static String stableCreate(String sql) { return sql.replaceAll("(?i) AUTO_INCREMENT=\\d+",""); }
    private static String createTable(Connection c,String table) throws Exception { try(Statement s=statement(c);ResultSet r=s.executeQuery("show create table "+table)) {require(r.next(),"TABLE_MISSING");return r.getString(2);} }
    private static Statement statement(Connection c) throws SQLException { Statement s=c.createStatement();s.setQueryTimeout(30);return s; }
    private static long rows(Connection c,String sql) throws Exception {try(Statement s=statement(c);ResultSet r=s.executeQuery(sql)) {long n=0;while(r.next())n++;return n;} }
    private static long scalar(Connection c,String sql) throws Exception {try(Statement s=statement(c);ResultSet r=s.executeQuery(sql)) {require(r.next(),"SCALAR_MISSING");long n=r.getLong(1);require(!r.wasNull(),"SCALAR_NULL");return n;} }
    private static void execute(Connection c,String sql) throws Exception {try(Statement s=statement(c)) {s.execute(sql);} }
    private static void update(Connection c,String sql,Object... args) throws Exception {try(PreparedStatement s=c.prepareStatement(sql)) {s.setQueryTimeout(30);for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);require(s.executeUpdate()==1,"MIGRATION_ROW_CONFLICT");} }
    private static void field(MessageDigest digest,String value) {byte[] b=value==null?null:value.getBytes(StandardCharsets.UTF_8);digest.update(ByteBuffer.allocate(4).putInt(b==null?-1:b.length).array());if(b!=null)digest.update(b);}
    private static String hex(byte[] digest) {return HexFormat.of().formatHex(digest);}
    private static void require(boolean condition,String code) {if(!condition)throw new IllegalStateException("M2_MIGRATION_"+code);}
}
