package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;
import org.apache.shiro.cache.CacheException;
import java.time.Duration;
import java.io.*;
import java.util.*;
import org.apache.shiro.authz.SimpleAuthorizationInfo;
import org.apache.shiro.subject.ImmutablePrincipalCollection;
import org.apache.shiro.web.util.SavedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import com.gas.common.core.domain.entity.*;
import com.gas.common.core.session.OnlineSession;
import com.gas.framework.shiro.session.SessionInputFilter;
import com.gas.framework.shiro.session.OnlineSessionFactory;
import com.gas.system.domain.SysUserOnline;

class SessionDescriptorCompatibilityTest {
    private static byte[] serialize(Object value) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(bytes)) { out.writeObject(value); }
        return bytes.toByteArray();
    }
    private static Object restore(Object value, String group) throws Exception {
        try (var stream = new ObjectInputStream(new ByteArrayInputStream(serialize(value)))) {
            var filter = SessionInputFilter.forCache(group);
            stream.setObjectInputFilter(info -> {
                var decision = filter.checkInput(info);
                if (decision == ObjectInputFilter.Status.REJECTED) throw new AssertionError("Unexpected descriptor " + info.serialClass());
                return decision;
            });
            return stream.readObject();
        }
    }

    @Test void authenticatedPrincipalSavedRequestAndRefundBindingSurviveRedisAndDatabaseRestore() throws Exception {
        var user = new SysUser(); user.setUserId(15L); user.setLoginName("fixture");
        var dept = new SysDept(); dept.setDeptId(5L); user.setDept(dept);
        var role = new SysRole(); role.setPermissions(Set.of("fixture:read"));
        user.setRoles(new ArrayList<>(List.of(role))); user.setRoleIds(new Long[]{7L});
        user.setLoginDate(new java.sql.Timestamp(10));
        var session = new OnlineSession(); session.setId("fixture-session");
        session.setAttribute("principals", ImmutablePrincipalCollection.ofSinglePrincipal(user, "fixture-realm"));
        session.setAttribute("savedRequest", new SavedRequest(new MockHttpServletRequest("GET", "/index")));
        session.setAttribute("repeat", new HashMap<>(Map.of("login", Map.of("time", 11L))));
        var ctor = Class.forName("com.gas.web.controller.gas.RefundAdminSessionGuard$Binding")
                .getDeclaredConstructor(long.class, String.class, String.class);
        ctor.setAccessible(true);
        session.setAttribute("refund", ctor.newInstance(15L, "fixture-token", "fixture-epoch"));
        var redis = (OnlineSession) restore(session, "shiro-activeSessionCache");
        var row = new SysUserOnline(); row.setSessionId("fixture-session"); row.setSessionData(serialize(session));
        var db = (OnlineSession) new OnlineSessionFactory().createSession(row);
        for (var recovered : List.of(redis, db)) {
            var principals = (ImmutablePrincipalCollection) recovered.getAttribute("principals");
            assertEquals(15L, ((SysUser) principals.getPrimaryPrincipal()).getUserId());
            assertInstanceOf(SavedRequest.class, recovered.getAttribute("savedRequest"));
            assertEquals(session.getAttribute("refund"), recovered.getAttribute("refund"));
        }
    }

    @Test void cachePoliciesReadActualAuthorizationAndDictionaryValues() throws Exception {
        var info = new SimpleAuthorizationInfo();
        info.addRole("staff"); info.addStringPermission("fixture:read");
        assertTrue(((SimpleAuthorizationInfo) restore(info, "sys-authCache")).getRoles().contains("staff"));
        var dict = new SysDictData(); dict.setDictCode(1L);
        assertInstanceOf(SysDictData.class, ((List<?>)restore(new ArrayList<>(List.of(dict)), "sys-dict")).get(0));
        assertEquals("value", restore("value", "sys-config"));
    }

    @Test void redisReaderUsesTheGroupPolicyAndBoundsInputBeforeBase64Decode() throws Exception {
        var redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        var values = (ValueOperations<String,String>)mock(
                ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var ttl = Duration.ofMinutes(5);
        var manager = new RedisShiroCacheManager(redis, "test", 10000L, ttl, ttl, ttl);
        var auth = new SimpleAuthorizationInfo(Set.of("fixture"));
        String encoded = Base64.getEncoder().encodeToString(serialize(auth));
        when(values.get(anyString())).thenReturn(encoded, encoded,
                "a".repeat(4 * ((SessionInputFilter.MAX_BYTES + 2) / 3) + 1));
        assertInstanceOf(SimpleAuthorizationInfo.class, manager.getCache("sys-authCache").get("fixture"));
        assertThrows(CacheException.class, () -> manager.getCache("sys-dict").get("fixture"));
        assertThrows(CacheException.class, () -> manager.getCache("sys-config").get("fixture"));
    }

    @Test void unexpectedJdkTypeAndDataFromAnotherCacheGroupAreRejected() throws Exception {
        try (var input = new ObjectInputStream(new ByteArrayInputStream(serialize(new java.util.BitSet())))) {
            input.setObjectInputFilter(SessionInputFilter::check);
            assertThrows(InvalidClassException.class, input::readObject);
        }
        try (var input = new ObjectInputStream(new ByteArrayInputStream(serialize(new SysUser())))) {
            input.setObjectInputFilter(SessionInputFilter.forCache("sys-dict"));
            assertThrows(InvalidClassException.class, input::readObject);
        }
    }
}
