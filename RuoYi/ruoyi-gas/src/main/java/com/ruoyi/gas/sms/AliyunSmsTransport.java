package com.ruoyi.gas.sms;

import com.aliyun.dysmsapi20170525.Client;
import com.aliyun.dysmsapi20170525.models.SendSmsRequest;
import com.aliyun.teaopenapi.models.Config;
import com.aliyun.teautil.models.RuntimeOptions;

/** Official SDK, fixed HTTPS endpoint, bounded timeouts, no automatic retry or TLS bypass. */
public final class AliyunSmsTransport implements AliyunVerificationSmsSender.Transport {
    private final Client client;
    public AliyunSmsTransport(Client client) { this.client = client; }
    public static AliyunSmsTransport create(SmsProperties p) {
        p.validateAliyun();
        try {
            var config = new Config().setAccessKeyId(p.getAccessKeyId()).setAccessKeySecret(p.getAccessKeySecret())
                    .setEndpoint("dysmsapi.aliyuncs.com").setRegionId("cn-hangzhou").setProtocol("https");
            if (p.getSecurityToken() != null && !p.getSecurityToken().isEmpty()) config.setSecurityToken(p.getSecurityToken());
            return new AliyunSmsTransport(new Client(config));
        } catch (Exception ignored) { throw new IllegalStateException("Unable to initialize SMS client; configuration values omitted"); }
    }
    @Override public AliyunVerificationSmsSender.Reply send(String phone, String sign, String template, String parameters) throws Exception {
        var request = new SendSmsRequest().setPhoneNumbers(phone).setSignName(sign).setTemplateCode(template).setTemplateParam(parameters);
        var options = new RuntimeOptions().setAutoretry(false).setMaxAttempts(1).setConnectTimeout(3000).setReadTimeout(5000).setIgnoreSSL(false);
        var response = client.sendSmsWithOptions(request, options);
        if (response == null || response.getBody() == null || response.getStatusCode() == null || response.getStatusCode() != 200) return null;
        return new AliyunVerificationSmsSender.Reply(response.getBody().getCode(), response.getBody().getBizId());
    }
}
