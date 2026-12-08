package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import com.alibaba.druid.pool.DruidDataSource;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Explicitly authorized ONE-TIME schema-only installer, not an ordinary regression test.
 * No legacy DML, fixture insertion, backfill, activation, or automatic table cleanup.
 * If any legacy business rows exist, stop for a separately verified data backup.
 * All new tables must be absent; after a partial DDL failure stop and inspect, never drop/retry blindly.
 */
@EnabledIfEnvironmentVariable(named = "GAS_ALLOW_M2_SCHEMA_DDL", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.quartz.auto-startup=false", "spring.quartz.job-store-type=memory",
        "spring.sql.init.mode=never", "spring.datasource.druid.slave.enabled=false",
        "spring.datasource.druid.master.url=jdbc:mysql://127.0.0.1:3306/ry?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
        "spring.datasource.druid.initialSize=0", "spring.datasource.druid.minIdle=0",
        "spring.datasource.druid.maxActive=1", "spring.datasource.druid.master.initialSize=0",
        "spring.datasource.druid.master.minIdle=0", "spring.datasource.druid.master.maxActive=1",
        "ruoyi.addressEnabled=false" })
class GasM2SchemaInstallTest
{
    private static final List<String> NEW_TABLES = List.of("gas_inventory_consumption", "gas_inventory_allocation",
            "gas_inventory_reservation", "gas_inventory_reserve_task", "gas_inventory_accounting_migration");
    private static final List<String> LEGACY_TABLES = List.of("gas_inventory_pool", "gas_inventory_ledger",
            "gas_purchase_receipt", "gas_purchase_batch", "gas_station", "gas_order", "gas_order_log", "gas_pay_txn");
    // The reviewed SQL content, not an arbitrary script supplied through an environment variable.
    private static final String DDL_SHA = "5d981026ac83dba16f142897188ec49745e007b3aac70fed0abf848654cdf285";
    private static final String PREFLIGHT_SHA = "73afa3d009f1e91d1e2b4c4cdd6bf8b58cca73305a2aa5eb18c1470537c7544d";
    @Autowired private DataSource datasource;
    @Autowired @Qualifier("masterDataSource") private DataSource masterDatasource;

    @Test void installOnlyReviewedFiveEmptyTables() throws Exception
    {
        Path sqlDir = Path.of("../sql").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(sqlDir.resolve("gas_m2_inventory_accounting_upgrade.sql")), "run Maven reactor from RuoYi");
        String ddl = checkedFile(sqlDir.resolve("gas_m2_inventory_accounting_upgrade.sql"), DDL_SHA);
        String preflight = checkedFile(sqlDir.resolve("gas_m2_inventory_accounting_preflight.sql"), PREFLIGHT_SHA);
        List<String> ddlStatements = splitReviewedScript(ddl);
        List<String> checks = splitReviewedScript(preflight);
        assertEquals(NEW_TABLES.size(), ddlStatements.size());
        assertEquals(14, checks.size());
        for (int i = 0; i < ddlStatements.size(); i++) {
            assertTrue(ddlStatements.get(i).startsWith("create table " + NEW_TABLES.get(i) + " ("));
        }
        assertTrue(checks.stream().allMatch(s -> s.startsWith("select ") || s.startsWith("with ")));
        Path evidence = Files.createTempDirectory("gas-m2-schema-install-");
        System.out.println("M2_SCHEMA_EVIDENCE=" + evidence);
        Files.writeString(evidence.resolve("reviewed-sha256.txt"), "DDL " + DDL_SHA + "\nPREFLIGHT " + PREFLIGHT_SHA + "\n");

