package com.ruoyi.gas;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;

/** U1 inspection and connection-owned temporary DDL only. No permanent installer or activation API. */
final class GasH5IdentityU1Support {
    static final Path SCHEMA = Path.of("..", "sql", "identity", "h5_identity_v1", "schema.sql");
    static final List<String> EXISTING = List.of("gas_member", "gas_shift", "gas_order", "gas_redeem_verification");
    static final List<String> NEW = List.of("gas_h5_identity_binding", "gas_h5_identity_audit",
            "gas_h5_legacy_staff_map", "gas_h5_station_write_request", "gas_h5_identity_migration");
    static final Map<String,List<String>> ADDED_COLUMNS=Map.of(
            "gas_member",List.of("auth_version"),
            "gas_shift",List.of("h5_member_id","h5_binding_id","h5_auth_version"),
            "gas_order",List.of("proxy_h5_member_id","redeem_h5_member_id","proxy_h5_name","redeem_h5_name"),
            "gas_redeem_verification",List.of("h5_member_id","h5_binding_id","h5_auth_version"));
    static final List<String> PROTECTED = List.of("gas_inventory_accounting_migration", "gas_member", "gas_staff_binding",
            "gas_shift", "gas_order", "gas_redeem_verification", "gas_station_write_request", "gas_coupon",
            "gas_inventory_pool", "gas_inventory_ledger", "gas_purchase_batch", "gas_purchase_receipt",
            "gas_purchase_payment", "gas_refund", "sys_user", "sys_user_role", "sys_role_menu", "sys_job");
    static final Pattern HEAD = Pattern.compile("(?is)^(create table|alter table) ([a-z][a-z0-9_]*)\\s+(.*)$");

    static List<String> ddl() throws Exception {
        List<String> statements = GasM4FixtureSchema.split(Files.readString(SCHEMA, StandardCharsets.UTF_8));
        require(statements.size() == 9, "unexpected schema statement count");
        Set<String> tables = new HashSet<>();
        for (String sql : statements) {
            var m = HEAD.matcher(sql);
            require(m.matches(), "only reviewed CREATE/ALTER statements are allowed");
            String table = m.group(2);
            require(tables.add(table), "duplicate schema target");
            require((m.group(1).equalsIgnoreCase("create table") ? NEW : EXISTING).contains(table), "unreviewed target");
            require(!Pattern.compile("(?i)\\b(drop|truncate|delete|rename|replace|insert|update|grant|revoke)\\b").matcher(stripStrings(sql)).find(), "destructive/DML schema command rejected");
        }
        return List.copyOf(statements);
    }
    private static String stripStrings(String sql) { return sql.replaceAll("'(?:''|[^'])*'", "''"); }
    static String sha(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }
    static void require(boolean ok, String message) { if (!ok) throw new IllegalStateException(message); }
    static void target(Connection c) throws Exception {
        URI uri = URI.create(c.getMetaData().getURL().substring(5));
        require("127.0.0.1".equals(uri.getHost()) && uri.getPort() == 3306 && uri.getUserInfo() == null
                && "/ry".equals(uri.getPath()) && "ry".equals(c.getCatalog()), "U1 accepts only localhost ry");
        require(c.getMetaData().getDatabaseMajorVersion() >= 8, "MySQL 8+ required");
        try (var s = c.createStatement(); var r = s.executeQuery("select stage,target_version from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2'")) {
            require(r.next() && "ACTIVE".equals(r.getString(1)) && r.getInt(2) == 2 && !r.next(), "M2 ACTIVE required and never modified");
        }
    }
    static long count(Connection c, String query) throws SQLException {
        try (var s = c.createStatement(); var r = s.executeQuery(query)) {
            require(r.next(), "count result missing"); return r.getLong(1);
        }
    }
    static boolean exists(Connection c, String table) throws SQLException {
        try (var s=c.prepareStatement("select count(*) from information_schema.tables where table_schema='ry' and table_name=?")) {
            s.setString(1,table);try(var r=s.executeQuery()){r.next();return r.getInt(1)==1;}
        }
    }
    static String definition(Connection c, String table) throws SQLException {
        require(PROTECTED.contains(table) || NEW.contains(table), "unreviewed definition target");
        try (var s=c.createStatement();var r=s.executeQuery("show create table `"+table+"`")){require(r.next(),"table absent");return r.getString(2);}
    }
    static Map<String,Object> snapshot(Connection c) throws Exception {
        var result = new LinkedHashMap<String,Object>();
        for (String table : PROTECTED) result.put(table, Map.of("count",count(c,"select count(*) from `"+table+"`"),"ddlSha256",sha(definition(c,table))));
        // Only this non-authentication migration row is serialized, and only its digest is emitted.
        try(var s=c.createStatement();var r=s.executeQuery("select * from gas_inventory_accounting_migration order by migration_key")) {
            var value = new StringBuilder();while(r.next())for(int i=1;i<=r.getMetaData().getColumnCount();i++)value.append(Objects.toString(r.getObject(i),"<null>")).append('\u0000');
            result.put("accountingStateSha256",sha(value.toString()));
        }
        return result;
    }
    static Map<String,Object> inspect(Connection c) throws Exception {
        target(c);
        var result = new LinkedHashMap<String,Object>();
        result.put("endpoint","127.0.0.1:3306/ry");
        result.put("accountingStage","ACTIVE");
        result.put("schemaSha256",sha(Files.readString(SCHEMA,StandardCharsets.UTF_8)));
        result.put("source",snapshot(c));
        var present = new ArrayList<String>();for(String name:NEW)if(exists(c,name))present.add(name);
        result.put("existingNewTables",present);
        var columnsPresent=new ArrayList<String>();
        for(String table:EXISTING)for(String column:ADDED_COLUMNS.get(table)) {
            try(var s=c.prepareStatement("select count(*) from information_schema.columns where table_schema='ry' and table_name=? and column_name=?")) {
                s.setString(1,table);s.setString(2,column);try(var r=s.executeQuery()){r.next();if(r.getInt(1)>0)columnsPresent.add(table+"."+column);}
            }
        }
        result.put("existingNewColumns",columnsPresent);
        result.put("candidateState",present.isEmpty() && columnsPresent.isEmpty()?"BASELINE":"REVIEW_EXISTING_OR_PARTIAL_INSTALLATION");
        result.put("phoneVerifiedMembers",count(c,"select count(*) from gas_member where phone is not null and phone<>'' and phone_bound_at is not null"));
        result.put("activeShifts",count(c,"select count(*) from gas_shift where active_flag=1"));
        result.put("activeVerifications",count(c,"select count(*) from gas_redeem_verification where verification_status='ACTIVE'"));
        result.put("unfinishedOrders",count(c,"select count(*) from gas_order where status in ('WAIT_CONFIRM','WAIT_PAY','PAID','REFUNDING')"));
        result.put("invalidLegacyShiftIds",count(c,"select count(*) from gas_shift where user_id<=0"));
        result.put("invalidLegacyVerificationIds",count(c,"select count(*) from gas_redeem_verification where staff_id<=0"));
        result.put("bindingMissingUser",count(c,"select count(*) from gas_staff_binding b left join sys_user u on u.user_id=b.user_id where u.user_id is null"));
        result.put("bindingInvalidStationOrDepartment",count(c,"select count(*) from gas_staff_binding b left join gas_station st on st.station_id=b.station_id left join sys_user u on u.user_id=b.user_id where st.station_id is null or st.status<>'0' or st.del_flag<>'0' or u.dept_id is null or u.dept_id<>st.dept_id"));
        result.put("bindingWithoutH5Member",count(c,"select count(*) from gas_staff_binding b left join gas_member m on m.openid=b.openid where m.member_id is null"));
        result.put("bindingWithoutVerifiedPhone",count(c,"select count(*) from gas_staff_binding b left join gas_member m on m.openid=b.openid where m.member_id is null or m.phone is null or m.phone='' or m.phone_bound_at is null"));
        result.put("bindingAmbiguousOrMissingRole",count(c,"select count(*) from gas_staff_binding b where (select count(distinct r.role_key) from sys_user_role ur join sys_role r on r.role_id=ur.role_id where ur.user_id=b.user_id and r.status='0' and r.del_flag='0' and r.role_key in ('gas_staff','gas_station_admin'))<>1"));
        result.put("bindingInactiveUser",count(c,"select count(*) from gas_staff_binding b join sys_user u on u.user_id=b.user_id where u.status<>'0' or u.del_flag<>'0'"));
        result.put("inspectionOnly",true);
        result.put("identityActivation",present.isEmpty() && columnsPresent.isEmpty()?"NOT_INSTALLED":"NOT_ASSESSED_REQUIRES_INSTALLATION_REVIEW");
        return result;
    }

