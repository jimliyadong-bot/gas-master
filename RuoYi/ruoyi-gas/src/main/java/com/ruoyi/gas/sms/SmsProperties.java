package com.ruoyi.gas.sms;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** External settings. No generated toString, secret logging, DB fallback, or usable demo credentials. */
@ConfigurationProperties(prefix = "gas.sms")
public class SmsProperties {
    private String mode = "AUTO";
    private String accessKeyId = "";
    private String accessKeySecret = "";
    private String securityToken = "";
    private String signName = "";
    private String verifyTemplateCode = "";
    public String getMode() { return mode; }
    public void setMode(String value) { mode = value; }
    public String getAccessKeyId() { return accessKeyId; }
    public void setAccessKeyId(String value) { accessKeyId = value; }
    public String getAccessKeySecret() { return accessKeySecret; }
    public void setAccessKeySecret(String value) { accessKeySecret = value; }
    public String getSecurityToken() { return securityToken; }
    public void setSecurityToken(String value) { securityToken = value; }
    public String getSignName() { return signName; }
    public void setSignName(String value) { signName = value; }
    public String getVerifyTemplateCode() { return verifyTemplateCode; }
    public void setVerifyTemplateCode(String value) { verifyTemplateCode = value; }
    public void validateAliyun() {
        require(accessKeyId, "gas.sms.access-key-id");
        require(accessKeySecret, "gas.sms.access-key-secret");
        require(signName, "gas.sms.sign-name");
        if (signName.length() > 64) throw new IllegalStateException("Invalid gas.sms.sign-name");
        if (verifyTemplateCode == null || !verifyTemplateCode.matches("SMS_[A-Za-z0-9]{1,28}"))
            throw new IllegalStateException("Configure gas.sms.verify-template-code with an approved template");
        if (securityToken != null && !securityToken.isEmpty()) require(securityToken, "gas.sms.security-token");
    }
    private static void require(String value, String key) {
        if (value == null || value.isBlank() || !value.equals(value.trim()) || value.length() > 8192
                || value.chars().anyMatch(Character::isISOControl) || value.contains("<") || value.contains("${")
                || value.startsWith("YOUR_") || value.startsWith("CHANGE_ME") || value.contains("待填"))
            throw new IllegalStateException("Configure " + key + " externally; value omitted");
    }
}
