package com.gas.gas;

import java.nio.file.*;
import java.sql.*;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gas.gas.migration.GasInventoryMigrationExecutor;

/** Private-test credentials are loaded in-process, never supplied on a command line or printed.
 * With no explicit private manifest, old tests retain their original ry/empty-migration guards.
 */
final class GasLocalTestTarget
{
    private static final String FILE = System.getProperty("gas.test.target.file");
    private static final JsonNode TARGET = load();
    private static final String PRIVATE_JWT = java.util.UUID.randomUUID().toString()+java.util.UUID.randomUUID();
    private GasLocalTestTarget() { }

    static DriverManagerDataSource localFixtureDataSource() {
        require(!isPrivate(), "The fixed local ry fixture cannot run with a private test target");
        String username = System.getenv("GAS_TEST_DB_USERNAME");
        String password = System.getenv("GAS_TEST_DB_PASSWORD");
        require(username != null && !username.isBlank(), "Set GAS_TEST_DB_USERNAME for local MySQL fixtures");
        require(password != null && !password.isBlank(), "Set GAS_TEST_DB_PASSWORD for local MySQL fixtures");
        return new DriverManagerDataSource("jdbc:mysql://127.0.0.1:3306/ry?useSSL=false&serverTimezone=Asia/Shanghai",
                username, password);
    }
    static boolean isPrivate() { return TARGET != null; }
    static String catalog() { return isPrivate() ? TARGET.path("catalog").asText() : "ry"; }
    static String mode() { return isPrivate() ? TARGET.path("mode").asText() : "LEGACY"; }
    static String url(String schema) {
        return "jdbc:mysql://127.0.0.1:3306/"+schema+"?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    }
    static void register(DynamicPropertyRegistry r) {
        r.add("spring.datasource.druid.master.url",()->url(catalog()));
        r.add("spring.datasource.druid.slave.enabled",()->false);
        r.add("spring.quartz.auto-startup",()->false);
        r.add("spring.quartz.job-store-type",()->"memory");
        if(isPrivate()) {
            r.add("spring.datasource.druid.master.username",()->TARGET.path("username").asText());
            r.add("spring.datasource.druid.master.password",()->TARGET.path("password").asText());
            r.add("gas.h5.mock-mode",()->true);
            r.add("gas.h5.jwt-secret",()->PRIVATE_JWT); // Never reuse an application's signing key in an isolated test.
            r.add("ruoyi.addressEnabled",()->false);
        }
    }
    static void assertExpected(Connection c) throws Exception {
        var uri=java.net.URI.create(c.getMetaData().getURL().substring(5));
        require("127.0.0.1".equals(uri.getHost()) && uri.getPort()==3306 && uri.getUserInfo()==null,
                "test endpoint mismatch");
        require(("/"+catalog()).equals(uri.getPath()) && catalog().equals(c.getCatalog()),"test catalog mismatch");
        if(isPrivate()) {
            try(var s=c.createStatement();var rows=s.executeQuery("select owner_token,baseline_kind from _m3_test_owner")) {
                require(rows.next(),"private owner missing");
                require(Objects.equals(rows.getString(1),TARGET.path("owner").asText()) && mode().equals(rows.getString(2)),"private owner mismatch");
                require(!rows.next(),"ambiguous private owner");
            }
            try(var s=c.createStatement();var rows=s.executeQuery("select current_user()")) {
                require(rows.next() && (TARGET.path("username").asText()+"@127.0.0.1").equals(rows.getString(1)),"private account mismatch");
            }
        }
    }
    static void requireActivePrivate() {
        require(isPrivate() && "ACTIVE".equals(mode()),"M3 integration requires the explicitly owned ACTIVE test fixture, never ry");
    }
    static GasInventoryMigrationExecutor readOnlyMigrationTool(DataSource ds) throws Exception {
        try(var c=ds.getConnection()) { assertExpected(c); }
        require("LEGACY".equals(mode()),"migration inspection requires legacy test baseline");
        return isPrivate() ? GasInventoryMigrationExecutor.forRehearsal(ds,Path.of("..","sql"),catalog())
                : new GasInventoryMigrationExecutor(ds,Path.of("..","sql"));
    }
    private static JsonNode load() {
        if(FILE==null || FILE.isBlank()) return null;
        try {
            require("true".equals(System.getenv("GAS_ALLOW_M3_PRIVATE_BASELINE")),"private baseline permission missing");
            JsonNode n=new ObjectMapper().readTree(Files.readString(Path.of(FILE)));
            String schema=n.path("catalog").asText(), mode=n.path("mode").asText();
            require(("LEGACY".equals(mode) && schema.matches("ry_m2_rehearsal_[0-9a-f]{32}"))
                    || ("ACTIVE".equals(mode) && schema.matches("ry_m3_test_[0-9a-f]{32}")),"private catalog format rejected");
            require(n.path("username").asText().matches("gas_m3_[0-9a-f]{16}"),"private account format rejected");
            require(n.path("owner").asText().matches("[0-9a-f]{32}") && n.path("password").asText().length()>=32,"private credentials missing");
            require(n.path("fixtureOnly").asBoolean(false),"private fixture marker missing");
            require(n.path("username").asText().equals("gas_m3_"+n.path("owner").asText().substring(0,16)),"private account owner mismatch");
            Path targetFile=Path.of(FILE).toAbsolutePath().normalize();
            Path journalFile=targetFile.resolveSibling("journal.json");
            require(journalFile.equals(Path.of(n.path("journalFile").asText()).toAbsolutePath().normalize()),"private journal path mismatch");
            JsonNode journal=new ObjectMapper().readTree(Files.readString(journalFile));
            require("READY".equals(journal.path("state").asText()) && n.path("owner").asText().equals(journal.path("owner").asText())
                    && n.path("username").asText().equals(journal.path("username").asText()),"private lifecycle is not ready");
            return n;
        } catch(Exception e) {
            // Do not include parser excerpts, credentials, or underlying exception text.
            throw new IllegalStateException("Private test target manifest rejected");
        }
    }
    private static void require(boolean value,String reason) { if(!value) throw new IllegalStateException(reason); }
}
