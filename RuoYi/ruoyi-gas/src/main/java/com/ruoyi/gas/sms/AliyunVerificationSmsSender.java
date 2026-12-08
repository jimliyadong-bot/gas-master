package com.ruoyi.gas.sms;

import com.alibaba.fastjson2.JSONObject;

/** Single-recipient verification SMS only. No implicit retry or free-text reminder template substitution. */
public final class AliyunVerificationSmsSender implements ISmsSender {
    public record Reply(String code, String bizId) {}
    @FunctionalInterface public interface Transport {
        Reply send(String phone, String sign, String template, String parameters) throws Exception;
    }
    private final String sign;
    private final String template;
    private final Transport transport;
    public AliyunVerificationSmsSender(SmsProperties properties, Transport transport) {
        properties.validateAliyun();
        this.sign = properties.getSignName(); this.template = properties.getVerifyTemplateCode(); this.transport = transport;
    }
    @Override public SmsSendResult sendDetailed(String phone, String alias, String parameters, String bizType) {
        if (!"VERIFY_CODE".equals(bizType) || !"H5_BIND_PHONE".equals(alias))
            return SmsSendResult.unavailable(template);
        // Rebuild canonical JSON from a single six-digit code; never pass arbitrary caller JSON to a provider.
        String code;
        try {
            JSONObject values = JSONObject.parseObject(parameters);
            Object raw = values == null ? null : values.get("code");
            if (phone == null || !phone.matches("1[3-9][0-9]{9}") || values == null || values.size() != 1
                    || !(raw instanceof String) || !((String) raw).matches("[0-9]{6}")) return rejected("INVALID_REQUEST");
            code = (String) raw;
        } catch (Exception ignored) { return rejected("INVALID_REQUEST"); }
        try {
            Reply reply = transport.send(phone, sign, template, "{\"code\":\"" + code + "\"}");
            if (reply == null || reply.code() == null || reply.code().isBlank()) return SmsSendResult.unknown(template);
            if (!"OK".equals(reply.code())) return rejected("PROVIDER_REJECTED");
            if (reply.bizId() == null || !reply.bizId().matches("[A-Za-z0-9_^.-]{1,64}")) return SmsSendResult.unknown(template);
            return new SmsSendResult(SmsSendResult.Outcome.ACCEPTED, template, reply.bizId(), null);
        } catch (Exception ignored) {
            // SDK exceptions can contain signed requests, keys, phone and code. No message/cause/body escapes.
            return SmsSendResult.unknown(template);
        }
    }
    private SmsSendResult rejected(String reason) { return new SmsSendResult(SmsSendResult.Outcome.REJECTED, template, null, reason); }
}
