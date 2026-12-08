package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import com.fasterxml.jackson.databind.*;
import com.ruoyi.gas.migration.GasInventoryMigrationExecutor;

/** Narrow archive: empty accounting, complete ACTIVE receipt, identity IDs only.
 * It is NOT an identity backup or a general database backup. Never restore it into ry.
 */
final class GasM3BackupArchive
{
    static final String CANDIDATE_SHA="9b0a6860afa6d57836e6673b67e836d92049e259e83af3baddb74f4602a71bbb";
    static final List<String> ACTIVE_COLUMNS=List.of("migration_key","target_version","stage","legacy_ledger_max_id","manifest_sha256","operator","prepared_at","verified_at","activated_at");
    static final Map<String,String> ID_COLUMNS=Map.of("sys_user","user_id","gas_member","member_id");
    static final ObjectMapper JSON=new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    static class Archive {
        public String format="M3_EMPTY_ACTIVE_ID_REFERENCES_V1",serverUuid,collation,sourceReport,ddlSource;
        public Map<String,String> definitions=new TreeMap<>();
        public Map<String,List<String>> identityIds=new TreeMap<>();
        public List<String> activeRow=new ArrayList<>();
        public Archive() { }
    }
    static String candidate(String source) throws Exception {
        assertEquals(CANDIDATE_SHA,M3SourceSnapshot.sha(source),"candidate DDL changed: a new review is required");
        var statements=GasInventoryMigrationExecutor.statements(source);assertEquals(1,statements.size());
        String statement=statements.get(0);assertTrue(statement.startsWith("create table gas_redeem_verification ("));return statement;
    }
    static Archive capture(Connection source,GasM3SourceWriteFence fence,String ddlSource) throws Exception {
        candidate(ddlSource);fence.assertHeld(false);M3SourceSnapshot.requireSource(source);
        assertEquals(0,M3SourceSnapshot.count(source,"select count(*) from information_schema.tables where table_schema='ry' and table_name='gas_redeem_verification'"));
        assertEquals(0,M3SourceSnapshot.count(source,"select count(*) from information_schema.tables where table_schema='ry' and table_type='BASE TABLE' and engine<>'InnoDB'"),"unreviewed source engine; do not export definitions");
        Archive archive=new Archive();archive.ddlSource=ddlSource;archive.serverUuid=scalar(source,"select @@server_uuid");
        assertEquals("utf8mb4",scalar(source,"select default_character_set_name from information_schema.schemata where schema_name='ry'"));
        archive.collation=scalar(source,"select default_collation_name from information_schema.schemata where schema_name='ry'");
        assertTrue(archive.collation.matches("utf8mb4_[a-zA-Z0-9_]+"));
        var definitions=M3SourceSnapshot.definitions(source);
        for(String table:GasM3RestoreResources.TABLES) {
            fence.assertHeld(false);assertNotNull(definitions.get(table));archive.definitions.put(table,definitions.get(table));
            long count=M3SourceSnapshot.count(source,"select count(*) from ry.`"+table+"`");
            if(ID_COLUMNS.containsKey(table)) {
                assertTrue(count<=10000,"identity reference count exceeds reviewed local scope");
                List<String> ids=new ArrayList<>();String column=ID_COLUMNS.get(table);
                try(var s=source.createStatement();var r=s.executeQuery("select "+column+" from ry.`"+table+"` order by "+column)) {
                    while(r.next()){String id=r.getString(1);assertTrue(id.matches("[1-9][0-9]*"));Long.parseLong(id);ids.add(id);}
                }
                assertEquals(count,ids.size());archive.identityIds.put(table,ids);
            } else if(table.equals("gas_inventory_accounting_migration")) {
                assertEquals(1,count);archive.activeRow=activeRow(source,"ry");
            } else assertEquals(0,count,"nonempty business data requires a separately reviewed backup, never empty it here");
        }
        archive.sourceReport=report(source);fence.assertHeld(false);validate(archive);return archive;
    }
    static void validate(Archive archive) throws Exception {
        assertNotNull(archive);assertEquals("M3_EMPTY_ACTIVE_ID_REFERENCES_V1",archive.format);candidate(archive.ddlSource);
        assertTrue(archive.serverUuid!=null && archive.serverUuid.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"));
        assertTrue(archive.collation!=null && archive.collation.matches("utf8mb4_[a-zA-Z0-9_]+"));
        assertEquals(new TreeSet<>(GasM3RestoreResources.TABLES),archive.definitions.keySet());assertEquals(ID_COLUMNS.keySet(),archive.identityIds.keySet());
        JsonNode report=JSON.readTree(archive.sourceReport);
        for(var entry:archive.definitions.entrySet()) {
            assertTrue(entry.getValue().startsWith("CREATE TABLE `"+entry.getKey()+"`"));
            assertFalse(entry.getValue().contains("`ry`."));assertFalse(entry.getValue().toLowerCase(Locale.ROOT).contains(" references "));
            assertEquals(M3SourceSnapshot.sha(entry.getValue()),report.path(entry.getKey()).path("ddlSha256").asText());
            long expected=ID_COLUMNS.containsKey(entry.getKey())?archive.identityIds.get(entry.getKey()).size():entry.getKey().equals("gas_inventory_accounting_migration")?1:0;
            assertEquals(expected,report.path(entry.getKey()).path("rows").asLong(-1));
        }
        for(var ids:archive.identityIds.values()){assertEquals(ids.size(),new HashSet<>(ids).size());assertTrue(ids.size()<=10000);for(String id:ids){assertTrue(id.matches("[1-9][0-9]*"));Long.parseLong(id);}}
        for(var entry:archive.identityIds.entrySet())assertEquals(idDigest(entry.getValue()),report.path(entry.getKey()+".safeFieldsSha256").asText(),"identity reference set changed");
        assertEquals(9,archive.activeRow.size());assertEquals("M2_ACCOUNTING_V2",archive.activeRow.get(0));assertEquals("2",archive.activeRow.get(1));assertEquals("ACTIVE",archive.activeRow.get(2));
        for(int i:List.of(0,1,2,3,4,5,6,7,8))assertNotNull(archive.activeRow.get(i));
    }
    static void assertSourceUnchanged(Connection source,Archive archive,boolean installed) throws Exception {
        M3SourceSnapshot.requireSource(source);assertEquals(archive.serverUuid,scalar(source,"select @@server_uuid"));
        assertEquals(archive.collation,scalar(source,"select default_collation_name from information_schema.schemata where schema_name='ry'"));
        var current=M3SourceSnapshot.snapshot(source);
        if(installed)assertNotNull(current.remove("gas_redeem_verification"),"expected new M3 table missing");
        assertEquals(archive.sourceReport,JSON.writeValueAsString(current),"approved source report changed");
        assertEquals(archive.activeRow,activeRow(source,"ry"),"complete original ACTIVE receipt changed");
    }
    /** Restore connection must be the restricted account; all target identifiers derive from owner. */
    static String restoreAndVerify(Connection restore,GasM3RestoreResources.State resource,Archive archive,GasM3SourceWriteFence fence) throws Exception {
        validate(archive);GasM3RestoreResources.validate(resource);
        assertEquals("OWNED",resource.databaseState);assertEquals("GRANTED",resource.accountState);
        assertEquals(resource.schema,restore.getCatalog());assertTrue(restore.getAutoCommit());
        for(String table:GasM3RestoreResources.TABLES) {
            fence.assertHeld(false);String original=archive.definitions.get(table),definition=original;
            if(table.equals("sys_user")) {
                assertTrue(definition.contains("DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci"),"unreviewed identity collation");
                definition=definition.replaceAll("(?m)^(  `[^`]+` (?:var)?char\\(\\d+\\)) COLLATE utf8mb4_general_ci","$1");
            }
            String prefix="CREATE TABLE `"+table+"`";assertTrue(definition.startsWith(prefix));
            execute(restore,"CREATE TABLE `"+resource.schema+"`.`"+table+"`"+definition.substring(prefix.length()));
        }
        for(String id:archive.identityIds.get("sys_user"))insert(restore,"insert into `"+resource.schema+"`.sys_user(user_id,login_name,user_name,status) values(?,?,'reference-only','1')",id,"m3-ref-"+id);
        for(String id:archive.identityIds.get("gas_member"))insert(restore,"insert into `"+resource.schema+"`.gas_member(member_id,openid,status) values(?,?,'1')",id,"M3-REFERENCE-ONLY-"+id);
        insert(restore,"insert into `"+resource.schema+"`.gas_inventory_accounting_migration("+String.join(",",ACTIVE_COLUMNS)+") values(?,?,?,?,?,?,?,?,?)",archive.activeRow.toArray());
        for(String table:GasM3RestoreResources.TABLES) {
            fence.assertHeld(false);assertEquals(archive.definitions.get(table),definition(restore,resource.schema,table),"exact SHOW CREATE mismatch: "+table);
            long expected=ID_COLUMNS.containsKey(table)?archive.identityIds.get(table).size():table.equals("gas_inventory_accounting_migration")?1:0;
            assertEquals(expected,M3SourceSnapshot.count(restore,"select count(*) from `"+resource.schema+"`.`"+table+"`"));
        }
        for(var entry:ID_COLUMNS.entrySet()) {
            List<String> ids=new ArrayList<>();try(var s=restore.createStatement();var r=s.executeQuery("select "+entry.getValue()+",status from `"+resource.schema+"`.`"+entry.getKey()+"` order by "+entry.getValue())) {
                while(r.next()){ids.add(r.getString(1));assertEquals("1",r.getString(2));}
            }
            assertEquals(archive.identityIds.get(entry.getKey()),ids);
        }
        assertEquals(archive.activeRow,activeRow(restore,resource.schema));fence.assertHeld(false);
        String ddl=candidate(archive.ddlSource);execute(restore,ddl.replaceFirst("create table gas_redeem_verification","create table `"+resource.schema+"`.gas_redeem_verification"));
        assertEquals(4,M3SourceSnapshot.count(restore,"select count(*) from information_schema.table_constraints where constraint_schema=? and table_name='gas_redeem_verification' and constraint_type='CHECK' and enforced='YES'",resource.schema));
        assertEquals(0,M3SourceSnapshot.count(restore,"select count(*) from `"+resource.schema+"`.gas_redeem_verification"));
        fence.assertHeld(false);return definition(restore,resource.schema,"gas_redeem_verification");
    }
    static String idDigest(List<String> ids) throws Exception {
        var digest=java.security.MessageDigest.getInstance("SHA-256");
        for(String id:ids){byte[] bytes=id.getBytes(java.nio.charset.StandardCharsets.UTF_8);digest.update((byte)1);digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());digest.update(bytes);}
        return HexFormat.of().formatHex(digest.digest());
    }
    static String report(Connection c) throws Exception {return JSON.writeValueAsString(M3SourceSnapshot.snapshot(c));}
    static String definition(Connection c,String schema,String table) throws SQLException {
        assertTrue(schema.equals("ry") || schema.matches("ry_m3_restore_[0-9a-f]{32}"));assertTrue(GasM3RestoreResources.TABLES.contains(table) || table.equals("gas_redeem_verification"));
        try(var s=c.createStatement();var r=s.executeQuery("show create table `"+schema+"`.`"+table+"`")){assertTrue(r.next());return r.getString(2);}
    }
    private static List<String> activeRow(Connection c,String schema) throws SQLException {
        assertTrue(schema.equals("ry") || schema.matches("ry_m3_restore_[0-9a-f]{32}"));List<String> row=new ArrayList<>();
        try(var s=c.createStatement();var r=s.executeQuery("select "+String.join(",",ACTIVE_COLUMNS)+" from `"+schema+"`.gas_inventory_accounting_migration order by migration_key")){assertTrue(r.next());for(int i=1;i<=9;i++)row.add(r.getString(i));assertFalse(r.next());}return row;
    }
    private static String scalar(Connection c,String sql) throws SQLException {try(var s=c.createStatement();var r=s.executeQuery(sql)){assertTrue(r.next());String value=r.getString(1);assertFalse(r.next());return value;}}
    private static void execute(Connection c,String sql) throws SQLException {try(var s=c.createStatement()){s.execute(sql);}}
    private static void insert(Connection c,String sql,Object... values) throws SQLException {try(var s=c.prepareStatement(sql)){for(int i=0;i<values.length;i++)s.setObject(i+1,values[i]);assertEquals(1,s.executeUpdate());}}
}
