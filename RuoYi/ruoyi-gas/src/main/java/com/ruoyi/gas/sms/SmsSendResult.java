package com.ruoyi.gas.sms;

/** Only bounded, non-secret metadata. ACCEPTED means provider acceptance, never handset delivery. */
public record SmsSendResult(Outcome outcome, String templateCode, String providerBizId, String reason) {
    public enum Outcome { MOCK, ACCEPTED, REJECTED, UNKNOWN, DISABLED }
    public SmsSendResult {
        if (outcome == null) throw new IllegalArgumentException("SMS outcome required");
        if (templateCode == null || !templateCode.matches("[A-Za-z0-9_]{1,32}")) throw new IllegalArgumentException("Invalid SMS template identifier");
        if (providerBizId != null && !providerBizId.matches("[A-Za-z0-9_^.-]{1,64}")) throw new IllegalArgumentException("Invalid SMS receipt identifier");
        if (outcome == Outcome.ACCEPTED && providerBizId == null) throw new IllegalArgumentException("SMS acceptance requires receipt");
        if (reason != null && !reason.matches("[A-Z_]{1,64}")) throw new IllegalArgumentException("Invalid SMS outcome category");
    }
    public boolean successful() { return outcome == Outcome.MOCK || outcome == Outcome.ACCEPTED; }
    public String auditStatus() {
        return switch (outcome) { case ACCEPTED -> "SUCCESS"; case REJECTED -> "FAILED"; default -> outcome.name(); };
    }
    public static SmsSendResult unavailable(String template) { return new SmsSendResult(Outcome.DISABLED, template, null, "CHANNEL_DISABLED"); }
    public static SmsSendResult unknown(String template) { return new SmsSendResult(Outcome.UNKNOWN, template, null, "RESULT_UNCONFIRMED"); }
}
