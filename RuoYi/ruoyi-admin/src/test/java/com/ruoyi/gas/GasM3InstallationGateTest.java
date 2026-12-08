package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

/** Pure gates. No operator action, connection, directory creation or fabricated maintenance consent. */
class GasM3InstallationGateTest {
    static final long NOW=1000000;
    static GasM3InstallationGate.Window window() {
        var w=new GasM3InstallationGate.Window();w.id="a".repeat(32);w.action="PREPARE";w.operator="unit-fixture";
        w.target="127.0.0.1:3306/ry";w.mode="PROJECT_READ_LOCK_WITH_ADMIN_DDL_EXCLUSION";
        w.startedAtMillis=NOW-1000;w.expiresAtMillis=NOW+1000;
        w.administratorsExcludeDependencyDdl=true;w.privateResourcesIsolated=true;return w;
    }
    @Test void validBoundedWindowPasses(){GasM3InstallationGate.validate(window(),"PREPARE",NOW,null);}
    @Test void noWindowMeansNoAction(){assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(null,"PREPARE",NOW,null));}
    @Test void ordinaryIdleObservationIsNotAdministratorConsent(){var w=window();w.administratorsExcludeDependencyDdl=false;assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(w,"PREPARE",NOW,null));}
    @Test void privateResourceIsolationIsRequired(){var w=window();w.privateResourcesIsolated=false;assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(w,"PREPARE",NOW,null));}
    @Test void differentTargetIsRejected(){var w=window();w.target="127.0.0.1:3306/other";assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(w,"PREPARE",NOW,null));}
    @Test void expiredWindowCannotBeReused(){var w=window();w.expiresAtMillis=NOW;assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(w,"PREPARE",NOW,null));}
    @Test void futureWindowCannotAuthorizeCurrentAction(){var w=window();w.startedAtMillis=NOW+1;assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(w,"PREPARE",NOW,null));}
    @Test void unboundedWindowIsRejected(){var w=window();w.expiresAtMillis=w.startedAtMillis+600001;assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(w,"PREPARE",NOW,null));}
    @Test void prepareConsentDoesNotAuthorizeInstall(){assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(window(),"INSTALL",NOW,null));}
    @Test void installNeedsDifferentWindowId(){var w=window();w.action="INSTALL";assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(w,"INSTALL",NOW,w.id));}
    @Test void operatorCannotBeMissing(){var w=window();w.operator=" ";assertThrows(AssertionError.class,()->GasM3InstallationGate.validate(w,"PREPARE",NOW,null));}
    static GasM3InstallationToolTest.Receipt prepared() {
        var r=new GasM3InstallationToolTest.Receipt();r.phase="BACKUP_VERIFIED_RESOURCES_CLEANED";
        r.resource.databaseState="DROPPED";r.resource.accountState="DROPPED";
        r.prepareWindow=window();r.backupSha256="b".repeat(64);r.protocolSha256="c".repeat(64);
        r.expectedM3Definition="CREATE TABLE `gas_redeem_verification` (fixture)";return r;
    }
    @Test void onlyVerifiedCleanedBackupIsEligible(){GasM3InstallationToolTest.requirePrepared(prepared());}
    @Test void leftoverAccountBlocksInstall(){var r=prepared();r.resource.accountState="LOCKED";assertThrows(AssertionError.class,()->GasM3InstallationToolTest.requirePrepared(r));}
    @Test void unknownInstallCannotBeRetried(){var r=prepared();r.phase="FAILED_OR_UNCERTAIN";assertThrows(AssertionError.class,()->GasM3InstallationToolTest.requirePrepared(r));}
    @Test void connectionCloseStillPendingIsNotVerified(){var r=prepared();r.phase="VERIFIED_AWAITING_CONNECTION_CLOSE";assertThrows(AssertionError.class,()->GasM3InstallationToolTest.requirePrepared(r));}
    @Test void malformedDigestBlocksInstall(){var r=prepared();r.backupSha256="changed";assertThrows(AssertionError.class,()->GasM3InstallationToolTest.requirePrepared(r));}
    @Test void missingProtocolCannotAuthorizePrepare(){var p=new GasM3RestoreProtocolProbeTest.Receipt();assertThrows(AssertionError.class,()->GasM3InstallationToolTest.requireProtocol(p));}
}
