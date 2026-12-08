package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.net.URI;
import java.util.HashSet;
import java.util.Map;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.gas.common.exception.ServiceException;
import com.gas.gas.h5.H5TokenService;
import com.gas.gas.h5.H5User;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.IH5AuthService;
import com.gas.gas.service.IWxApiService;
import com.gas.gas.service.impl.WxApiServiceImpl;
import com.gas.web.controller.h5.H5WxController;

/** Real controller/HTTP dispatch and Mock OpenID mapping; no application context, DB or channels. */
class GasH5MockLoginTest {
    private H5WxController controller;
    private IWxApiService wx;
    private IH5AuthService auth;
    private H5TokenService tokens;
    private MockMvc mvc;

    @BeforeEach void setup() {
        controller = new H5WxController();
        wx = mock(IWxApiService.class);
        auth = mock(IH5AuthService.class);
        tokens = mock(H5TokenService.class);
        var config = mock(IGasConfigService.class);
        when(config.selectConfigValue("h5.base.url", "")).thenReturn("");
        when(wx.isMockMode()).thenReturn(true);
        ReflectionTestUtils.setField(controller, "wxApiService", wx);
        ReflectionTestUtils.setField(controller, "authService", auth);
        ReflectionTestUtils.setField(controller, "tokenService", tokens);
        ReflectionTestUtils.setField(controller, "configService", config);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private String state(String location) { return location.substring(location.indexOf("state=") + 6); }
    private MockHttpServletRequest request(String selected, String remembered) {
        var request = new MockHttpServletRequest();
        if (selected != null) request.setParameter("mockUser", selected);
        if (remembered != null) request.setCookies(new Cookie("gas_mock_user", remembered));
        return request;
    }

    @Test void capabilitiesAreAnonymousModeSpecificAndNeverContainPrivileges() throws Exception {
        mvc.perform(get("/api/h5/wx/login-options"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.data.mockMode").value(true))
            .andExpect(jsonPath("$.data.users.length()").value(4))
            .andExpect(jsonPath("$.data.users[0].code").value("test-user-1"))
            .andExpect(jsonPath("$.data.users[0].role").doesNotExist())
            .andExpect(jsonPath("$.data.selectedUser").value("MOCK"));
        when(wx.isMockMode()).thenReturn(false);
        mvc.perform(get("/api/h5/wx/login-options").cookie(new Cookie("gas_mock_user", "test-user-2")))
            .andExpect(jsonPath("$.data.mockMode").value(false))
            .andExpect(jsonPath("$.data.users.length()").value(0))
            .andExpect(jsonPath("$.data.selectedUser").doesNotExist());
        verifyNoInteractions(auth, tokens);
    }

    @Test void threeUsersAndOriginalAccountHaveDistinctStableOpenidsAndOneTimeExchanges() throws Exception {
        var actualWx = new WxApiServiceImpl();
        ReflectionTestUtils.setField(actualWx, "mockMode", true);
        var openids = new HashSet<String>();
        var loginCodes = new HashSet<String>();
        for (String code : new String[] { "test-user-1", "test-user-2", "test-user-3", "MOCK" }) {
            String openid = actualWx.getOpenidByCode(code);
            assertTrue(openids.add(openid));
            assertEquals("MOCK-" + code, openid);
            assertEquals(openid, actualWx.getOpenidByCode(code));
            var user = H5User.member(openid, (long) openids.size(), false);
            when(auth.loginByCode(code)).thenReturn(user);
            when(tokens.issue(user)).thenReturn("token-" + code);
            var authorized = mvc.perform(get("/api/h5/wx/authorize").param("redirect", "/index")
                .param("mockUser", code)).andExpect(status().is3xxRedirection())
                .andExpect(cookie().value("gas_mock_user", code))
                .andExpect(cookie().httpOnly("gas_mock_user", true))
                .andExpect(cookie().path("gas_mock_user", "/api/h5/wx"))
                .andReturn().getResponse();
            String callback = authorized.getRedirectedUrl();
            assertTrue(callback.startsWith("/api/h5/wx/callback?code=" + code + "&state="));
            String landing = mvc.perform(get(URI.create(callback))).andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
            assertTrue(landing.matches("/index\\?h5_code=[0-9a-f]{32}"));
            String loginCode = landing.substring(landing.indexOf('=') + 1);
            assertTrue(loginCodes.add(loginCode));
            mvc.perform(post("/api/h5/wx/exchange").param("code", loginCode))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data").value("token-" + code));
            mvc.perform(post("/api/h5/wx/exchange").param("code", loginCode))
                .andExpect(jsonPath("$.code").value(500));
            mvc.perform(get(URI.create(callback))).andExpect(redirectedUrl("/index?oauth_error=invalid_state"));
            verify(auth, times(1)).loginByCode(code);
        }
    }

    @Test void rememberedBrowserSelectionSurvivesReauthorizationAndExplicitSwitchWins() throws Exception {
        for (String code : new String[] { "test-user-1", "test-user-2", "test-user-3" }) {
            var cookie = new Cookie("gas_mock_user", code);
            mvc.perform(get("/api/h5/wx/login-options").cookie(cookie))
                .andExpect(jsonPath("$.data.selectedUser").value(code));
            String location = mvc.perform(get("/api/h5/wx/authorize").param("redirect", "/orders")
                .cookie(cookie)).andReturn().getResponse().getRedirectedUrl();
            assertTrue(location.startsWith("/api/h5/wx/callback?code=" + code + "&state="));
        }
        var response = new MockHttpServletResponse();
        String switched = controller.authorize("/index", request("test-user-3", "test-user-1"), response);
        assertTrue(switched.contains("code=test-user-3&"));
        assertEquals("test-user-3", response.getCookie("gas_mock_user").getValue());
        assertEquals("Lax", response.getCookie("gas_mock_user").getAttribute("SameSite"));
    }

    @Test void invalidSelectionFailsAndInvalidCookieFallsBackWithoutAuthenticating() {
        for (String selected : new String[] { "", "admin", "test-user-4", "test-user-1&role=STAFF", "x".repeat(1000) }) {
            assertThrows(ServiceException.class, () -> controller.authorize("/index",
                request(selected, null), new MockHttpServletResponse()));
        }
        assertTrue(controller.authorize("/index", request(null, "tampered"), new MockHttpServletResponse())
            .contains("code=MOCK&state="));
        verifyNoInteractions(auth, tokens);
    }

    @Test void realModeRejectsEveryExplicitMockSelectionAndIgnoresRememberedCookie() {
        when(wx.isMockMode()).thenReturn(false);
        for (String code : new String[] { "test-user-1", "test-user-2", "test-user-3", "MOCK", "" }) {
            assertThrows(ServiceException.class, () -> controller.authorize("/index",
                request(code, null), new MockHttpServletResponse()));
        }
        when(wx.buildAuthorizeUrl(anyString(), anyString())).thenReturn("https://example.invalid/oauth");
        var response = new MockHttpServletResponse();
        assertEquals("redirect:https://example.invalid/oauth",
            controller.authorize("/index", request(null, "test-user-2"), response));
        assertNull(response.getCookie("gas_mock_user"));
        verifyNoInteractions(auth, tokens);
    }

    @Test void selectedIdentityIsBoundToSingleUseStateAndModeChangeFailsClosed() {
        String location = controller.authorize("/index", request("test-user-1", null), new MockHttpServletResponse());
        String state = state(location);
        assertEquals("redirect:/index?oauth_error=invalid_state", controller.callback("test-user-2", state));
        assertEquals("redirect:/index?oauth_error=invalid_state", controller.callback("test-user-1", state));
        location = controller.authorize("/index", request("test-user-1", null), new MockHttpServletResponse());
        when(wx.isMockMode()).thenReturn(false);
        assertEquals("redirect:/index?oauth_error=invalid_state", controller.callback("test-user-1", state(location)));
        assertEquals("redirect:/index?oauth_error=invalid_state", controller.callback("test-user-1", null));
        verifyNoInteractions(auth, tokens);
    }

    @Test void legacyDefaultAndScriptPersonaRemainCompatibleAndRedirectCannotEscape() {
        String location = controller.authorize("https://evil.invalid", request(null, null), new MockHttpServletResponse());
        assertTrue(location.contains("code=MOCK&state="));
        var user = H5User.member("MOCK-owned-legacy-persona", 9L, false);
        when(auth.loginByCode("owned-legacy-persona")).thenReturn(user);
        when(tokens.issue(user)).thenReturn("legacy-token");
        assertTrue(controller.callback("owned-legacy-persona", state(location)).startsWith("redirect:/index?h5_code="));
    }

    @Test void expiredStateAndExchangeRemainRejected() throws Exception {
        Class<?> valueClass = Class.forName(H5WxController.class.getName() + "$ExpiringValue");
        var ctor = valueClass.getDeclaredConstructor(String.class, long.class);
        ctor.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> states = (Map<String, Object>) ReflectionTestUtils.getField(controller, "oauthStates");
        @SuppressWarnings("unchecked")
        Map<String, Object> codes = (Map<String, Object>) ReflectionTestUtils.getField(controller, "loginCodes");
        states.put("expired", ctor.newInstance("/index", -1000L));
        codes.put("expired", ctor.newInstance("token", -1000L));
        assertEquals("redirect:/index?oauth_error=invalid_state", controller.callback("test-user-1", "expired"));
        assertEquals(500, controller.exchange("expired").get("code"));
        verifyNoInteractions(auth, tokens);
    }

    @Test void productionProfileStillCannotEnableMockMode() {
        var actualWx = new WxApiServiceImpl();
        ReflectionTestUtils.setField(actualWx, "mockMode", true);
        ReflectionTestUtils.setField(actualWx, "activeProfiles", "prod");
        assertThrows(IllegalStateException.class, actualWx::guardMockMode);
    }
}
