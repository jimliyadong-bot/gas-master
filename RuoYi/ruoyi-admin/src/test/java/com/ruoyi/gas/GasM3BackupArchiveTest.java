package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.*;
import java.sql.Connection;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Archive boundary tests only; synthetic minimal definitions are not a restore attestation. */
class GasM3BackupArchiveTest
{
    @Test void exactCandidateContainsOnlyTheNewTableStatement() throws Exception {assertTrue(GasM3BackupArchive.candidate(ddl()).startsWith("create table gas_redeem_verification ("));}
    @Test void anyCandidateByteChangeRequiresNewReview() throws Exception {assertThrows(AssertionError.class,()->GasM3BackupArchive.candidate(ddl()+"\n"));}
    @Test void completeNarrowArchiveValidates() throws Exception {GasM3BackupArchive.validate(archive());}
    @Test void scopeCannotExpandIntoAuthenticationData() throws Exception {var a=archive();a.identityIds.put("gas_staff_binding",List.of("1"));assertThrows(AssertionError.class,()->GasM3BackupArchive.validate(a));}
    @Test void definitionsMustMatchCapturedHashes() throws Exception {var a=archive();a.definitions.put("gas_order",a.definitions.get("gas_order")+" ");assertThrows(AssertionError.class,()->GasM3BackupArchive.validate(a));}
    @Test void sameCountIdentitySubstitutionIsDetected() throws Exception {var a=archive();a.identityIds.put("sys_user",List.of("2"));assertThrows(AssertionError.class,()->GasM3BackupArchive.validate(a));}
    @Test void receiptMustRemainActiveAndComplete() throws Exception {
        var a=archive();a.activeRow.set(2,"VERIFIED");assertThrows(AssertionError.class,()->GasM3BackupArchive.validate(a));
        var missing=archive();missing.activeRow.set(7,null);assertThrows(AssertionError.class,()->GasM3BackupArchive.validate(missing));
    }
    @Test void restoreCannotTargetSourceCatalog() throws Exception {
        var a=archive();var resource=GasM3RestoreResources.plan();resource.databaseState="OWNED";resource.accountState="GRANTED";
        Connection c=mock(Connection.class);when(c.getCatalog()).thenReturn("ry");var fence=mock(GasM3SourceWriteFence.class);
        assertThrows(AssertionError.class,()->GasM3BackupArchive.restoreAndVerify(c,resource,a,fence));verify(c).getCatalog();verifyNoMoreInteractions(c);verifyNoInteractions(fence);
    }
    @Test void restoreCannotStartFromUnownedOrLockedResource() throws Exception {
        var a=archive();var resource=GasM3RestoreResources.plan();Connection c=mock(Connection.class);var fence=mock(GasM3SourceWriteFence.class);
        assertThrows(AssertionError.class,()->GasM3BackupArchive.restoreAndVerify(c,resource,a,fence));
        resource.databaseState="OWNED";resource.accountState="LOCKED";assertThrows(AssertionError.class,()->GasM3BackupArchive.restoreAndVerify(c,resource,a,fence));verifyNoInteractions(c,fence);
    }
    static String ddl() throws Exception {return Files.readString(Path.of("..","sql","gas_m3_verification_upgrade.sql"));}
    static GasM3BackupArchive.Archive archive() throws Exception {
        var a=new GasM3BackupArchive.Archive();a.ddlSource=ddl();a.serverUuid="00000000-0000-0000-0000-000000000001";a.collation="utf8mb4_general_ci";
        a.identityIds.put("sys_user",List.of("1"));a.identityIds.put("gas_member",List.of("1"));
        a.activeRow=new ArrayList<>(List.of("M2_ACCOUNTING_V2","2","ACTIVE","0","a".repeat(64),"fixture","2026-11-22 10:00:00.123456","2026-11-22 10:00:01.123456","2026-11-22 10:00:02.123456"));
        Map<String,Object> report=new TreeMap<>();
        for(String table:GasM3RestoreResources.TABLES) {
            String definition="CREATE TABLE `"+table+"` (`id` bigint) ENGINE=InnoDB";a.definitions.put(table,definition);
            long rows=GasM3BackupArchive.ID_COLUMNS.containsKey(table) || table.equals("gas_inventory_accounting_migration")?1:0;
            report.put(table,Map.of("ddlSha256",M3SourceSnapshot.sha(definition),"rows",rows));
        }
        for(var ids:a.identityIds.entrySet())report.put(ids.getKey()+".safeFieldsSha256",GasM3BackupArchive.idDigest(ids.getValue()));
        a.sourceReport=GasM3BackupArchive.JSON.writeValueAsString(report);return a;
    }
}
