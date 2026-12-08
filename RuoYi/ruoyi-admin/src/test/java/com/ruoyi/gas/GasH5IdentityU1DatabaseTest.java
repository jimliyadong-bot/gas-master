package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Explicit local U1 probe: no application scan, HTTP server, scheduler or permanent database mutation. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_H5_IDENTITY_U1", matches="true")
@SpringBootTest(classes=GasH5IdentityU1DatabaseTest.Context.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class GasH5IdentityU1DatabaseTest {
    @Configuration(proxyBeanMethods=false) static class Context { }
    @Autowired Environment env;
    private Connection connect() throws Exception {
        Connection c=DriverManager.getConnection("jdbc:mysql://127.0.0.1:3306/ry?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=15000",
                env.getRequiredProperty("spring.datasource.druid.master.username"),env.getRequiredProperty("spring.datasource.druid.master.password"));
        try {GasH5IdentityU1Support.target(c);return c;} catch(Exception e){c.close();throw e;}
    }
    private Path evidence(String name) throws Exception {
        Path folder=Path.of(System.getProperty("gas.h5.u1.output",System.getProperty("java.io.tmpdir")+"/gas-h5-identity-u1"));
        Files.createDirectories(folder);return folder.resolve(name);
    }
    @Test void inspectLocalIdentityAndHistoricalReferencesReadOnly() throws Exception {
        try(var c=connect()) {
            c.setReadOnly(true);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);
            try {
                var report=GasH5IdentityU1Support.inspect(c);
                var candidates=GasM4FixtureSchema.split(Files.readString(GasH5IdentityU1Support.SCHEMA.resolveSibling("mapping-candidates.sql")));
                assertEquals(1,candidates.size());assertTrue(candidates.get(0).startsWith("select "));
                var statuses=new TreeMap<String,Integer>();
                try(var s=c.createStatement();var r=s.executeQuery(candidates.get(0))){while(r.next())statuses.merge(r.getString("review_status"),1,Integer::sum);}
                report.put("mappingCandidateStatusCounts",statuses);
                new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(evidence("preflight.json").toFile(),report);
                assertEquals("ACTIVE",report.get("accountingStage"));
                System.out.println("H5_U1_PREFLIGHT_READ_ONLY_PASS; report contains counts/schema digests only");
            } finally {c.rollback();}
        }
    }

    @Test void validateCandidateOnConnectionOwnedTemporaryTables() throws Exception {
        var checks=new ArrayList<String>();
        String owner;
        try(var c=connect()) {
            var before=GasH5IdentityU1Support.snapshot(c);
            for(String table:GasH5IdentityU1Support.NEW)assertFalse(GasH5IdentityU1Support.exists(c,table),"candidate already/partly installed; review instead of replaying");
            var fixture=new GasH5IdentityU1Support.TemporarySchema(c);owner=fixture.owner();
            fixture.prepare();checks.add("all-nine-candidate-ddl-statements-applied-to-temporary-copies");

            // One H5 member cannot have two active roles even at different stations.
            fixture.insert("gas_h5_identity_binding",binding(71,1,"STAFF"));
            rejected(1062,()->fixture.insert("gas_h5_identity_binding",binding(71,2,"STATION_ADMIN")));
            rejected(3819,()->fixture.insert("gas_h5_identity_binding",binding(72,1,"ADMIN")));
            rejected(3819,()->fixture.insert("gas_h5_identity_binding",changed(binding(72,1,"STAFF"),"auth_version",0)));
            fixture.execute("update `"+fixture.name("gas_h5_identity_binding")+"` set binding_status='REVOKED',revoked_by=1,revoked_at=now(6)");
            fixture.insert("gas_h5_identity_binding",binding(71,2,"STATION_ADMIN"));
            assertEquals(2,fixture.count("gas_h5_identity_binding"));checks.add("one-active-role-global-to-member-with-revoked-history");

            fixture.insert("gas_shift",shift(1,71,null,null,null));
            fixture.insert("gas_shift",shift(2,null,71,1,1)); // Same integer, different actor namespaces.
            rejected(3819,()->fixture.insert("gas_shift",shift(3,71,71,1,1)));
            rejected(3819,()->fixture.insert("gas_shift",shift(3,null,72,null,1)));
            rejected(3819,()->fixture.insert("gas_shift",shift(3,null,null,null,null)));
            rejected(1062,()->fixture.insert("gas_shift",shift(3,null,71,1,1)));
            rejected(1062,()->fixture.insert("gas_shift",shift(2,null,72,2,1)));
            checks.add("legacy-h5-shift-id-collision-separated-and-active-uniqueness-kept");

            fixture.insert("gas_order",changed(order("U1-LEGACY"),"proxy_staff_id",71,"created_shift_id",1));
            fixture.insert("gas_order",changed(order("U1-H5"),"proxy_h5_member_id",71,"proxy_h5_name","H5 operator","created_shift_id",2));
            rejected(3819,()->fixture.insert("gas_order",changed(order("U1-BOTH"),"proxy_staff_id",71,"proxy_h5_member_id",71,"proxy_h5_name","H5 operator","created_shift_id",2)));
            rejected(3819,()->fixture.insert("gas_order",changed(order("U1-NONAME"),"redeem_h5_member_id",71,"completed_shift_id",2)));
            fixture.insert("gas_order",changed(order("U1-REDEEM"),"redeem_h5_member_id",71,"redeem_h5_name","H5 operator","completed_shift_id",2));
            checks.add("order-proxy-and-redemption-keep-explicit-actor-namespaces");

            fixture.insert("gas_redeem_verification",verification(1,71,null,null,null));
            fixture.insert("gas_redeem_verification",verification(2,null,71,1,1));
            rejected(3819,()->fixture.insert("gas_redeem_verification",verification(3,71,71,1,1)));
            rejected(3819,()->fixture.insert("gas_redeem_verification",verification(4,null,72,2,null)));
            rejected(3819,()->fixture.insert("gas_redeem_verification",verification(5,null,null,null,null)));
            checks.add("verification-requires-exactly-one-complete-actor-context");

            fixture.insert("gas_h5_identity_audit",audit("request-0001",1,2));
            rejected(1062,()->fixture.insert("gas_h5_identity_audit",audit("request-0001",1,2)));
            rejected(3819,()->fixture.insert("gas_h5_identity_audit",audit("request-0002",1,3)));
            rejected(3819,()->fixture.insert("gas_h5_identity_audit",changed(audit("request-0003",1,2),"reason"," ")));
            checks.add("audit-deduplication-and-monotonic-authorization-version");

            fixture.insert("gas_h5_legacy_staff_map",row("legacy_user_id",71,"legacy_binding_id",1,"mapping_status","PENDING","reason","U1 fixture"));
            rejected(3819,()->fixture.insert("gas_h5_legacy_staff_map",row("legacy_user_id",72,"legacy_binding_id",2,"member_id",71,"mapping_status","VERIFIED","reason","U1 fixture")));
            fixture.insert("gas_h5_legacy_staff_map",row("legacy_user_id",72,"legacy_binding_id",2,"member_id",71,"mapping_status","VERIFIED","reason","U1 fixture","verified_by",1,"verified_at",now(),"evidence_hash","a".repeat(64)));
            rejected(1062,()->fixture.insert("gas_h5_legacy_staff_map",row("legacy_user_id",73,"legacy_binding_id",3,"member_id",71,"mapping_status","PENDING","reason","U1 fixture")));
            checks.add("mapping-needs-verification-evidence-and-is-one-to-one");

            fixture.insert("gas_h5_station_write_request",writeRequest(71,"request-0001"));
            rejected(1062,()->fixture.insert("gas_h5_station_write_request",changed(writeRequest(71,"request-0001"),"binding_id",2,"auth_version",2)));
            fixture.insert("gas_h5_station_write_request",writeRequest(72,"request-0001"));
            rejected(3819,()->fixture.insert("gas_h5_station_write_request",changed(writeRequest(73,"request-0001"),"result_id",1)));
            checks.add("new-write-idempotency-does-not-reuse-legacy-user-key");

            fixture.insert("gas_member",row("openid","U1-temporary-only"));
            rejected(3819,()->fixture.insert("gas_member",row("openid","U1-invalid-version","auth_version",0)));
            checks.add("member-authorization-version-positive-default-preserves-old-insert");
            assertEquals(0,fixture.count("gas_h5_identity_migration"));checks.add("candidate-schema-does-not-activate-or-seed-migration");

            assertEquals(before,GasH5IdentityU1Support.snapshot(c),"source counts/DDL and entire M2 ACTIVE row must remain identical");
            for(String table:GasH5IdentityU1Support.NEW)assertFalse(GasH5IdentityU1Support.exists(c,table));
            checks.add("permanent-table-counts-ddl-and-m2-state-unchanged");
            // Closing this connection is the only cleanup: MySQL drops its temporary tables automatically.
        }
        try(var c=connect()) {
            assertEquals(0,GasH5IdentityU1Support.count(c,"select count(*) from information_schema.tables where table_schema='ry' and table_name like 'u1_"+owner+"_%'"));
            try(var s=c.createStatement()) {
                var e=assertThrows(SQLException.class,()->s.executeQuery("select count(*) from `u1_"+owner+"_gas_member`"));assertEquals(1146,e.getErrorCode());
            }
        }
        checks.add("connection-closed-no-temporary-or-permanent-fixture-tables-remain");
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(evidence("temporary-schema-probe.json").toFile(),Map.of("passed",true,"checks",checks,"permanentDdl",0,"activation",false));
        System.out.println("H5_U1_TEMPORARY_SCHEMA_PASS: "+checks.size()+" grouped assertions; permanent DDL=0; source DML=0");
    }
    @FunctionalInterface interface SqlAction {void run() throws Exception;}
    private void rejected(int code,SqlAction action){SQLException e=assertThrows(SQLException.class,action::run);assertEquals(code,e.getErrorCode(),"must fail for intended CHECK/UNIQUE constraint");}
    private static Timestamp now(){return Timestamp.from(Instant.now());}
    private static Map<String,Object> row(Object... pairs){var m=new LinkedHashMap<String,Object>();for(int i=0;i<pairs.length;i+=2)m.put((String)pairs[i],pairs[i+1]);return m;}
    private static Map<String,Object> changed(Map<String,Object> base,Object... pairs){var m=new LinkedHashMap<>(base);m.putAll(row(pairs));return m;}
    private static Map<String,Object> binding(long member,long station,String role){return row("member_id",member,"station_id",station,"role_code",role,"binding_status","ACTIVE","auth_version",1,"bound_by",1,"bound_at",now());}
    private static Map<String,Object> shift(long station,Object legacy,Object member,Object binding,Object version){return row("station_id",station,"user_id",legacy,"h5_member_id",member,"h5_binding_id",binding,"h5_auth_version",version,"staff_name","U1 temporary actor","started_at",now(),"active_flag",1);}
    private static Map<String,Object> order(String no){return row("order_no",no,"status","WAIT_PAY","source","SELF","station_id",1,"buyer_id",1,"gun_id",1,"gun_no",1,"gas_type","CNG","member_id",1,"unit_price",1,"order_amount",1,"pay_amount",1,"est_volume",1,"create_time",now());}
    private static Map<String,Object> verification(int id,Object legacy,Object member,Object binding,Object version){return row("verification_id",String.format("%032d",id),"order_id",id,"station_id",1,"staff_id",legacy,"h5_member_id",member,"h5_binding_id",binding,"h5_auth_version",version,"shift_id",1,"token_id",id,"token_digest",String.format("%064d",id),"state_log_id",0,"verification_status","ACTIVE","verified_at",now(),"expires_at",Timestamp.from(Instant.now().plusSeconds(1800)));}
    private static Map<String,Object> audit(String request,long before,long after){return row("member_id",71,"admin_user_id",1,"admin_name","U1 temporary admin","action","BIND","request_id",request,"payload_hash","a".repeat(64),"before_state","{}","after_state","{}","version_before",before,"version_after",after,"reason","U1 temporary probe","occurred_at",now());}
    private static Map<String,Object> writeRequest(long member,String request){return row("station_id",1,"member_id",member,"binding_id",1,"auth_version",1,"operation","CREATE_BATCH","request_id",request,"payload_hash","a".repeat(64),"create_time",now());}
}
