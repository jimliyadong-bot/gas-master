package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.security.SecureRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.exception.ServiceException;
import com.gas.gas.mapper.GasSmsLogMapper;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.impl.H5SmsServiceImpl;
import com.gas.gas.sms.ISmsSender;
import com.gas.gas.sms.SmsSendResult;

/** Offline tests: no Spring application, JDBC or real SMS. */
class GasH5VerificationCodeTest {
    private H5SmsServiceImpl service;
    private ISmsSender sender;
    @BeforeEach void setup() {
        service=new H5SmsServiceImpl();sender=mock(ISmsSender.class);
        var mapper=mock(GasSmsLogMapper.class);var config=mock(IGasConfigService.class);
        when(config.selectConfigValue(anyString(),anyString())).thenAnswer(inv->inv.getArgument(1));
        when(mapper.insertSmsLog(any())).thenReturn(1);
        ReflectionTestUtils.setField(service,"smsLogMapper",mapper);
        ReflectionTestUtils.setField(service,"configService",config);
        ReflectionTestUtils.setField(service,"smsSender",sender);
    }
    @Test void usesDeliveredRandomCodeOnce() {
        SecureRandom random=mock(SecureRandom.class);when(random.nextInt(1000000)).thenReturn(654321);
        ReflectionTestUtils.setField(service,"random",random);
        when(sender.sendDetailed(anyString(),anyString(),anyString(),anyString())).thenReturn(new SmsSendResult(SmsSendResult.Outcome.ACCEPTED,"SMS_OWNED","owned_receipt",null));
        service.sendCode("13900000002","127.0.0.1");
        assertThrows(ServiceException.class,()->service.verifyCode("13900000002","123456"));
        service.verifyCode("13900000002","654321");
        assertThrows(ServiceException.class,()->service.verifyCode("13900000002","654321"));
        verify(random).nextInt(1000000);
    }
    @Test void failedSendDoesNotActivateFixedCode() {
        when(sender.sendDetailed(anyString(),anyString(),anyString(),anyString())).thenReturn(new SmsSendResult(SmsSendResult.Outcome.REJECTED,"H5_BIND_PHONE",null,"PROVIDER_REJECTED"));
        assertThrows(ServiceException.class,()->service.sendCode("13900000003","127.0.0.1"));
        assertThrows(ServiceException.class,()->service.verifyCode("13900000003","123456"));
    }
}
