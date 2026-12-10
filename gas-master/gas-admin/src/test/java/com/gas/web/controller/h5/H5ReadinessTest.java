package com.gas.web.controller.h5;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import com.gas.gas.h5.H5TokenService;
import com.gas.gas.identity.H5IdentityGate;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.IWxApiService;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.sms.SmsProperties;

class H5ReadinessTest {
    private final H5IdentityGate identity = mock(H5IdentityGate.class);
    private final InventoryAccountingGate accounting = mock(InventoryAccountingGate.class);
    private final H5TokenService tokens = mock(H5TokenService.class);
    private final IWxApiService wx = mock(IWxApiService.class);
    private final IGasConfigService config = mock(IGasConfigService.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SmsProperties sms = new SmsProperties();
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    private H5ReadinessController probe() {
        request.setRemoteAddr("127.0.0.1");
        request.setLocalAddr("127.0.0.1");
        when(config.selectConfigValue("h5.base.url", "")).thenReturn("https://station.example/");
        when(redis.execute(org.mockito.ArgumentMatchers.<RedisCallback<String>>any())).thenReturn("PONG");
        when(jdbc.queryForObject(anyString(), eq(String.class))).thenReturn("actor_id,operation,request_id");
        when(jdbc.queryForObject("select database()", String.class)).thenReturn("gas-prod");
        sms.setMode("ALIYUN");
        return new H5ReadinessController(identity, accounting, tokens, wx, config, redis, jdbc, sms,
                URI.create("https://station.example/api/h5/wx/callback"), true);
    }

    @Test void readyRequiresBusinessGatesStorageAndSignupConfiguration() {
        var probe = probe();
        assertEquals(204, probe.ready(request).getStatusCode().value());
        verify(identity).active();
        verify(accounting).requireActive();
        verify(tokens).validateConfiguration();
        verify(wx).validateConfiguration();
        sms.setMode("DISABLED");
        assertEquals(503, probe.ready(request).getStatusCode().value());
    }

    @Test void missingSchemaOrRedisFailsWithoutLeakingDetails() {
        var probe = probe();
        when(jdbc.queryForObject(anyString(), eq(String.class))).thenReturn(null);
        assertEquals(503, probe.ready(request).getStatusCode().value());
        when(redis.execute(org.mockito.ArgumentMatchers.<RedisCallback<String>>any())).thenThrow(new IllegalStateException("private test detail"));
        var response = probe.ready(request);
        assertEquals(503, response.getStatusCode().value());
        assertNull(response.getBody());
    }

    @Test void productionCannotStartOnKnownDevelopmentOrRehearsalCatalogs() {
        var probe = probe();
        for (String reserved : java.util.List.of("gas_dev", "GAS_REHEARSAL", "")) {
            when(jdbc.queryForObject("select database()", String.class)).thenReturn(reserved);
            assertThrows(IllegalStateException.class, probe::validateBusinessCatalog);
            assertEquals(503, probe.ready(request).getStatusCode().value());
        }
        verifyNoInteractions(identity);
    }

    @Test void wrongOriginAndRemoteCallerAreDenied() {
        var probe = probe();
        when(config.selectConfigValue("h5.base.url", "")).thenReturn("https://other.example/");
        assertEquals(503, probe.ready(request).getStatusCode().value());
        request.setRemoteAddr("192.0.2.2");
        assertEquals(404, probe.ready(request).getStatusCode().value());
    }
}