        DruidDataSource master = assertInstanceOf(DruidDataSource.class, masterDatasource);
        assertEquals(0, master.getInitialSize());
        assertEquals(0, master.getMinIdle());
        assertEquals(1, master.getMaxActive());
        try (Connection connection = datasource.getConnection()) {
            URI uri = URI.create(connection.getMetaData().getURL().substring(5));
            assertEquals("127.0.0.1", uri.getHost(), "only explicitly approved loopback target");
            assertEquals(3306, uri.getPort());
            assertEquals("/ry", uri.getPath());
            assertEquals("ry", connection.getCatalog());
            assertEquals("MySQL", connection.getMetaData().getDatabaseProductName());
            String version = connection.getMetaData().getDatabaseProductVersion();
            assertTrue(version.matches("8\\.(?:[1-9]\\d*\\.\\d+|0\\.(?:1[6-9]|[2-9]\\d|\\d{3,})).*"), "requires MySQL 8 with enforced CHECK");
            assertTrue(connection.getAutoCommit(), "DDL-only connection must not contain an existing transaction");
            Files.writeString(evidence.resolve("target.txt"), "127.0.0.1:3306/ry\nMySQL " + version + "\n");
            boolean locked = false;
            try {
                assertEquals(1L, scalar(connection, "select get_lock('gas_m2_schema_install',0)"), "another migration holds the lock");
                locked = true;
                for (String table : NEW_TABLES) {
                    assertEquals(0L, scalar(connection, "select count(*) from information_schema.tables where table_schema=database() and table_name='" + table + "'"),
                            "existing or partial structure: stop, compare and request a bounded resume; table=" + table);
                }
                // Require explicit global PROCESS visibility; do not output account/grant material.
                assertEquals(1L, scalar(connection, "select count(*) from information_schema.user_privileges where privilege_type='PROCESS' and grantee=concat(quote(substring_index(current_user(),'@',1)),'@',quote(substring_index(current_user(),'@',-1)))"),
                        "cannot verify all sessions: stop without granting privileges or assuming quiescence");
                assertEquals(0L, scalar(connection, "select count(*) from information_schema.events where status='ENABLED'"),
                        "enabled DB events require an operator-controlled maintenance window");
                assertNoOtherDatabaseSessions(connection);
                Files.writeString(evidence.resolve("quiescence-observation.txt"), "PROCESS visibility checked; no other visible foreground sessions across schemas; no enabled DB events. This is observation, not an enforced write fence.\n");
                verifyReadOnlyDiagnosticExamples(connection, checks);
                Files.writeString(evidence.resolve("diagnostic-oracles.txt"), "PASS: duplicate payment (including CLOSED), exact estimate/rounding, gross receipt quota; SELECT-only synthetic CTEs.\n");
                Map<String, String> before = legacySnapshot(connection);
                Files.writeString(evidence.resolve("legacy-before.txt"), format(before));
                // All legacy rows are confirmed absent, so SHOW CREATE plus zero-row manifest is the full
                // data/schema backup of the affected old business tables. No credentials/PII are read.
                assertTrue(before.entrySet().stream().filter(e -> e.getKey().endsWith(".rows")).allMatch(e -> e.getValue().equals("0")),
                        "nonempty legacy data: no DDL until a verified backup and writer-quiescence procedure is provided");
                StringBuilder schemaBackup = new StringBuilder("-- Schema backup; all listed tables have zero rows. Do not execute automatically.\n");
                for (String table : LEGACY_TABLES) schemaBackup.append(showCreate(connection, table)).append(";\n\n");
                Files.writeString(evidence.resolve("legacy-empty-backup.sql"), schemaBackup);
                Files.writeString(evidence.resolve("legacy-empty-backup.sha256"), sha(schemaBackup.toString()) + "\n");
                for (int i = 0; i < checks.size(); i++) {
                    long rows = resultRows(connection, checks.get(i));
                    Files.writeString(evidence.resolve(String.format("preflight-%02d.txt", i)), "rows=" + rows + "\n");
                    if (i >= 2) assertEquals(0L, rows, "preflight Q" + (i - 1) + " has blockers; no DDL executed");
                }
                assertEquals(before, legacySnapshot(connection), "legacy data/schema changed during preflight");
                assertNoOtherDatabaseSessions(connection);
                try (Statement statement = connection.createStatement()) {
                    statement.execute("set session lock_wait_timeout=15");
                    statement.setQueryTimeout(30);
                    for (int i = 0; i < ddlStatements.size(); i++) {
                        // MySQL DDL implicitly commits. Persist each completed table before continuing.
                        assertNoOtherDatabaseSessions(connection);
                        statement.execute(ddlStatements.get(i));
                        Files.writeString(evidence.resolve("created-" + NEW_TABLES.get(i) + ".sql"), showCreate(connection, NEW_TABLES.get(i)) + ";\n");
                    }
                }
                Map<String, String> after = legacySnapshot(connection);
                Files.writeString(evidence.resolve("legacy-after.txt"), format(after));
                assertEquals(before, after, "unexpected legacy changes: stop; do not attempt automatic restoration");
                for (int i = 0; i < NEW_TABLES.size(); i++) {
                    String table = NEW_TABLES.get(i);
                    verifyCreatedTable(connection, table, ddlStatements.get(i));
                    assertEquals(0L, scalar(connection, "select count(*) from " + table), "schema-only: no inserted/activated rows");
                    assertEquals(1L, scalar(connection, "select count(*) from information_schema.tables where table_schema=database() and table_name='" + table + "' and engine='InnoDB'"));
                }
                var matcher = Pattern.compile("constraint (ck_m2_\\w+) check").matcher(ddl);
                int constraints = 0;
                while (matcher.find()) {
                    constraints++;
                    assertEquals(1L, scalar(connection, "select count(*) from information_schema.table_constraints where constraint_schema=database() and constraint_name='"
                            + matcher.group(1) + "' and constraint_type='CHECK' and enforced='YES'"), "CHECK must be enforced");
                }
                assertEquals(12, constraints);
                Files.writeString(evidence.resolve("result.txt"), "PASS: five new empty InnoDB tables; 12 CHECKs enforced; legacy empty schemas/counts unchanged; no backfill or activation.\n");
                System.out.println("M2_SCHEMA_RESULT=PASS; newTables=5; newRows=0; legacyUnchanged=true; activeRows=0");
            } finally {
                if (locked) scalar(connection, "select release_lock('gas_m2_schema_install')");
            }
        }
    }

    private static void assertNoOtherDatabaseSessions(Connection c) throws Exception
    {
        // Check every foreground session, including connections with another/default-null schema.
        // Still only an observation: it cannot prevent a new connection after this statement.
        assertEquals(0L, scalar(c, "select count(*) from information_schema.processlist where id<>connection_id() and user not in ('event_scheduler','system user')"),
                "another DB session exists: stop for an operator-controlled window; do not kill it automatically");
    }

    private static void verifyReadOnlyDiagnosticExamples(Connection c, List<String> checks) throws Exception
    {
        String paymentData = "with gas_pay_txn as (select 101 order_id, 'SUCCESS' status union all select 101,'SUCCESS' union all select 102,'SUCCESS' union all select 102,'CLOSED'), "
                + "gas_order as (select 101 order_id, 'CLOSED' status union all select 102,'CLOSED') ";
        assertEquals(List.of(101L), firstColumn(c, paymentData + checks.get(11)));
        String orderData = "with gas_order as (select 1 order_id, 'PAID' status, cast(35 as decimal(12,2)) order_amount, cast(3.5 as decimal(10,4)) unit_price, cast(10 as decimal(14,2)) est_volume "
                + "union all select 2,'PAID',35,3.5,8.57 union all select 3,'PAID',0.01,2.0001,0.01 "
                + "union all select 4,'PAID',0.01,2,0.01 union all select 5,'PAID',0.01,1.9999,0.01 "
                + "union all select 6,'PAID',1,0,1 union all select 7,'PAID',35,3.5,0), ";
        // Merge the diagnostic's existing CTE after the synthetic table; no writes to real tables.
        assertEquals(List.of(2L,3L,6L,7L), firstColumn(c, orderData + checks.get(12).substring("with ".length())));
        String receiptData = "with gas_purchase_batch as (select 1 batch_id,100 qty union all select 2,100), "
                + "gas_purchase_receipt as (select 1 batch_id,60 qty union all select 1,60 union all select 2,100) ";
        assertEquals(List.of(1L), firstColumn(c, receiptData + checks.get(13)));
    }

    private static List<Long> firstColumn(Connection c, String sql) throws Exception
    {
        try (Statement s = c.createStatement()) {
            s.setQueryTimeout(15);
            try (ResultSet r = s.executeQuery(sql)) {
                List<Long> ids = new ArrayList<>();
                while (r.next()) ids.add(r.getLong(1));
                ids.sort(Long::compareTo);
                return ids;
            }
        }
    }

    private static void verifyCreatedTable(Connection c, String table, String ddl) throws Exception
    {
        Map<String, String> actualColumns = new LinkedHashMap<>();
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("select column_name,data_type,is_nullable,character_maximum_length,numeric_precision,numeric_scale,datetime_precision,collation_name from information_schema.columns where table_schema=database() and table_name='" + table + "' order by ordinal_position")) {
            while (r.next()) {
                String type = r.getString(2);
                String size = switch (type) {
                    case "varchar", "char" -> r.getString(4);
                    case "decimal" -> r.getString(5) + "," + r.getString(6);
                    case "datetime" -> r.getString(7);
                    default -> "";
                };
                actualColumns.put(r.getString(1), type + "|" + size + "|" + r.getString(3)
                        + "|" + ("ascii_bin".equals(r.getString(8)) ? "ascii_bin" : ""));
            }
        }
        Map<String, String> expectedColumns = new LinkedHashMap<>();
        var columns = Pattern.compile("(?m)^    (\\w+) (bigint|tinyint|int|decimal|varchar|char|datetime)(?:\\(([^)]+)\\))? ([^\\n]+)").matcher(ddl);
        while (columns.find()) {
            String tail = columns.group(4);
            expectedColumns.put(columns.group(1), columns.group(2) + "|" + (columns.group(3) == null ? "" : columns.group(3))
                    + "|" + (tail.contains("not null") ? "NO" : "YES") + "|" + (tail.contains("collate ascii_bin") ? "ascii_bin" : ""));
        }
        assertFalse(expectedColumns.isEmpty());
        assertEquals(expectedColumns, actualColumns, "actual column contract differs: " + table);
        Map<String, String> expectedUnique = new LinkedHashMap<>();
        var keys = Pattern.compile("(primary key|unique key (\\w+)) \\(([^)]+)\\)").matcher(ddl);
        while (keys.find()) expectedUnique.put(keys.group(2) == null ? "PRIMARY" : keys.group(2), keys.group(3).replace(" ", ""));
        Map<String, String> actualUnique = new LinkedHashMap<>();
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("select index_name,column_name from information_schema.statistics where table_schema=database() and table_name='" + table + "' and non_unique=0 order by index_name,seq_in_index")) {
            while (r.next()) actualUnique.merge(r.getString(1), r.getString(2), (a,b) -> a + "," + b);
        }
        assertEquals(expectedUnique, actualUnique, "actual unique keys differ: " + table);
    }

    private static String checkedFile(Path file, String expectedSha) throws Exception
    {
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertEquals(expectedSha, sha(content), "SQL changed since review; do not execute without a new review");
        return content;
    }

    /** Pinned scripts contain full-line -- comments and single-quoted SQL strings only. */
    static List<String> splitReviewedScript(String source)
    {
        String body = source.lines().filter(s -> !s.stripLeading().startsWith("--"))
                .collect(java.util.stream.Collectors.joining("\n"));
        assertFalse(body.contains("/*"), "unsupported comment syntax requires review");
        List<String> result = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '\'' && quoted && i + 1 < body.length() && body.charAt(i + 1) == '\'') {
                part.append("''"); i++; continue;
            }
            if (c == '\'') quoted = !quoted;
            if (c == ';' && !quoted) {
                if (!part.toString().isBlank()) result.add(part.toString().trim());
                part.setLength(0);
            } else part.append(c);
        }
        assertFalse(quoted, "unterminated literal");
        assertTrue(part.toString().isBlank(), "all statements must be terminated");
        return result;
    }

    private static Map<String, String> legacySnapshot(Connection c) throws Exception
    {
        Map<String, String> values = new LinkedHashMap<>();
        for (String table : LEGACY_TABLES) {
            assertEquals(1L, scalar(c, "select count(*) from information_schema.tables where table_schema=database() and table_name='" + table + "' and engine='InnoDB'"));
            values.put(table + ".rows", Long.toString(scalar(c, "select count(*) from " + table)));
            values.put(table + ".schemaSha256", sha(showCreate(c, table)));
        }
        return values;
    }

    private static String showCreate(Connection c, String table) throws Exception
    {
        assertTrue(LEGACY_TABLES.contains(table) || NEW_TABLES.contains(table));
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("show create table " + table)) {
            assertTrue(r.next()); return r.getString(2);
        }
    }
    private static long scalar(Connection c, String sql) throws Exception
    {
        try (Statement s = c.createStatement()) {
            s.setQueryTimeout(15);
            try (ResultSet r = s.executeQuery(sql)) { assertTrue(r.next()); long value = r.getLong(1); assertFalse(r.wasNull()); return value; }
        }
    }
    private static long resultRows(Connection c, String sql) throws Exception
    {
        try (Statement s = c.createStatement()) {
            s.setQueryTimeout(30);
            try (ResultSet r = s.executeQuery(sql)) { long rows = 0; while (r.next()) rows++; return rows; }
        }
    }
    private static String sha(String value) throws Exception
    {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
    private static String format(Map<String, String> snapshot)
    {
        StringBuilder text = new StringBuilder();
        snapshot.forEach((k,v) -> text.append(k).append('=').append(v).append('\n'));
        return text.toString();
    }
}