    /** Never uses the production names as temporary names, so no shadowing is possible. */
    static final class TemporarySchema {
        private final Connection connection;
        private final String owner = UUID.randomUUID().toString().replace("-", "").substring(0,12);
        private final Map<String,String> names = new LinkedHashMap<>();
        TemporarySchema(Connection connection) { this.connection=connection; }
        String name(String original) {
            require(EXISTING.contains(original) || NEW.contains(original), "unreviewed temporary table");
            return names.computeIfAbsent(original, k -> "u1_"+owner+"_"+k);
        }
        void prepare() throws Exception {
            target(connection);
            for(String source:EXISTING)execute("create temporary table `"+name(source)+"` like `ry`.`"+source+"`");
            for(String sql:ddl()) {
                var m=HEAD.matcher(sql);require(m.matches(),"invalid schema");
                String command=m.group(1).equalsIgnoreCase("create table")?"create temporary table ":"alter table ";
                String rewritten=command+"`"+name(m.group(2))+"` "+m.group(3);
                // CHECK names are schema-wide in MySQL; every probe owns unique names as well.
                rewritten=rewritten.replaceAll("(?i)constraint (ck_[a-z0-9_]+)","constraint $1_"+owner);
                execute(rewritten);
            }
        }
        void execute(String sql) throws SQLException { try(var s=connection.createStatement()){s.execute(sql);} }
        void insert(String original, Map<String,Object> values) throws SQLException {
            List<String> columns=new ArrayList<>(values.keySet());
            require(columns.stream().allMatch(s->s.matches("[a-z][a-z0-9_]*")),"unsafe fixture column");
            String sql="insert into `"+name(original)+"` ("+String.join(",",columns)+") values ("+String.join(",",Collections.nCopies(columns.size(),"?"))+")";
            try(var s=connection.prepareStatement(sql)){for(int i=0;i<columns.size();i++)s.setObject(i+1,values.get(columns.get(i)));s.executeUpdate();}
        }
        long count(String original) throws SQLException { return GasH5IdentityU1Support.count(connection,"select count(*) from `"+name(original)+"`"); }
        String owner() { return owner; }
    }
}
