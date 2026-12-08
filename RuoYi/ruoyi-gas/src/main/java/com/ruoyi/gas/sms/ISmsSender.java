package com.ruoyi.gas.sms;

/** Sensitive template parameters belong only at the transport boundary, never in logs/audits. */
public interface ISmsSender {
    /** bizType/templateCode are internal aliases; a real adapter maps approved templates explicitly. */
    SmsSendResult sendDetailed(String phone, String templateCode, String paramsJson, String bizType);

    /** Legacy reminder caller; true means mock processing or provider acceptance, not delivery. */
    default boolean send(String phone, String templateCode, String paramsJson, String bizType) {
        return sendDetailed(phone, templateCode, paramsJson, bizType).successful();
    }

    /** Real reminders remain disabled until their structured templates and dispatch protocol are ready. */
    default boolean remindersEnabled() { return false; }
}
