package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import com.aliyun.dysmsapi20170525.Client;
import com.aliyun.dysmsapi20170525.models.SendSmsRequest;
import com.aliyun.dysmsapi20170525.models.SendSmsResponse;
import com.aliyun.dysmsapi20170525.models.SendSmsResponseBody;
import com.aliyun.teautil.models.RuntimeOptions;
import com.ruoyi.gas.sms.*;

/** Offline: controlled transport/SDK doubles only. No live keys, HTTP, SMS or JDBC. */
class GasM6SmsAdapterTest {
    private SmsProperties configured() {
        var p = new SmsProperties();p.setMode("ALIYUN");p.setAccessKeyId("owned-only-id");p.setAccessKeySecret("owned-only-secret");p.setSignName("自有测试签名");p.setVerifyTemplateCode("SMS_OWNED");return p;
    }
    private SmsSendResult send(AliyunVerificationSmsSender.Transport t) { return new AliyunVerificationSmsSender(configured(), t).sendDetailed("13900000001","H5_BIND_PHONE","{\"code\":\"654321\"}","VERIFY_CODE"); }
    @Test void defaultRealEnvironmentIsDisabledNotMock() {
        var sender=new SmsSenderConfiguration().smsSender(new SmsProperties(),new MockEnvironment());
        assertEquals(SmsSendResult.Outcome.DISABLED,sender.sendDetailed("13900000001","H5_BIND_PHONE","{}","VERIFY_CODE").outcome());assertFalse(sender.remindersEnabled());
    }
    @Test void automaticMockRequiresH5MockAndReportsNoExternalSend() {
        var sender=new SmsSenderConfiguration().smsSender(new SmsProperties(),new MockEnvironment().withProperty("gas.h5.mock-mode","true"));
        var result=sender.sendDetailed("13900000001","H5_BIND_PHONE","{\"code\":\"123456\"}","VERIFY_CODE");
        assertEquals(SmsSendResult.Outcome.MOCK,result.outcome());assertEquals("MOCK",result.auditStatus());assertTrue(sender.remindersEnabled());assertFalse(result.toString().contains("123456"));
    }
    @Test void realSmsAndMockH5CannotMix() {
        assertThrows(IllegalStateException.class,()->new SmsSenderConfiguration().smsSender(configured(),new MockEnvironment().withProperty("gas.h5.mock-mode","true")));
        var p=new SmsProperties();p.setMode("MOCK");assertThrows(IllegalStateException.class,()->new SmsSenderConfiguration().smsSender(p,new MockEnvironment()));
    }
    @Test void productionProfileCannotMockEvenWhenSmsDisabled() {
        var env=new MockEnvironment().withProperty("gas.h5.mock-mode","true");env.setActiveProfiles("ops","production");var p=new SmsProperties();p.setMode("DISABLED");
        assertThrows(IllegalStateException.class,()->new SmsSenderConfiguration().smsSender(p,env));
    }
    @Test void badModeAndMissingParametersNeverFallBackOrDiscloseValues() {
        var p=configured();p.setMode("do-not-disclose-this");var e=assertThrows(IllegalStateException.class,()->new SmsSenderConfiguration().smsSender(p,new MockEnvironment()));assertFalse(e.getMessage().contains("do-not-disclose"));
        p.setMode("ALIYUN");p.setAccessKeySecret("<SECRET_NOT_FILLED>");e=assertThrows(IllegalStateException.class,()->new SmsSenderConfiguration().smsSender(p,new MockEnvironment()));assertFalse(e.getMessage().contains("SECRET_NOT_FILLED"));assertNull(e.getCause());
    }
    @Test void approvedTemplateAndSignRequiredBeforeClientCreation() {
        var p=configured();p.setVerifyTemplateCode("H5_BIND_PHONE");assertThrows(IllegalStateException.class,p::validateAliyun);
        p=configured();p.setSignName("");assertThrows(IllegalStateException.class,p::validateAliyun);
        p=configured();p.setAccessKeyId("");assertThrows(IllegalStateException.class,p::validateAliyun);
    }
    @Test void springWiresExactlyOneSenderAndBindsExternalSettings() {
        new ApplicationContextRunner().withUserConfiguration(SmsSenderConfiguration.class).withPropertyValues("gas.h5.mock-mode=true")
            .run(c->{assertNull(c.getStartupFailure());assertEquals(1,c.getBeansOfType(ISmsSender.class).size());assertInstanceOf(LoggingSmsSender.class,c.getBean(ISmsSender.class));});
        new ApplicationContextRunner().withUserConfiguration(SmsSenderConfiguration.class).withPropertyValues("gas.h5.mock-mode=false","gas.sms.mode=ALIYUN","gas.sms.access-key-id=owned-only-id","gas.sms.access-key-secret=owned-only-secret","gas.sms.sign-name=owned-sign","gas.sms.verify-template-code=SMS_OWNED")
            .run(c->{assertNull(c.getStartupFailure());assertEquals(1,c.getBeansOfType(ISmsSender.class).size());assertInstanceOf(AliyunVerificationSmsSender.class,c.getBean(ISmsSender.class));assertFalse(c.getBean(ISmsSender.class).remindersEnabled());});
    }
    @Test void acceptedRequestUsesRealCodeAndApprovedTemplateOnly() {
        var calls=new AtomicInteger();var result=send((phone,sign,template,params)->{calls.incrementAndGet();assertEquals("13900000001",phone);assertEquals("自有测试签名",sign);assertEquals("SMS_OWNED",template);assertEquals("{\"code\":\"654321\"}",params);return new AliyunVerificationSmsSender.Reply("OK","owned_receipt");});
        assertEquals(1,calls.get());assertEquals(SmsSendResult.Outcome.ACCEPTED,result.outcome());assertEquals("SUCCESS",result.auditStatus());assertEquals("owned_receipt",result.providerBizId());assertFalse(result.toString().contains("654321"));
    }
    @Test void invalidPhoneMaskedCodeExtraOrNonStringParametersNeverSend() {
        var calls=new AtomicInteger();var adapter=new AliyunVerificationSmsSender(configured(),(a,b,c,d)->{calls.incrementAndGet();return null;});
        for(String params:List.of("{}","{\"code\":\"******\"}","{\"code\":123456}","{\"code\":\"123456\",\"other\":\"x\"}","null","not-json"))assertEquals(SmsSendResult.Outcome.REJECTED,adapter.sendDetailed("13900000001","H5_BIND_PHONE",params,"VERIFY_CODE").outcome());
        assertEquals(SmsSendResult.Outcome.REJECTED,adapter.sendDetailed("13900000001,13900000002","H5_BIND_PHONE","{\"code\":\"123456\"}","VERIFY_CODE").outcome());assertEquals(0,calls.get());
    }
    @Test void nonVerificationAndFreeTextRemindersAreDisabled() {
        var adapter=new AliyunVerificationSmsSender(configured(),(a,b,c,d)->{fail("reminder must not use verification channel");return null;});
        assertEquals(SmsSendResult.Outcome.DISABLED,adapter.sendDetailed("13900000001","STOCK_ALERT","free text","STOCK_ALERT").outcome());assertFalse(adapter.remindersEnabled());assertFalse(adapter.send("13900000001","STOCK_ALERT","free text","STOCK_ALERT"));
    }
    @Test void providerRejectionIsNotAcceptanceAndDoesNotExposePayload() {
        var result=send((a,b,c,d)->new AliyunVerificationSmsSender.Reply("sensitive-provider-message",null));assertEquals(SmsSendResult.Outcome.REJECTED,result.outcome());assertEquals("PROVIDER_REJECTED",result.reason());assertFalse(result.toString().contains("sensitive"));
    }
    @Test void okWithoutValidReceiptAndMissingResponsesRemainUnknown() {
        for(var reply:List.of(new AliyunVerificationSmsSender.Reply("OK",null),new AliyunVerificationSmsSender.Reply("OK","bad\nreceipt"),new AliyunVerificationSmsSender.Reply(null,"owned")))assertEquals(SmsSendResult.Outcome.UNKNOWN,send((a,b,c,d)->reply).outcome());
        assertEquals(SmsSendResult.Outcome.UNKNOWN,send((a,b,c,d)->null).outcome());
    }
    @Test void timeoutAfterPossibleAcceptanceIsUnknownAndNeverRetriedOrLogged() {
        var count=new AtomicInteger();var result=send((a,b,c,d)->{count.incrementAndGet();throw new java.net.SocketTimeoutException("SECRET 654321 13900000001");});
        assertEquals(1,count.get());assertEquals(SmsSendResult.Outcome.UNKNOWN,result.outcome());assertFalse(result.toString().contains("SECRET"));assertFalse(result.toString().contains("654321"));assertFalse(result.successful());
    }
    @Test void sdkUsesBoundedTimeoutsNoAutomaticRetriesAndVerifiedTls() throws Exception {
        var client=mock(Client.class);when(client.sendSmsWithOptions(any(),any())).thenReturn(new SendSmsResponse().setStatusCode(200).setBody(new SendSmsResponseBody().setCode("OK").setBizId("owned_receipt")));
        var result=send(new AliyunSmsTransport(client));assertEquals(SmsSendResult.Outcome.ACCEPTED,result.outcome());
        var req=ArgumentCaptor.forClass(SendSmsRequest.class);var options=ArgumentCaptor.forClass(RuntimeOptions.class);verify(client,times(1)).sendSmsWithOptions(req.capture(),options.capture());
        assertEquals("SMS_OWNED",req.getValue().getTemplateCode());assertEquals("{\"code\":\"654321\"}",req.getValue().getTemplateParam());assertEquals(false,options.getValue().getAutoretry());assertEquals(1,options.getValue().getMaxAttempts());assertEquals(3000,options.getValue().getConnectTimeout());assertEquals(5000,options.getValue().getReadTimeout());assertEquals(false,options.getValue().getIgnoreSSL());
    }
    @Test void providerReceiptMayContainCaret() {
        var result=send((a,b,c,d)->new AliyunVerificationSmsSender.Reply("OK","386715418801811068^0"));
        assertEquals(SmsSendResult.Outcome.ACCEPTED,result.outcome());assertEquals("386715418801811068^0",result.providerBizId());
    }
    @Test void templateCannotOverflowAuditColumn() {
        var p=configured();p.setVerifyTemplateCode("SMS_"+"1".repeat(29));assertThrows(IllegalStateException.class,p::validateAliyun);
    }
    @Test void sdkHttpStatusCannotBeIgnoredForOkBody() throws Exception {
        var client=mock(Client.class);when(client.sendSmsWithOptions(any(),any())).thenReturn(new SendSmsResponse().setStatusCode(503).setBody(new SendSmsResponseBody().setCode("OK").setBizId("owned_receipt")));
        assertEquals(SmsSendResult.Outcome.UNKNOWN,send(new AliyunSmsTransport(client)).outcome());
    }
}
