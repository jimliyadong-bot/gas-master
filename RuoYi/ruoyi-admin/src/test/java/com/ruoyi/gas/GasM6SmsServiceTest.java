package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.security.SecureRandom;
import java.util.Date;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.GasSmsLog;
import com.ruoyi.gas.domain.GasRemind;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.service.IGasConfigService;
import com.ruoyi.gas.service.impl.H5SmsServiceImpl;
import com.ruoyi.gas.service.impl.GasRemindServiceImpl;
import com.ruoyi.gas.sms.*;

/** Pure service tests; no database, no real SMS, no global reminder scan. */
class GasM6SmsServiceTest {
    private H5SmsServiceImpl service;
    private ISmsSender sender;
    private GasSmsLogMapper logs;
    private IGasConfigService config;
    private SecureRandom random;
    private static final String PHONE="13900000001",IP="127.0.0.1";
    @BeforeEach void setup() {
        service=new H5SmsServiceImpl();sender=mock(ISmsSender.class);logs=mock(GasSmsLogMapper.class);config=mock(IGasConfigService.class);random=mock(SecureRandom.class);
        when(config.selectConfigValue(anyString(),anyString())).thenAnswer(i->i.getArgument(1));when(logs.insertSmsLog(any())).thenReturn(1);when(random.nextInt(1000000)).thenReturn(654321);
        when(sender.sendDetailed(anyString(),anyString(),anyString(),anyString())).thenReturn(new SmsSendResult(SmsSendResult.Outcome.ACCEPTED,"SMS_OWNED","owned_receipt",null));
        ReflectionTestUtils.setField(service,"smsSender",sender);ReflectionTestUtils.setField(service,"smsLogMapper",logs);ReflectionTestUtils.setField(service,"configService",config);ReflectionTestUtils.setField(service,"random",random);
    }
    private GasSmsLog audit() { var capture=ArgumentCaptor.forClass(GasSmsLog.class);verify(logs).insertSmsLog(capture.capture());return capture.getValue(); }
    @Test void onlyTransportGetsRealCodeAndAuditRetainsMaskedAcceptanceReceipt() {
        service.sendCode(PHONE,IP);verify(sender).sendDetailed(PHONE,"H5_BIND_PHONE","{\"code\":\"654321\"}","VERIFY_CODE");
        var log=audit();assertEquals("{\"code\":\"******\"}",log.getParams());assertEquals("SMS_OWNED",log.getTemplateCode());assertEquals("owned_receipt",log.getProviderBizId());assertEquals("SUCCESS",log.getStatus());assertNull(log.getErrorMsg());
        service.verifyCode(PHONE,"654321");assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"654321"));
    }
    @Test void mockIsAuditedAsMockNotRealAcceptance() {
        ReflectionTestUtils.setField(service,"mockMode",true);ReflectionTestUtils.setField(service,"smsSender",new LoggingSmsSender());service.sendCode(PHONE,IP);
        assertEquals("MOCK",audit().getStatus());service.verifyCode(PHONE,"123456");verifyNoInteractions(random);
    }
    @Test void mismatchedMockResultCannotActivateInRealMode() {
        when(sender.sendDetailed(anyString(),anyString(),anyString(),anyString())).thenReturn(new SmsSendResult(SmsSendResult.Outcome.MOCK,"H5_BIND_PHONE",null,"MOCK_ONLY_NOT_SENT"));
        assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));assertEquals("MODE_MISMATCH",audit().getErrorMsg());assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"654321"));
    }
    @Test void mismatchedRealResultCannotActivateFixedMockCode() {
        ReflectionTestUtils.setField(service,"mockMode",true);assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));assertEquals("MODE_MISMATCH",audit().getErrorMsg());assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"123456"));
    }
    @Test void exceptionResultIsUnknownNotFinalFailureAndHasNoSecretDetail() {
        when(sender.sendDetailed(anyString(),anyString(),anyString(),anyString())).thenThrow(new RuntimeException("credential=SECRET code=654321"));
        var e=assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));assertTrue(e.getMessage().contains("未确认"));assertFalse(e.getMessage().contains("SECRET"));assertNull(e.getCause());
        var log=audit();assertEquals("UNKNOWN",log.getStatus());assertEquals("RESULT_UNCONFIRMED",log.getErrorMsg());assertEquals("{\"code\":\"******\"}",log.getParams());assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"654321"));verify(sender,times(1)).sendDetailed(anyString(),anyString(),anyString(),anyString());
    }
    @Test void disabledChannelIsAuditedWithoutActivatingCode() {
        when(sender.sendDetailed(anyString(),anyString(),anyString(),anyString())).thenReturn(SmsSendResult.unavailable("H5_BIND_PHONE"));assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));assertEquals("DISABLED",audit().getStatus());assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"654321"));
    }
    @Test void providerRejectionKeepsFailureAuditAndNoCode() {
        when(sender.sendDetailed(anyString(),anyString(),anyString(),anyString())).thenReturn(new SmsSendResult(SmsSendResult.Outcome.REJECTED,"SMS_OWNED",null,"PROVIDER_REJECTED"));assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));assertEquals("FAILED",audit().getStatus());assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"654321"));
    }
    @Test void auditZeroRowsOrFailureDoesNotActivateOrResend() {
        when(logs.insertSmsLog(any())).thenReturn(0);assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"654321"));verify(sender,times(1)).sendDetailed(anyString(),anyString(),anyString(),anyString());
    }
    @Test void phoneIntervalStillStopsBeforeTransport() {
        when(logs.selectLastSendTime(PHONE,"VERIFY_CODE")).thenReturn(new Date());assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));verifyNoInteractions(sender);verify(logs,never()).insertSmsLog(any());
    }
    @Test void phoneAndIpDailyLimitsStillStopBeforeTransport() {
        when(logs.countTodayByPhone(PHONE,"VERIFY_CODE")).thenReturn(10);assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));
        when(logs.countTodayByPhone(PHONE,"VERIFY_CODE")).thenReturn(0);when(logs.countTodayByIp(IP,"VERIFY_CODE")).thenReturn(30);assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));verifyNoInteractions(sender);
    }
    @Test void invalidPhoneNeverReachesTransport() {
        assertThrows(ServiceException.class,()->service.sendCode("13900000001,13900000002",IP));verifyNoInteractions(sender);
    }
    @Test void fiveWrongAttemptsInvalidateCode() {
        service.sendCode(PHONE,IP);for(int i=0;i<5;i++)assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"000000"));assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"654321"));
    }
    @Test void expirationStillInvalidatesCode() {
        service.sendCode(PHONE,IP);var cache=(Map<?,?>)ReflectionTestUtils.getField(service,"codeCache");ReflectionTestUtils.setField(cache.get(PHONE),"expireAt",System.currentTimeMillis()-1000);assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"654321"));
    }
    @Test void unknownResendDoesNotReplacePreviousStillValidCode() {
        service.sendCode(PHONE,IP);when(random.nextInt(1000000)).thenReturn(777777);when(sender.sendDetailed(anyString(),anyString(),anyString(),anyString())).thenReturn(SmsSendResult.unknown("SMS_OWNED"));
        assertThrows(ServiceException.class,()->service.sendCode(PHONE,IP));assertThrows(ServiceException.class,()->service.verifyCode(PHONE,"777777"));service.verifyCode(PHONE,"654321");
    }
    @Test void disabledRealRemindersDoNotMarkPendingAsSentOrLoadRecipients() {
        var service=new GasRemindServiceImpl();var reminders=mock(GasRemindMapper.class);var buyers=mock(GasBuyerMapper.class);
        ReflectionTestUtils.setField(service,"smsSender",sender);ReflectionTestUtils.setField(service,"remindMapper",reminders);ReflectionTestUtils.setField(service,"buyerMapper",buyers);
        ReflectionTestUtils.invokeMethod(service,"sendSingle",new GasRemind());verifyNoInteractions(reminders,buyers);verify(sender,never()).send(any(),any(),any(),any());
    }
    @Test void mockLoggerNeverPrintsCodePhoneOrRawTemplateText() {
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(LoggingSmsSender.class);var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();appender.start();logger.addAppender(appender);
        try { new LoggingSmsSender().sendDetailed(PHONE,"H5_BIND_PHONE","SECRET 654321","VERIFY_CODE");assertFalse(appender.list.isEmpty());for(var entry:appender.list){assertFalse(entry.getFormattedMessage().contains(PHONE));assertFalse(entry.getFormattedMessage().contains("SECRET"));assertFalse(entry.getFormattedMessage().contains("654321"));} }
        finally { logger.detachAppender(appender);appender.stop(); }
    }
}
