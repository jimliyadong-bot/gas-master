package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.gas.gas.h5.H5TokenService;
import com.gas.gas.h5.H5User;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.IH5AuthService;
import com.gas.gas.service.IWxApiService;
import com.gas.gas.service.impl.WxApiServiceImpl;
import com.gas.web.controller.h5.H5WxController;

class GasH5OAuthTest {
    private static final String CALLBACK = "https://gas.example/api/h5/wx/callback";
    private H5WxController controller;
    private IWxApiService wx;
    private IH5AuthService auth;
    private H5TokenService tokens;
    private MockMvc mvc;

    @BeforeEach void setup() throws Exception {
        controller = new H5WxController();
        wx = mock(IWxApiService.class);
        auth = mock(IH5AuthService.class);
        tokens = mock(H5TokenService.class);
        var config = mock(IGasConfigService.class);
        when(config.selectConfigValue("h5.base.url", "")).thenReturn("");
        ReflectionTestUtils.setField(controller, "wxApiService", wx);
        ReflectionTestUtils.setField(controller, "callbackUrl", URI.create(CALLBACK).toURL());
        ReflectionTestUtils.setField(controller, "authService", auth);
        ReflectionTestUtils.setField(controller, "tokenService", tokens);
        ReflectionTestUtils.setField(controller, "configService", config);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test void authorizationUsesDeploymentAppIdOrExistingDatabaseSetting() {
        var service = new WxApiServiceImpl();
        var config = mock(IGasConfigService.class);
        ReflectionTestUtils.setField(service, "configService", config);
        ReflectionTestUtils.setField(service, "envAppid", "wx-external");
        String callback = "https://example.com/api/h5/wx/callback";
        assertTrue(service.buildAuthorizeUrl(callback, "state").contains("?appid=wx-external&"));
        verifyNoInteractions(config);
        ReflectionTestUtils.setField(service, "envAppid", " ");
        when(config.selectConfigValue("wx.appid", "")).thenReturn("wx-existing");
        assertTrue(service.buildAuthorizeUrl(callback, "state").contains("?appid=wx-existing&"));
    }

    @Test void authorizationRequiresProviderAndStateIsSingleUse() throws Exception {
        when(wx.buildAuthorizeUrl(anyString(), anyString())).thenAnswer(invocation ->
                "https://open.weixin.qq.com/connect/oauth2/authorize?state=" + invocation.getArgument(1));
        var start = mvc.perform(get("/api/h5/wx/authorize").secure(true).param("redirect", "/orders")
                        .header("Host", "localhost:5300").header("X-Forwarded-Host", "proxy.example"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        String location = start.getRedirectedUrl();
        assertTrue(location.startsWith("https://open.weixin.qq.com/"));
        String state = URI.create(location).getQuery().substring("state=".length());
        verify(wx).buildAuthorizeUrl(CALLBACK, state);
        var user = H5User.member("owned-openid", 9L, false);
        when(auth.loginByCode("provider-code")).thenReturn(user);
        when(tokens.issue(user)).thenReturn("owned-jwt");
        var stateCookie = start.getCookie("gas_wx_" + state);
        assertNotNull(stateCookie);
        assertTrue(stateCookie.getSecure() && stateCookie.isHttpOnly());
        assertEquals("Lax", stateCookie.getAttribute("SameSite"));
        var callback = get("/api/h5/wx/callback").secure(true).param("code","provider-code").param("state",state);
        mvc.perform(callback).andExpect(redirectedUrl("/index?oauth_error=invalid_state"));
        verifyNoInteractions(auth, tokens);
        var result = mvc.perform(callback.cookie(stateCookie)).andReturn().getResponse();
        String url = result.getRedirectedUrl();
        assertTrue(url.startsWith("/orders?h5_code="));
        String code = url.substring(url.indexOf("h5_code=") + 8);
        var exchange = post("/api/h5/wx/exchange").secure(true).param("code", code);
        mvc.perform(exchange).andExpect(jsonPath("$.code").value(500));
        var cookie = result.getCookie("gas_wx_" + code);
        assertNotNull(cookie);
        mvc.perform(exchange.cookie(cookie)).andExpect(jsonPath("$.data").value("owned-jwt"))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(exchange).andExpect(jsonPath("$.code").value(500));
        mvc.perform(callback).andExpect(redirectedUrl("/index?oauth_error=invalid_state"));
    }

    @Test void expiredStateAndExchangeRemainRejected() throws Exception {
        Class<?> valueClass = Class.forName(H5WxController.class.getName() + "$ExpiringValue");
        var ctor = valueClass.getDeclaredConstructor(String.class, String.class, long.class);
        ctor.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> states = (Map<String, Object>) ReflectionTestUtils.getField(controller, "oauthStates");
        @SuppressWarnings("unchecked")
        Map<String, Object> codes = (Map<String, Object>) ReflectionTestUtils.getField(controller, "loginCodes");
        states.put("expired", ctor.newInstance("/index", "proof", -1000L));
        codes.put("expired", ctor.newInstance("token", "proof", -1000L));
        var cookie = new jakarta.servlet.http.Cookie("gas_wx_expired", "proof");
        mvc.perform(get("/api/h5/wx/callback").param("state","expired").param("code","provider-code").cookie(cookie))
                .andExpect(redirectedUrl("/index?oauth_error=invalid_state"));
        mvc.perform(post("/api/h5/wx/exchange").param("code","expired").cookie(cookie))
                .andExpect(jsonPath("$.code").value(500));
        verifyNoInteractions(auth, tokens);
    }

}
