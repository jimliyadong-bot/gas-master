package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Offline schema contracts; database constraint semantics are exercised separately in temporary tables. */
class GasH5IdentityU1SchemaTest {
    private String table(String name) throws Exception {
        return GasH5IdentityU1Support.ddl().stream().filter(s->{var m=GasH5IdentityU1Support.HEAD.matcher(s);return m.matches()&&name.equals(m.group(2));}).findFirst().orElseThrow();
    }
    @Test void onlyNineReviewedTargetsNoSeedOrActivation() throws Exception {
        assertEquals(9,GasH5IdentityU1Support.ddl().size());
        assertEquals(5,GasH5IdentityU1Support.NEW.size());
        assertFalse(GasH5IdentityU1Support.NEW.contains("gas_staff_binding"));
    }
    @Test void preservesExistingMemberPrimaryKeyAndPhoneBinding() throws Exception {
        String sql=table("gas_member");assertTrue(sql.contains("auth_version"));
        assertFalse(sql.contains("modify"));assertFalse(sql.contains("member_id"));assertFalse(sql.contains("phone"));
    }
    @Test void oneActiveRoleAcrossAllStationsUsesMemberOnly() throws Exception {
        String sql=table("gas_h5_identity_binding");assertTrue(sql.contains("unique key uk_h5_one_active_identity (active_member_id)"));
        assertTrue(sql.contains("when binding_status='ACTIVE' then member_id"));assertTrue(sql.contains("role_code in ('STAFF','STATION_ADMIN')"));
    }
    @Test void historicalStaffMappingDoesNotGrantRoles() throws Exception {
        String sql=table("gas_h5_legacy_staff_map");assertFalse(sql.contains("role_code"));assertTrue(sql.contains("'PENDING','VERIFIED','BLOCKED'"));
        assertTrue(sql.contains("unique key uk_h5_legacy_member (member_id)"));assertTrue(sql.contains("evidence_hash is not null"));
    }
    @Test void oldAndH5ShiftAndVerificationIdsAreExclusive() throws Exception {
        for(String table:List.of("gas_shift","gas_redeem_verification")){
            String sql=table(table);assertTrue(sql.contains("h5_member_id is not null"));assertTrue(sql.contains("h5_binding_id is not null"));
            assertTrue(sql.contains("h5_auth_version is not null"));assertTrue(sql.contains("h5_member_id is null"));
            assertTrue(sql.contains(table.equals("gas_shift")?"user_id is null":"staff_id is null"));
        }
    }
    @Test void orderActorsKeepSeparateColumnsAndNameSnapshots() throws Exception {
        String sql=table("gas_order");assertTrue(sql.contains("proxy_h5_name"));assertTrue(sql.contains("redeem_h5_name"));
        assertTrue(sql.contains("proxy_staff_id is null"));assertTrue(sql.contains("redeem_staff_id is null"));assertFalse(sql.contains("modify"));
    }
    @Test void newIdempotencyNamespaceNeverAltersOldPrimaryKey() throws Exception {
        String sql=table("gas_h5_station_write_request");assertTrue(sql.contains("primary key (station_id, member_id, operation, request_id)"));
        assertTrue(sql.contains("auth_version"));assertFalse(GasH5IdentityU1Support.EXISTING.contains("gas_station_write_request"));
    }
    @Test void auditAndCutoverAreVersionedWithoutEmbeddingSecrets() throws Exception {
        String audit=table("gas_h5_identity_audit");assertTrue(audit.contains("version_after-version_before=1"));
        assertTrue(audit.contains("unique key uk_h5_admin_request (admin_user_id, request_id)"));
        assertTrue(table("gas_h5_identity_migration").contains("'PREPARED','ACTIVE','READ_ONLY'"));
        assertFalse(Files.readString(GasH5IdentityU1Support.SCHEMA).contains("insert into"));
    }
    @Test void migrationCandidatesAreReadOnlyAndNeverPhoneMatchedOrAutoGranted() throws Exception {
        var statements=GasM4FixtureSchema.split(Files.readString(GasH5IdentityU1Support.SCHEMA.resolveSibling("mapping-candidates.sql")));
        assertEquals(1,statements.size());String query=statements.get(0);
        assertTrue(query.startsWith("select "));assertTrue(query.contains("on m.openid=b.openid"));
        assertTrue(query.contains("'READY_FOR_REVIEW'"));assertTrue(query.contains("'VERIFIED_PHONE_REQUIRED'"));
        assertTrue(query.contains("'MISSING_OR_MULTIPLE_WORK_ROLES'"));assertFalse(query.contains("u.phonenumber"));
        assertFalse(query.substring(0,query.indexOf("case\n")).contains("openid"));
    }
}
