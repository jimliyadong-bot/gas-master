package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import com.ruoyi.gas.migration.GasInventoryMigrationExecutor;
import org.junit.jupiter.api.Test;

/** Pure JVM contract checks; no database connection and no operator write flag. */
class GasM2MigrationContractTest
{
    @Test void backfillAndActivationAreIndependentlyDeniedBeforeConnection() throws Exception {
        assertNull(System.getenv("GAS_ALLOW_M2_BACKFILL")); assertNull(System.getenv("GAS_ALLOW_M2_ACTIVATE")); assertNull(System.getenv("GAS_ALLOW_M2_REHEARSAL"));
        DataSource ds=mock(DataSource.class); var tool=new GasInventoryMigrationExecutor(ds,Path.of("..","sql"));
        assertThrows(SecurityException.class,()->tool.backfill(null)); assertThrows(SecurityException.class,()->tool.activate(null));
        assertThrows(SecurityException.class,()->GasInventoryMigrationExecutor.forRehearsal(ds,Path.of("..","sql"),"ry_m2_rehearsal_"+"a".repeat(32)));
        verifyNoInteractions(ds);
    }
    @Test void parserPreservesQuotedSemicolonsAndRejectsIncompleteInput() {
        assertEquals(List.of("select 'a;''b'","select 2"),GasInventoryMigrationExecutor.statements("-- comment\nselect 'a;''b';\nselect 2;"));
        assertThrows(IllegalStateException.class,()->GasInventoryMigrationExecutor.statements("select 'unterminated;"));
        assertThrows(IllegalStateException.class,()->GasInventoryMigrationExecutor.statements("select 1"));
        assertThrows(IllegalStateException.class,()->GasInventoryMigrationExecutor.statements("/* hidden */ select 1;"));
    }
    @Test void checkNormalizationPreservesGroupingAndAsciiLiteralCase() {
        String original="a = 1 and (b = 2 or c in ('DONE','CANCELLED'))";
        String canonical="(((`a` = 1) and ((`b` = 2) or (`c` in (_ascii'DONE',_ascii'CANCELLED')))))";
        assertEquals(GasInventoryMigrationExecutor.canonicalCheck(original),GasInventoryMigrationExecutor.canonicalCheck(canonical));
        assertNotEquals(GasInventoryMigrationExecutor.canonicalCheck(original),GasInventoryMigrationExecutor.canonicalCheck("(a=1 and b=2) or c in ('DONE','CANCELLED')"));
        assertNotEquals(GasInventoryMigrationExecutor.canonicalCheck("c in ('DONE')"),GasInventoryMigrationExecutor.canonicalCheck("c in ('done')"));
    }
    @Test void metadataDistinguishesRequiredDefaultsAndAutoIncrement() {
        assertNotEquals(GasInventoryMigrationExecutor.columnSignature("int","","NO",null,"0",""),GasInventoryMigrationExecutor.columnSignature("int","","NO",null,null,""));
        assertNotEquals(GasInventoryMigrationExecutor.columnSignature("bigint","","NO",null,null,"auto_increment"),GasInventoryMigrationExecutor.columnSignature("bigint","","NO",null,null,""));
        assertEquals(GasInventoryMigrationExecutor.columnSignature("decimal","14,2","NO",null,"0",""),GasInventoryMigrationExecutor.columnSignature("decimal","14,2","NO",null,"0.00",""));
        assertNotEquals(GasInventoryMigrationExecutor.columnSignature("datetime","6","NO",null,null,""),GasInventoryMigrationExecutor.columnSignature("datetime","6","NO",null,"CURRENT_TIMESTAMP(6)","DEFAULT_GENERATED"));
    }
    @Test void literalBackticksCharsetsAndInnerEscapesAreNotErased() {
        assertNotEquals(GasInventoryMigrationExecutor.canonicalCheck("task_status in ('DONE')"),GasInventoryMigrationExecutor.canonicalCheck("task_status in ('DO`NE')"));
        assertNotEquals(GasInventoryMigrationExecutor.canonicalCheck("c in ('_ascii')"),GasInventoryMigrationExecutor.canonicalCheck("c in ('')"));
        assertEquals(GasInventoryMigrationExecutor.canonicalCheck("c in ('DONE')"),GasInventoryMigrationExecutor.canonicalCheck("c in (_utf8mb4\\'DONE\\')"));
        String quote="\\'",inner="\\\\\\'";
        String oneLiteral="c in(_utf8mb4"+quote+"DONE"+inner+","+inner+"CANCELLED"+quote+")";
        assertNotEquals(GasInventoryMigrationExecutor.canonicalCheck("c in('DONE','CANCELLED')"),GasInventoryMigrationExecutor.canonicalCheck(oneLiteral));
    }
    @Test void mappingsAreAppendOnlyAndDoNotActivateOrDebitLegacyBalances() {
        var sql=GasInventoryMigrationExecutor.mappingStatements(); assertEquals(4,sql.size());
        String[] tables={"consumption","allocation","reservation","reserve_task"};
        for(int i=0;i<4;i++) {
            assertTrue(sql.get(i).startsWith("insert into gas_inventory_"+tables[i]+"("));
            assertFalse(sql.get(i).contains("on duplicate")); assertFalse(sql.get(i).contains("insert ignore"));
            assertFalse(sql.get(i).contains("CONSUME_TOTAL")); assertFalse(sql.get(i).contains("'ACTIVE'"));
            assertFalse(sql.get(i).matches("(?is).*\\b(update|delete|truncate|drop)\\s+gas_.*"));
        }
    }
}
