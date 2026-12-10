package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;
import org.apache.shiro.authz.UnauthorizedException;
import org.apache.shiro.subject.Subject;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.core.session.OnlineSession;
import com.gas.common.utils.ShiroUtils;
import com.gas.framework.shiro.session.OnlineSessionDAO;
import com.gas.system.domain.SysUserOnline;
import com.gas.system.service.ISysUserOnlineService;
import com.gas.web.controller.monitor.SysUserOnlineController;

class GasBulkLogoutTest {
    private final ISysUserOnlineService online = mock(ISysUserOnlineService.class);
    private final OnlineSessionDAO sessions = mock(OnlineSessionDAO.class);
    private final SysUserOnlineController controller = new SysUserOnlineController();
    private final String first = "a".repeat(64), second = "b".repeat(64);
    GasBulkLogoutTest() {
        ReflectionTestUtils.setField(controller, "userOnlineService", online);
        ReflectionTestUtils.setField(controller, "onlineSessionDAO", sessions);
    }
    private SysUserOnline row(String id) {
        var result = new SysUserOnline(); result.setSessionId(id); result.setLoginName("fixture");
        return result;
    }

    @Test void mapperUsesOneParameterizedQueryForTheEntireSelection() throws Exception {
        var config = new org.apache.ibatis.session.Configuration();
        config.getTypeAliasRegistry().registerAlias(SysUserOnline.class);
        String path = "mapper/system/SysUserOnlineMapper.xml";
        try (var input = getClass().getClassLoader().getResourceAsStream(path)) {
            new org.apache.ibatis.builder.xml.XMLMapperBuilder(input, config, path, config.getSqlFragments()).parse();
        }
        var query = config.getMappedStatement("com.gas.system.mapper.SysUserOnlineMapper.selectOnlineByManagementIds");
        var bound = query.getBoundSql(java.util.Map.of("list", List.of(first, second)));
        String sql = bound.getSql().toLowerCase(java.util.Locale.ROOT);
        assertTrue(sql.contains("sha2(sessionid, 256) in"));
        assertEquals(2, bound.getParameterMappings().size());
        assertFalse(sql.contains(first) || sql.contains("session_data"));
    }

    @Test void batchResolvesOneListAndRevokesEachDistinctSession() {
        try (var shiro = mockStatic(ShiroUtils.class)) {
            var subject = mock(Subject.class);
            shiro.when(ShiroUtils::getSubject).thenReturn(subject);
            shiro.when(ShiroUtils::getSessionId).thenReturn("admin");
            when(online.selectOnlineByManagementIds(List.of(first,second))).thenReturn(List.of(row("one"),row("two")));
            var a = new OnlineSession(); a.setId("one");
            var b = new OnlineSession(); b.setId("two");
            when(sessions.readSession("one")).thenReturn(a);
            when(sessions.readSession("two")).thenReturn(b);
            assertEquals(0, controller.batchForceLogout(String.join(",",first,first,second)).get("code"));
            verify(subject).checkPermission("monitor:online:batchForceLogout");
            verify(online).selectOnlineByManagementIds(List.of(first,second));
            verify(sessions).delete(a); verify(sessions).delete(b);
            verify(online).removeUserCache("fixture","one"); verify(online).removeUserCache("fixture","two");
        }
    }

    @Test void missingOrSelfTargetIsRejectedBeforeRevokingAnyone() {
        try (var shiro = mockStatic(ShiroUtils.class)) {
            shiro.when(ShiroUtils::getSubject).thenReturn(mock(Subject.class));
            shiro.when(ShiroUtils::getSessionId).thenReturn("self");
            when(online.selectOnlineByManagementIds(List.of(first,second)))
                    .thenReturn(List.of(row("one"))).thenReturn(List.of(row("one"),row("self")));
            assertEquals(500, controller.batchForceLogout(first + "," + second).get("code"));
            assertEquals(500, controller.batchForceLogout(first + "," + second).get("code"));
            verifyNoInteractions(sessions);
        }
    }

    @Test void invalidOrUnauthorizedBatchNeverQueriesSessionStorage() {
        assertEquals(500, controller.batchForceLogout(String.join(",", java.util.Collections.nCopies(101, first))).get("code"));
        try (var shiro = mockStatic(ShiroUtils.class)) {
            var subject = mock(Subject.class);
            shiro.when(ShiroUtils::getSubject).thenReturn(subject);
            doThrow(new UnauthorizedException()).when(subject).checkPermission("monitor:online:batchForceLogout");
            assertThrows(UnauthorizedException.class, () -> controller.batchForceLogout(first + "," + second));
            verifyNoInteractions(sessions, online);
        }
    }
}
