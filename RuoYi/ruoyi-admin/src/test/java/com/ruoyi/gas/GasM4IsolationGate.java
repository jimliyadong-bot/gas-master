package com.ruoyi.gas;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

/** Pure validation only: no JDBC, credentials, configuration loading, DDL or cleanup.
 * A future executor must validate approval BEFORE opening a connection and on every operation,
 * verify instance identity and persisted creation evidence, then inspect live ownership/grants.
 * This class alone does not establish ownership or make an installation safe.
 */
final class GasM4IsolationGate {
    static final String KIND="M4_FIXTURE_ONLY";
    static final String OWNER_TABLE="_m4_test_owner";
    static final Duration MAX_WINDOW=Duration.ofMinutes(60);
    enum Lane { TEST, VERIFY }
    record Target(Lane lane,String catalog,String username) { }
    record Approval(String planSha256,Instant startsAt,Instant expiresAt) { }
    private final String owner;
    private final List<Target> targets;
    GasM4IsolationGate(String owner) {
        require(owner!=null && owner.matches("[0-9a-f]{32}"),"M4_OWNER_INVALID");
        this.owner=owner;
        targets=List.of(new Target(Lane.TEST,"gas_m4_test_"+owner,"gm4t_"+owner.substring(0,24)),
                new Target(Lane.VERIFY,"gas_m4_verify_"+owner,"gm4v_"+owner.substring(0,24)));
    }
    String owner() {return owner;}
    List<Target> targets() {return targets;}
    String publicPlan() {
        StringBuilder text=new StringBuilder("M4_ISOLATION_V1\n127.0.0.1:3306\n"+KIND+"\n"+owner+"\n");
        for(Target target:targets)text.append(target.lane()).append('|').append(target.catalog()).append('|')
            .append(target.username()).append("@127.0.0.1\n");
        return text.append("SYNTHETIC_DATA_ONLY\nNO_SOURCE_READ_OR_WRITE\nMOCK_GATEWAY_ONLY\nNO_SCHEDULER\n")
            .append("TABLE_SCOPED_DML_ONLY;OWNER_AND_MIGRATION_MARKERS_SELECT_ONLY\n")
            .append("NO_GLOBAL_GRANT;NO_GRANT_OPTION;NO_RUNTIME_DDL\nMAX_WINDOW_SECONDS=3600\n").toString();
    }
    String fingerprint() {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(publicPlan().getBytes(StandardCharsets.UTF_8)));}
        catch(Exception impossible){throw new IllegalStateException("M4_DIGEST_UNAVAILABLE");}
    }
    void requireApproval(Approval approval,Instant now) {
        require(approval!=null && fingerprint().equals(approval.planSha256()),"M4_APPROVAL_MISMATCH");
        require(now!=null && approval.startsAt()!=null && approval.expiresAt()!=null,"M4_WINDOW_MISSING");
        require(approval.expiresAt().isAfter(approval.startsAt())
                && Duration.between(approval.startsAt(),approval.expiresAt()).compareTo(MAX_WINDOW)<=0,"M4_WINDOW_INVALID");
        require(!now.isBefore(approval.startsAt()) && now.isBefore(approval.expiresAt()),"M4_WINDOW_CLOSED");
    }
    Target target(Lane lane) {
        require(lane!=null,"M4_LANE_MISSING");
        return targets.stream().filter(target->target.lane()==lane).findFirst().orElseThrow();
    }
    String runtimeUrl(Target target) {
        require(target!=null && targets.contains(target),"M4_TARGET_UNAPPROVED");
        return "jdbc:mysql://127.0.0.1:3306/"+target.catalog()
            +"?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
            +"&allowMultiQueries=false&autoReconnect=false&connectTimeout=5000&socketTimeout=15000";
    }
    void requireRuntimeIdentity(Target target,String actualUrl,String actualCatalog,String actualPrincipal) {
        require(runtimeUrl(target).equals(actualUrl),"M4_ENDPOINT_MISMATCH");
        require(target.catalog().equals(actualCatalog),"M4_CATALOG_MISMATCH");
        require((target.username()+"@127.0.0.1").equals(actualPrincipal),"M4_PRINCIPAL_MISMATCH");
    }
    void requireOwnerEvidence(Target target,String markerOwner,String markerKind,String markerLane,String markerUsername,int rowCount) {
        require(target!=null && targets.contains(target),"M4_TARGET_UNAPPROVED");
        require(rowCount==1 && owner.equals(markerOwner) && KIND.equals(markerKind)
            && target.lane().name().equals(markerLane) && target.username().equals(markerUsername),"M4_OWNER_EVIDENCE_MISMATCH");
    }
    private static void require(boolean condition,String message) {if(!condition)throw new IllegalStateException(message);}
}
