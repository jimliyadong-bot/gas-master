package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.ruoyi.gas.GasM4IsolationGate.*;
import com.ruoyi.gas.GasM4IsolationLifecycle.*;

/** Fake operations only. No database connection, filesystem credentials or real resource mutation. */
class GasM4IsolationLifecycleTest {
    static class Fixture implements Operations {
        final GasM4IsolationGate gate=new GasM4IsolationGate("502e4eb1135341798eeeb0041a188969");
        final Instant start=Instant.parse("2026-01-01T00:00:00Z");
        Instant now=start;
        final List<Snapshot> saved=new ArrayList<>();final List<String> calls=new ArrayList<>();
        final Set<Lane> schemas=EnumSet.noneOf(Lane.class),accounts=EnumSet.noneOf(Lane.class),marked=EnumSet.noneOf(Lane.class),locked=EnumSet.noneOf(Lane.class);
        String failAt; boolean failJournal,live,badOwner,expireDuringInit,unknownCreate,unknownDrop;
        final GasM4IsolationLifecycle run=new GasM4IsolationLifecycle(gate,new Approval(gate.fingerprint(),start,start.plusSeconds(3600)),()->now,snapshot->{
            if(failJournal && snapshot.schemas().get(Lane.TEST)==State.CREATE_STARTED){failJournal=false;throw new Exception("fixture storage failure");}
            saved.add(snapshot);
        },this);
        Snapshot last(){return saved.get(saved.size()-1);}
        void step(String operation) throws Exception {calls.add(operation);if(operation.equals(failAt))throw new Exception("fixture sensitive adapter detail must not escape");}
        public void verifyInstanceAndVisibility() throws Exception {step("instance");}
        public boolean schemaAbsent(Target t) throws Exception {step("schemaAbsent:"+t.lane());return !schemas.contains(t.lane());}
        public boolean accountAbsent(Target t) throws Exception {step("accountAbsent:"+t.lane());return !accounts.contains(t.lane());}
        public void createSchema(Target t) throws Exception {
            assertEquals(State.CREATE_STARTED,last().schemas().get(t.lane()));step("createSchema:"+t.lane());schemas.add(t.lane());
            if(unknownCreate)throw new Exception("fixture unknown create outcome");
        }
        public void markSchemaOwner(Target t) throws Exception {assertEquals(State.MARK_STARTED,last().schemas().get(t.lane()));step("mark:"+t.lane());marked.add(t.lane());}
        public void createOwnedAccount(Target t) throws Exception {assertEquals(State.CREATE_STARTED,last().accounts().get(t.lane()));step("createAccount:"+t.lane());accounts.add(t.lane());}
        public void verifySchemaOwner(Target t) throws Exception {step("schemaOwner:"+t.lane());if(badOwner || !marked.contains(t.lane()))throw new Exception("fixture owner mismatch");}
        public void verifyAccountOwner(Target t) throws Exception {step("accountOwner:"+t.lane());if(badOwner || !accounts.contains(t.lane()))throw new Exception("fixture owner mismatch");}
        public void initialize(Target t) throws Exception {assertEquals(State.INIT_STARTED,last().schemas().get(t.lane()));step("initialize:"+t.lane());if(expireDuringInit)now=start.plusSeconds(3600);}
        public void grantAndVerify(Target t) throws Exception {assertEquals(State.GRANT_STARTED,last().accounts().get(t.lane()));step("grant:"+t.lane());}
        public void lockAccount(Target t) throws Exception {assertEquals(State.LOCK_STARTED,last().accounts().get(t.lane()));step("lock:"+t.lane());locked.add(t.lane());}
        public boolean ownedSessionsAbsent() throws Exception {assertTrue(locked.containsAll(accounts));step("sessions");return !live;}
        public void dropSchema(Target t) throws Exception {
            assertEquals(State.DROP_STARTED,last().schemas().get(t.lane()));assertFalse(live);assertTrue(locked.containsAll(accounts));
            step("dropSchema:"+t.lane());schemas.remove(t.lane());marked.remove(t.lane());if(unknownDrop)throw new Exception("fixture unknown drop outcome");
        }
        public void dropAccount(Target t) throws Exception {assertEquals(State.DROP_STARTED,last().accounts().get(t.lane()));assertTrue(schemas.isEmpty());step("dropAccount:"+t.lane());accounts.remove(t.lane());}
        long count(String prefix){return calls.stream().filter(call->call.startsWith(prefix)).count();}
    }
    @Test void acknowledgedCreationAndCleanupPersistIntentBeforeEveryMutation() {
        Fixture f=new Fixture();f.run.create();assertEquals(Phase.READY,f.run.snapshot().phase());
        assertEquals(2,f.schemas.size());assertEquals(2,f.accounts.size());
        f.run.cleanup();assertEquals(Phase.CLEANED,f.run.snapshot().phase());assertTrue(f.schemas.isEmpty());assertTrue(f.accounts.isEmpty());
        assertEquals(2,f.count("dropSchema:"));assertEquals(2,f.count("dropAccount:"));
        assertThrows(UnsupportedOperationException.class,()->f.saved.get(0).schemas().clear());
        assertEquals(State.PLANNED,f.saved.get(0).schemas().get(Lane.TEST));
        for(Snapshot snapshot:f.saved) {
            assertEquals(f.gate.owner(),snapshot.owner());assertEquals(f.gate.fingerprint(),snapshot.planSha256());
            assertEquals(f.start,snapshot.startsAt());assertEquals(f.start.plusSeconds(3600),snapshot.expiresAt());
        }
    }
    @Test void anyOccupiedNameStopsBeforeFirstCreation() {
        Fixture f=new Fixture();f.accounts.add(Lane.VERIFY);
        assertThrows(IllegalStateException.class,f.run::create);assertEquals(0,f.count("create"));
        assertThrows(IllegalStateException.class,f.run::cleanup);assertEquals(0,f.count("lock:"));assertEquals(0,f.count("drop"));
    }
    @Test void instanceVisibilityFailureHasNoMutation() {
        Fixture f=new Fixture();f.failAt="instance";assertThrows(IllegalStateException.class,f.run::create);
        assertEquals(List.of("instance"),f.calls);assertEquals(Phase.STOPPED,f.run.snapshot().phase());
    }
    @Test void unknownCreateIsNotRetriedAdoptedOrAutomaticallyDropped() {
        Fixture f=new Fixture();f.unknownCreate=true;assertThrows(IllegalStateException.class,f.run::create);
        assertTrue(f.schemas.contains(Lane.TEST));assertEquals(State.CREATE_STARTED,f.run.snapshot().schemas().get(Lane.TEST));
        assertThrows(IllegalStateException.class,f.run::create);assertThrows(IllegalStateException.class,f.run::cleanup);
        assertEquals(1,f.count("createSchema:"));assertEquals(0,f.count("drop"));assertEquals(0,f.count("mark:"));
    }
    @Test void ownerMarkFailureRetainsAcknowledgedButUnprovenSchema() {
        Fixture f=new Fixture();f.failAt="mark:TEST";assertThrows(IllegalStateException.class,f.run::create);
        assertEquals(State.MARK_STARTED,f.run.snapshot().schemas().get(Lane.TEST));assertThrows(IllegalStateException.class,f.run::cleanup);
        assertTrue(f.schemas.contains(Lane.TEST));assertEquals(0,f.count("drop"));
    }
    @Test void unknownAccountCreationPreventsCleanup() {
        Fixture f=new Fixture();f.failAt="createAccount:TEST";assertThrows(IllegalStateException.class,f.run::create);
        assertEquals(State.CREATE_STARTED,f.run.snapshot().accounts().get(Lane.TEST));assertThrows(IllegalStateException.class,f.run::cleanup);
        assertEquals(0,f.count("drop"));
    }
    @Test void initializationFailureCanOnlyCleanProvenOwnedResourcesOnExplicitCleanup() {
        Fixture f=new Fixture();f.failAt="initialize:TEST";assertThrows(IllegalStateException.class,f.run::create);
        assertEquals(0,f.count("drop"));f.failAt=null;f.run.cleanup();
        assertEquals(Phase.CLEANED,f.run.snapshot().phase());assertEquals(1,f.count("dropSchema:"));assertEquals(1,f.count("dropAccount:"));
    }
    @Test void partialGrantsNeverPublishReadyAndCanBeFencedForCleanup() {
        Fixture f=new Fixture();f.failAt="grant:TEST";assertThrows(IllegalStateException.class,f.run::create);
        assertEquals(Phase.STOPPED,f.run.snapshot().phase());assertEquals(State.GRANT_STARTED,f.run.snapshot().accounts().get(Lane.TEST));
        f.failAt=null;f.run.cleanup();assertTrue(f.accounts.isEmpty());
    }
    @Test void failedIntentPersistencePreventsItsExternalOperation() {
        Fixture f=new Fixture();f.failJournal=true;assertThrows(IllegalStateException.class,f.run::create);
        assertEquals(0,f.count("createSchema:"));assertTrue(f.schemas.isEmpty());
    }
    @Test void expiredApprovalDoesNotTouchOperationsOrRenewWindow() {
        Fixture f=new Fixture();f.now=f.start.plusSeconds(3600);assertThrows(IllegalStateException.class,f.run::create);
        assertTrue(f.calls.isEmpty());assertTrue(f.saved.isEmpty());
    }
    @Test void expiryDuringCreationStopsBeforeNextExternalOperationAndKeepsResources() {
        Fixture f=new Fixture();f.expireDuringInit=true;assertThrows(IllegalStateException.class,f.run::create);
        assertEquals(0,f.count("grant:"));assertTrue(f.schemas.contains(Lane.TEST));
        int calls=f.calls.size();assertThrows(IllegalStateException.class,f.run::cleanup);assertEquals(calls,f.calls.size());
    }
    @Test void activeConnectionsBlockDropAndOnlyExplicitRetryAfterNormalExitCanContinue() {
        Fixture f=new Fixture();f.run.create();f.live=true;assertThrows(IllegalStateException.class,f.run::cleanup);
        assertEquals(2,f.locked.size());assertEquals(0,f.count("drop"));assertEquals(2,f.schemas.size());
        f.live=false;f.run.cleanup();assertEquals(Phase.CLEANED,f.run.snapshot().phase());
    }
    @Test void unknownAccountLockIsNotAutomaticallyRetried() {
        Fixture f=new Fixture();f.run.create();f.failAt="lock:TEST";
        assertThrows(IllegalStateException.class,f.run::cleanup);
        assertEquals(State.LOCK_STARTED,f.run.snapshot().accounts().get(Lane.TEST));
        f.failAt=null;assertThrows(IllegalStateException.class,f.run::cleanup);
        assertEquals(1,f.count("lock:"));assertEquals(0,f.count("drop"));
    }
    @Test void changedOwnershipStopsCleanupBeforeLocksAndDrops() {
        Fixture f=new Fixture();f.run.create();f.badOwner=true;assertThrows(IllegalStateException.class,f.run::cleanup);
        assertEquals(0,f.count("lock:"));assertEquals(0,f.count("drop"));assertEquals(2,f.schemas.size());
    }
    @Test void unknownDropIsNotRetriedOrClassifiedAsSuccess() {
        Fixture f=new Fixture();f.run.create();f.unknownDrop=true;assertThrows(IllegalStateException.class,f.run::cleanup);
        assertEquals(State.DROP_STARTED,f.run.snapshot().schemas().get(Lane.TEST));assertEquals(Phase.STOPPED,f.run.snapshot().phase());
        assertThrows(IllegalStateException.class,f.run::cleanup);assertEquals(1,f.count("dropSchema:"));assertEquals(0,f.count("dropAccount:"));
    }
    @Test void adapterDetailsAreNotExposedInFailureOrPublicSnapshot() {
        Fixture f=new Fixture();f.failAt="initialize:TEST";
        var error=assertThrows(IllegalStateException.class,f.run::create);
        assertEquals("M4_CREATE_STOPPED_RESOURCES_RETAINED",error.getMessage());assertNull(error.getCause());
        assertFalse(f.run.snapshot().toString().contains("sensitive adapter"));
    }
}
