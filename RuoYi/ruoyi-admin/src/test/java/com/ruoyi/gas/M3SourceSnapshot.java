package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Approved source read set only. Not a full-data or identity/authentication backup. */
final class M3SourceSnapshot
{
    static void requireSource(Connection c) throws Exception {
        assertEquals("MySQL",c.getMetaData().getDatabaseProductName());
        var version=java.util.regex.Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+).*").matcher(c.getMetaData().getDatabaseProductVersion());
        assertTrue(version.matches(),"unrecognized MySQL version");
        int major=Integer.parseInt(version.group(1)),minor=Integer.parseInt(version.group(2)),patch=Integer.parseInt(version.group(3));
        assertTrue(major>8 || major==8 && (minor>0 || patch>=21),"account ownership attributes require MySQL 8.0.21+");
        var uri=java.net.URI.create(c.getMetaData().getURL().substring(5));
        assertEquals("127.0.0.1",uri.getHost()); assertEquals(3306,uri.getPort()); assertEquals("/ry",uri.getPath()); assertEquals("ry",c.getCatalog());
        assertEquals(1,count(c,"select count(*) from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2' and target_version=2 and stage='ACTIVE'"));
    }
    static Map<String,String> definitions(Connection c) throws Exception {
        List<String> tables=new ArrayList<>();
        try(var s=c.createStatement();var r=s.executeQuery("select table_name from information_schema.tables where table_schema='ry' and table_type='BASE TABLE' order by table_name")) {
            while(r.next()) {String name=r.getString(1); if(name.matches("(?:gas|sys)_[a-z0-9_]+")) tables.add(name);}
        }
        assertTrue(tables.containsAll(List.of("sys_user","gas_order","gas_inventory_accounting_migration")));
        Map<String,String> result=new LinkedHashMap<>();
        for(String table:tables) try(var s=c.createStatement();var r=s.executeQuery("show create table ry.`"+table+"`")) {
            assertTrue(r.next()); String ddl=r.getString(2);
            assertFalse(ddl.toLowerCase(Locale.ROOT).contains(" references "),"unexpected foreign-key copy needs review");
            assertFalse(ddl.contains("`ry`."),"schema-qualified source reference needs review"); result.put(table,ddl);
        }
        return result;
    }
    static Map<String,Object> snapshot(Connection c) throws Exception {
        Map<String,Object> result=new TreeMap<>();
        for(var e:definitions(c).entrySet()) result.put(e.getKey(),Map.of("ddlSha256",sha(e.getValue()),"rows",count(c,"select count(*) from ry.`"+e.getKey()+"`")));
        Map<String,String> safeFields=Map.ofEntries(
            Map.entry("sys_user","user_id"),Map.entry("gas_member","member_id"),
            Map.entry("gas_order","order_id,status,est_volume,actual_volume,completed_shift_id,redeem_staff_id,station_id,gas_type,member_id,merchant_id,pay_amount"),
            Map.entry("gas_pay_txn","txn_id,order_id,status,amount,merchant_id"),
            Map.entry("gas_order_log","log_id,order_id,from_status,to_status"),
            Map.entry("gas_purchase_batch","batch_id,qty,amount"),
            Map.entry("gas_purchase_receipt","receipt_id,batch_id,qty,consumed,adjusted"),
            Map.entry("gas_inventory_pool","pool_id,station_id,total_in,consumed,reserved,adjusted"),
            Map.entry("gas_inventory_ledger","ledger_id,pool_id,order_id,receipt_id,biz_type,qty"),
            Map.entry("gas_inventory_consumption","order_id,pool_id,actual_qty,pending_qty"),
            Map.entry("gas_inventory_allocation","allocation_id,order_id,receipt_id,qty"),
            Map.entry("gas_inventory_reservation","order_id,pool_id,reserved_qty,ended_qty"),
            Map.entry("gas_inventory_reserve_task","order_id,pool_id,task_status,expected_qty,pay_txn_id"));
        for(var fields:safeFields.entrySet()) {
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(var s=c.createStatement();var r=s.executeQuery("select "+fields.getValue()+" from ry.`"+fields.getKey()+"` order by "+fields.getValue().split(",")[0])) {
                while(r.next()) for(int i=1;i<=r.getMetaData().getColumnCount();i++) {
                    String value=r.getString(i); digest.update((byte)(value==null?0:1));
                    if(value!=null) {byte[] bytes=value.getBytes(StandardCharsets.UTF_8);digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());digest.update(bytes);}
                }
            }
            result.put(fields.getKey()+".safeFieldsSha256",HexFormat.of().formatHex(digest.digest()));
        }
        try(var s=c.createStatement();var r=s.executeQuery("select migration_key,target_version,stage,legacy_ledger_max_id,manifest_sha256 from gas_inventory_accounting_migration order by migration_key")) {
            List<String> rows=new ArrayList<>(); while(r.next()) rows.add(r.getString(1)+":"+r.getInt(2)+":"+r.getString(3)+":"+r.getLong(4)+":"+r.getString(5));
            result.put("activeReceiptSha256",sha(rows.toString()));
        }
        return result;
    }
    static long count(Connection c,String sql,Object... args) throws Exception {
        try(var s=c.prepareStatement(sql)) {for(int i=0;i<args.length;i++) s.setObject(i+1,args[i]);try(var r=s.executeQuery()) {assertTrue(r.next());return r.getLong(1);}}
    }
    static String sha(String value) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
}
