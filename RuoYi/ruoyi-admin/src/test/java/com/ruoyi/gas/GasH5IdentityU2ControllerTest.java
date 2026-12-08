package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.junit.jupiter.api.*;
import org.apache.shiro.session.mgt.SimpleSession;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.ruoyi.common.constant.ShiroConstants;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.identity.*;
import com.ruoyi.web.controller.gas.GasH5UserController;
import com.fasterxml.jackson.databind.ObjectMapper;
import static com.ruoyi.gas.identity.H5Identity.*;

/** Real MVC argument binding/JSON and explicit CSRF guard; not a Shiro-filter integration claim. */
class GasH5IdentityU2ControllerTest {
    H5IdentityAdminService service=mock(H5IdentityAdminService.class);
    Subject subject=mock(Subject.class);SimpleSession session=new SimpleSession();MockMvc mvc;
    String body="{\"memberId\":\"71\",\"expectedVersion\":\"2\",\"action\":\"DISABLE\",\"stationId\":null,\"role\":null,\"reason\":\"测试\",\"requestId\":\"u2-request-00000001\"}";
    @BeforeEach void setup(){
        ThreadContext.bind(subject);when(subject.isAuthenticated()).thenReturn(true);when(subject.getSession(false)).thenReturn(session);
        session.setAttribute(ShiroConstants.CSRF_TOKEN,"u2-csrf-fixture");mvc=MockMvcBuilders.standaloneSetup(new GasH5UserController(service)).build();
    }
    @AfterEach void clear(){ThreadContext.unbindSubject();}
    @Test void missingCsrfDoesNotReachMutation(){
        assertThrows(Exception.class,()->mvc.perform(post("/gas/h5User/change").contentType("application/json").header("X-H5-Admin-Id","1").content(body)));
        verifyNoInteractions(service);
    }
    @Test void crossSiteRejectedEvenWithCsrf(){
        assertThrows(Exception.class,()->mvc.perform(post("/gas/h5User/change").contentType("application/json").header("X-H5-Admin-Id","1").header("X-CSRF-Token","u2-csrf-fixture").header("Sec-Fetch-Site","cross-site").content(body)));
        verifyNoInteractions(service);
    }
    @Test void successUsesServerServiceAndPreservesLargeIdsAsStrings()throws Exception {
        when(service.change(any(),eq(1L))).thenReturn(new Receipt("9007199254740993","3","DISABLE",false));
        var result=mvc.perform(post("/gas/h5User/change").contentType("application/json").header("X-H5-Admin-Id","1").header("X-CSRF-Token","u2-csrf-fixture").content(body)).andExpect(status().isOk()).andReturn();
        var json=new ObjectMapper().readTree(result.getResponse().getContentAsString());assertEquals("9007199254740993",json.path("data").path("memberId").asText());
        assertEquals("no-store",result.getResponse().getHeader("Cache-Control"));
    }
    @Test void rollbackRejectionCorrelatesOriginalRequest()throws Exception {
        when(service.change(any(),eq(1L))).thenThrow(new Rejected("先交班"));
        var result=mvc.perform(post("/gas/h5User/change").contentType("application/json").header("X-H5-Admin-Id","1").header("X-CSRF-Token","u2-csrf-fixture").content(body)).andReturn();
        var json=new ObjectMapper().readTree(result.getResponse().getContentAsString());assertTrue(json.path("identityRejected").asBoolean());assertEquals("u2-request-00000001",json.path("requestId").asText());
    }
    @Test void infrastructureFailureIsNotDefinitiveRejection(){
        when(service.change(any(),eq(1L))).thenThrow(new IllegalStateException("injected unknown"));
        assertThrows(Exception.class,()->mvc.perform(post("/gas/h5User/change").contentType("application/json").header("X-H5-Admin-Id","1").header("X-CSRF-Token","u2-csrf-fixture").content(body)));
    }
    @Test void permissionLossBeforeLookingUpOldRequestIsNotDefinitiveRejection(){
        when(service.change(any(),eq(1L))).thenThrow(new ServiceException("权限已撤销"));
        assertThrows(Exception.class,()->mvc.perform(post("/gas/h5User/change").contentType("application/json").header("X-H5-Admin-Id","1").header("X-CSRF-Token","u2-csrf-fixture").content(body)));
    }
}
