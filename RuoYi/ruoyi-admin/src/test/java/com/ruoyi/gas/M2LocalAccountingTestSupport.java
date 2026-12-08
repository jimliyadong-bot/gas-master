package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doNothing;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import com.ruoyi.gas.service.InventoryAccountingGate;
import com.ruoyi.gas.service.impl.InventoryReservationV2Service;

/** Baseline local integration-test scope only. Never inserts a migration marker or changes global DB isolation.
 * Subclasses must require GAS_ALLOW_DB_TESTS, and use rollback or cleanup by captured generated IDs.
 */
abstract class M2LocalAccountingTestSupport
{
    @Autowired private DataSource m2Datasource;
    @Autowired private JdbcTemplate m2Jdbc;
    @MockitoSpyBean private InventoryAccountingGate m2Gate;
    @Autowired protected InventoryReservationV2Service reservationRecovery;

    @DynamicPropertySource static void fixedLocalBaseline(DynamicPropertyRegistry r) {
        GasLocalTestTarget.register(r);
        r.add("spring.datasource.druid.slave.enabled",()->false);
        r.add("spring.quartz.auto-startup",()->false);r.add("spring.quartz.job-store-type",()->"memory");
    }
    @BeforeEach void localUnmigratedAccountingFixtureOnly() throws Exception {
        assertEquals("true",System.getenv("GAS_ALLOW_DB_TESTS"));
        try(var c=m2Datasource.getConnection()) {
            var uri=java.net.URI.create(c.getMetaData().getURL().substring(5));
            assertEquals("127.0.0.1",uri.getHost());assertEquals(3306,uri.getPort());GasLocalTestTarget.assertExpected(c);
            assertEquals("LEGACY",GasLocalTestTarget.mode(),"ordinary regressions require an unmigrated baseline");
        }
        assertEquals(0L,m2Jdbc.queryForObject("select count(*) from gas_inventory_accounting_migration",Long.class),"baseline tests must not change a real migrated environment");
        doNothing().when(m2Gate).requireActive(); // this Spring test context only; real gate covered by isolated rehearsal
    }
}
