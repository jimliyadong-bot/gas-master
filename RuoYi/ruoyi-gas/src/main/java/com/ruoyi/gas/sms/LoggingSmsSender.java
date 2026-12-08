package com.ruoyi.gas.sms;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Explicit local Mock only; constructed by SmsSenderConfiguration, never an automatic real fallback. */
public final class LoggingSmsSender implements ISmsSender {
    private static final Logger log = LoggerFactory.getLogger(LoggingSmsSender.class);
    @Override public SmsSendResult sendDetailed(String phone, String templateCode, String paramsJson, String bizType) {
        // Do not log input, even masked phone or reminder free text: callers can pass sensitive parameters.
        log.info("[SMS-MOCK] simulated processing only; no external SMS sent");
        return new SmsSendResult(SmsSendResult.Outcome.MOCK, templateCode, null, "MOCK_ONLY_NOT_SENT");
    }
    @Override public boolean remindersEnabled() { return true; }
}
