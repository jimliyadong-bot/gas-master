package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.ruoyi.gas.GasM4IsolationGate.*;

/** Pure tests, never create a datasource or connect to MySQL. */
class GasM4IsolationGateTest {
    final GasM4IsolationGate gate=new GasM4IsolationGate("0123456789abcdef0123456789abcdef");
    final Instant start=Instant.parse("2026-01-01T00:00:00Z");
    Approval approval(){return new Approval(gate.fingerprint(),start,start.plusSeconds(3600));}
    @Test void exactOwnerBindsTwoDisjointResourcesAndLocalAccounts() {
        assertEquals(2,gate.targets().size());
        for(Target target:gate.targets()) {
            assertTrue(target.catalog().endsWith(gate.owner()));assertTrue(target.catalog().length()<=64);
            assertTrue(target.username().length()<=32);assertTrue(gate.runtimeUrl(target).startsWith("jdbc:mysql://127.0.0.1:3306/gas_m4_"));
        }
        assertNotEquals(gate.target(Lane.TEST).username(),gate.target(Lane.VERIFY).username());
        assertThrows(UnsupportedOperationException.class,()->gate.targets().clear());
    }
    @Test void missingMalformedAndInjectedOwnersFailClosed() {
        for(String owner:List.of("", "abc", "A".repeat(32), "x".repeat(32), "a".repeat(32)+";drop database ry"))
            assertThrows(IllegalStateException.class,()->new GasM4IsolationGate(owner));
        assertThrows(IllegalStateException.class,()->new GasM4IsolationGate(null));
    }
    @Test void fingerprintIsStableAndChangesWithOwner() {
        assertEquals(gate.fingerprint(),new GasM4IsolationGate(gate.owner()).fingerprint());
        assertNotEquals(gate.fingerprint(),new GasM4IsolationGate("f".repeat(32)).fingerprint());
        assertTrue(gate.fingerprint().matches("[0-9a-f]{64}"));
        assertFalse(gate.publicPlan().contains("password"));
    }
    @Test void approvalCannotBeMissingOrBorrowedFromOtherPlan() {
        assertThrows(IllegalStateException.class,()->gate.requireApproval(null,start));
        assertThrows(IllegalStateException.class,()->gate.requireApproval(new Approval("0".repeat(64),start,start.plusSeconds(60)),start));
        assertThrows(IllegalStateException.class,()->gate.requireApproval(new Approval(null,start,start.plusSeconds(60)),start));
    }
    @Test void approvedWindowIncludesStartButExcludesExpiryAndDoesNotAutoRenew() {
        gate.requireApproval(approval(),start);gate.requireApproval(approval(),start.plusSeconds(3599));
        for(Instant now:List.of(start.minusNanos(1),start.plusSeconds(3600),start.plusSeconds(3601)))
            assertThrows(IllegalStateException.class,()->gate.requireApproval(approval(),now));
        assertThrows(IllegalStateException.class,()->gate.requireApproval(approval(),null));
    }
    @Test void invalidAndOversizedWindowsFailClosed() {
        for(Instant end:List.of(start,start.minusSeconds(1),start.plusSeconds(3601)))
            assertThrows(IllegalStateException.class,()->gate.requireApproval(new Approval(gate.fingerprint(),start,end),start));
        assertThrows(IllegalStateException.class,()->gate.requireApproval(new Approval(gate.fingerprint(),null,start),start));
        assertThrows(IllegalStateException.class,()->gate.requireApproval(new Approval(gate.fingerprint(),start,null),start));
    }
    @Test void protectedCatalogOldM3AndForeignOwnerTargetsAreRejected() {
        Target current=gate.target(Lane.TEST);
        for(String catalog:List.of("ry","mysql","ry_m3_test_"+gate.owner(),"gas_m4_test_"+"f".repeat(32)))
            assertThrows(IllegalStateException.class,()->gate.runtimeUrl(new Target(Lane.TEST,catalog,current.username())));
        assertThrows(IllegalStateException.class,()->gate.runtimeUrl(null));
        assertThrows(IllegalStateException.class,()->gate.target(null));
    }
    @Test void runtimeIdentityRequiresExactUrlCatalogAndPrincipal() {
        Target target=gate.target(Lane.TEST);String url=gate.runtimeUrl(target), principal=target.username()+"@127.0.0.1";
        gate.requireRuntimeIdentity(target,url,target.catalog(),principal);
        for(String invalid:List.of(url.replace("127.0.0.1","localhost"),url.replace(":3306/",":3307/"),
                url.replace(target.catalog(),"ry"),url+"&allowMultiQueries=true",url.replace("127.0.0.1","other.invalid")))
            assertThrows(IllegalStateException.class,()->gate.requireRuntimeIdentity(target,invalid,target.catalog(),principal));
        assertThrows(IllegalStateException.class,()->gate.requireRuntimeIdentity(target,url,"ry",principal));
        assertThrows(IllegalStateException.class,()->gate.requireRuntimeIdentity(target,url,target.catalog(),"root@localhost"));
    }
    @Test void onlyOneExactM4OwnerMarkerForThisLaneAndAccountIsAccepted() {
        Target target=gate.target(Lane.TEST);
        gate.requireOwnerEvidence(target,gate.owner(),GasM4IsolationGate.KIND,"TEST",target.username(),1);
        for(int count:new int[]{0,2})assertThrows(IllegalStateException.class,()->gate.requireOwnerEvidence(target,gate.owner(),GasM4IsolationGate.KIND,"TEST",target.username(),count));
        assertThrows(IllegalStateException.class,()->gate.requireOwnerEvidence(target,"f".repeat(32),GasM4IsolationGate.KIND,"TEST",target.username(),1));
        assertThrows(IllegalStateException.class,()->gate.requireOwnerEvidence(target,gate.owner(),"ACTIVE","TEST",target.username(),1));
        assertThrows(IllegalStateException.class,()->gate.requireOwnerEvidence(target,gate.owner(),GasM4IsolationGate.KIND,"VERIFY",target.username(),1));
        assertThrows(IllegalStateException.class,()->gate.requireOwnerEvidence(target,gate.owner(),GasM4IsolationGate.KIND,"TEST",gate.target(Lane.VERIFY).username(),1));
    }
    @Test void publicPlanPinsNonFinancialScopeAndRestrictiveRuntimeGrantIntent() {
        for(String boundary:List.of("NO_SOURCE_READ_OR_WRITE", "MOCK_GATEWAY_ONLY", "NO_SCHEDULER", "SYNTHETIC_DATA_ONLY",
                "OWNER_AND_MIGRATION_MARKERS_SELECT_ONLY", "NO_GLOBAL_GRANT", "NO_RUNTIME_DDL", "MAX_WINDOW_SECONDS=3600"))
            assertTrue(gate.publicPlan().contains(boundary));
        assertEquals("_m4_test_owner",GasM4IsolationGate.OWNER_TABLE);
    }
}
