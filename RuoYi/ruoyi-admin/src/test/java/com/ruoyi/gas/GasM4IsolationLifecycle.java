package com.ruoyi.gas;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;
import com.ruoyi.gas.GasM4IsolationGate.*;

/** Offline-tested orchestration, NOT a JDBC adapter. Operations must enforce the permit before
 * every SQL, verify live ownership/instance/grants, and never log credentials or raw SQL errors.
 * Creation is single-shot; unknown outcomes are retained, never auto-retried or auto-cleaned.
 */
final class GasM4IsolationLifecycle {
    enum Phase { PLANNED, CREATING, READY, CLEANING, CLEANED, STOPPED }
    enum State { PLANNED, CREATE_STARTED, CREATED, MARK_STARTED, OWNED, INIT_STARTED, INITIALIZED,
        GRANT_STARTED, READY, LOCK_STARTED, LOCKED, DROP_STARTED, DROPPED }
    record Snapshot(String owner,String planSha256,Instant startsAt,Instant expiresAt,Phase phase,Map<Lane,State> schemas,Map<Lane,State> accounts,String error) {
        Snapshot {schemas=Map.copyOf(schemas);accounts=Map.copyOf(accounts);}
    }
    interface Store { void persist(Snapshot snapshot) throws Exception; }
    interface Operations {
        void verifyInstanceAndVisibility() throws Exception;
        boolean schemaAbsent(Target target) throws Exception;
        boolean accountAbsent(Target target) throws Exception;
        void createSchema(Target target) throws Exception;
        void markSchemaOwner(Target target) throws Exception;
        void createOwnedAccount(Target target) throws Exception;
        void verifySchemaOwner(Target target) throws Exception;
        void verifyAccountOwner(Target target) throws Exception;
        void initialize(Target target) throws Exception;
        void grantAndVerify(Target target) throws Exception;
        void lockAccount(Target target) throws Exception;
        boolean ownedSessionsAbsent() throws Exception;
        void dropSchema(Target target) throws Exception;
        void dropAccount(Target target) throws Exception;
    }
    private final GasM4IsolationGate gate;
    private final Approval approval;
    private final Supplier<Instant> clock;
    private final Store store;
    private final Operations operations;
    private final EnumMap<Lane,State> schemas=new EnumMap<>(Lane.class),accounts=new EnumMap<>(Lane.class);
    private Phase phase=Phase.PLANNED;
    private String error;
    GasM4IsolationLifecycle(GasM4IsolationGate gate,Approval approval,Supplier<Instant> clock,Store store,Operations operations) {
        this.gate=gate;this.approval=approval;this.clock=clock;this.store=store;this.operations=operations;
        for(Lane lane:Lane.values()){schemas.put(lane,State.PLANNED);accounts.put(lane,State.PLANNED);}
    }
    void permit() {gate.requireApproval(approval,clock.get());}
    synchronized Snapshot snapshot() {return new Snapshot(gate.owner(),gate.fingerprint(),approval.startsAt(),approval.expiresAt(),phase,schemas,accounts,error);}
    private void persist() throws Exception {store.persist(snapshot());}
    private void schema(Target target,State state) throws Exception {schemas.put(target.lane(),state);persist();}
    private void account(Target target,State state) throws Exception {accounts.put(target.lane(),state);persist();}
    private void need(boolean condition,String reason) {if(!condition)throw new IllegalStateException(reason);}
    private interface Step {void run() throws Exception;}
    private void call(Step action) throws Exception {permit();action.run();}
    private void stop(String code) {
        phase=Phase.STOPPED;error=code;
        try {persist();} catch(Exception ignored) {throw new IllegalStateException("M4_JOURNAL_UNAVAILABLE_RESOURCES_RETAINED");}
        throw new IllegalStateException(code); // No raw adapter exception/cause containing credentials.
    }
    synchronized void create() {
        permit();need(phase==Phase.PLANNED,"M4_CREATE_REENTRY_REJECTED");
        try {
            persist();call(operations::verifyInstanceAndVisibility);
            // Check ALL names before the first mutation. CREATE must still reject a racing collision.
            for(Target target:gate.targets())call(()->need(operations.schemaAbsent(target) && operations.accountAbsent(target),"M4_NAME_OCCUPIED"));
            phase=Phase.CREATING;persist();
            for(Target target:gate.targets()) {
                schema(target,State.CREATE_STARTED);call(()->operations.createSchema(target));schema(target,State.CREATED);
                schema(target,State.MARK_STARTED);call(()->operations.markSchemaOwner(target));schema(target,State.OWNED);
                account(target,State.CREATE_STARTED);call(()->operations.createOwnedAccount(target));account(target,State.OWNED);
                call(()->operations.verifySchemaOwner(target));call(()->operations.verifyAccountOwner(target));
                schema(target,State.INIT_STARTED);call(()->operations.initialize(target));schema(target,State.INITIALIZED);
                account(target,State.GRANT_STARTED);call(()->operations.grantAndVerify(target));account(target,State.READY);
                schema(target,State.READY);
            }
            for(Target target:gate.targets()) {call(()->operations.verifySchemaOwner(target));call(()->operations.verifyAccountOwner(target));}
            permit();phase=Phase.READY;persist();
        } catch(Exception failure) {stop("M4_CREATE_STOPPED_RESOURCES_RETAINED");}
    }
    synchronized void cleanup() {
        permit();need(phase==Phase.READY || phase==Phase.STOPPED,"M4_CLEANUP_PHASE_REJECTED");
        try {
            call(operations::verifyInstanceAndVisibility);
            // Unknown CREATE/MARK/DROP is deliberately not reconciled by this orchestration.
            for(Target target:gate.targets()) {
                State s=schemas.get(target.lane()),a=accounts.get(target.lane());
                need(s==State.PLANNED || s==State.OWNED || s==State.INIT_STARTED || s==State.INITIALIZED || s==State.READY || s==State.DROPPED,"M4_SCHEMA_OUTCOME_UNPROVEN");
                need(a==State.PLANNED || a==State.OWNED || a==State.GRANT_STARTED || a==State.READY || a==State.LOCKED || a==State.DROPPED,"M4_ACCOUNT_OUTCOME_UNPROVEN");
                if(s==State.PLANNED || s==State.DROPPED)call(()->need(operations.schemaAbsent(target),"M4_SCHEMA_NAME_REUSED"));
                else call(()->operations.verifySchemaOwner(target));
                if(a==State.PLANNED || a==State.DROPPED)call(()->need(operations.accountAbsent(target),"M4_ACCOUNT_NAME_REUSED"));
                else call(()->operations.verifyAccountOwner(target));
            }
            phase=Phase.CLEANING;persist();
            for(Target target:gate.targets())if(accounts.get(target.lane())!=State.PLANNED && accounts.get(target.lane())!=State.DROPPED) {
                account(target,State.LOCK_STARTED);call(()->operations.lockAccount(target));account(target,State.LOCKED);
            }
            call(()->need(operations.ownedSessionsAbsent(),"M4_SESSIONS_REMAIN")); // No KILL, no waiting loop.
            for(Target target:gate.targets()) {
                if(schemas.get(target.lane())!=State.PLANNED && schemas.get(target.lane())!=State.DROPPED) {
                    call(()->operations.verifySchemaOwner(target));call(()->need(operations.ownedSessionsAbsent(),"M4_SESSIONS_REMAIN"));
                    schema(target,State.DROP_STARTED);call(()->operations.dropSchema(target));schema(target,State.DROPPED);
                }
            }
            for(Target target:gate.targets())if(accounts.get(target.lane())!=State.PLANNED && accounts.get(target.lane())!=State.DROPPED) {
                call(()->operations.verifyAccountOwner(target));call(()->need(operations.ownedSessionsAbsent(),"M4_SESSIONS_REMAIN"));
                account(target,State.DROP_STARTED);call(()->operations.dropAccount(target));account(target,State.DROPPED);
            }
            permit();phase=Phase.CLEANED;persist();
        } catch(Exception failure) {stop("M4_CLEANUP_STOPPED_RESOURCES_RETAINED");}
    }
}
