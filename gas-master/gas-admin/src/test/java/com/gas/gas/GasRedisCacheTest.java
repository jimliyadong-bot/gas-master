package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.shiro.authz.SimpleAuthorizationInfo;
import org.apache.shiro.cache.Cache;
import org.apache.shiro.cache.CacheException;
import org.apache.shiro.session.InvalidSessionException;
import org.apache.shiro.session.mgt.DefaultSessionKey;
import org.apache.shiro.session.mgt.DefaultSessionContext;
import org.apache.shiro.subject.ImmutablePrincipalCollection;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.core.domain.entity.SysUser;
import com.gas.common.core.cache.NamedCacheManager;
import com.gas.common.utils.spring.SpringUtils;
import com.gas.common.utils.CacheUtils;
import com.gas.framework.web.service.CacheService;
import com.gas.common.core.session.OnlineSession;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;
import com.gas.framework.shiro.realm.UserRealm;
import com.gas.framework.shiro.service.SysShiroService;
import com.gas.framework.shiro.session.OnlineSessionDAO;
import com.gas.framework.shiro.session.OnlineSessionFactory;
import com.gas.framework.shiro.web.session.OnlineWebSessionManager;
import com.gas.system.domain.SysUserOnline;
import com.gas.system.service.ISysUserOnlineService;

/** Explicit opt-in: real localhost Redis, unique owned keys, no MySQL or application startup. */
@EnabledIfEnvironmentVariable(named = "GAS_ALLOW_REDIS_CACHE_TEST", matches = "true")
class GasRedisCacheTest
{
    private static LettuceConnectionFactory connection;
    private static StringRedisTemplate redis;
    private String prefix;
    private RedisShiroCacheManager cacheManager;

    @BeforeAll static void connect()
    {
        connection = new LettuceConnectionFactory("127.0.0.1", 6379);
        connection.afterPropertiesSet();
        connection.start();
        redis = new StringRedisTemplate(connection);
        assertEquals("PONG", redis.execute((org.springframework.data.redis.core.RedisCallback<String>) c -> c.ping()));
    }

    @AfterAll static void close() { if (connection != null) connection.destroy(); }

    @BeforeEach void setup()
    {
        prefix = "gas:test:redis:" + UUID.randomUUID().toString().replace("-", "");
        cacheManager = manager(prefix, Duration.ofMinutes(10));
    }

    private RedisShiroCacheManager manager(String namespace, Duration loginTtl)
    {
        return new RedisShiroCacheManager(redis, namespace, 1800000,
                Duration.ofHours(1), Duration.ofMinutes(10), loginTtl);
    }

    @AfterEach void cleanup()
    {
        try (var keys = redis.scan(ScanOptions.scanOptions().match(prefix + ":*").count(200).build()))
        {
            while (keys.hasNext()) redis.delete(keys.next());
        }
        try (var keys = redis.scan(ScanOptions.scanOptions().match(prefix + ":*").build()))
        {
            assertFalse(keys.hasNext(), "owned Redis keys must be cleaned");
        }
    }

    @Test void roundTripSessionPrincipalsAttributesAndDirtyFlag()
    {
        var user = new SysUser(); user.setUserId(123L); user.setLoginName("test-user");
        user.setCreateTime(new java.sql.Timestamp(System.currentTimeMillis()));
        var session = new OnlineSession(); session.setId("owned-session"); session.setTimeout(60000);
        session.setAttribute("principals", ImmutablePrincipalCollection.ofSinglePrincipal(user, "test-realm"));
        session.markAttributeChanged();
        Cache<String, OnlineSession> cache = cacheManager.getCache("shiro-activeSessionCache");
        cacheManager.createSession(session);
        var restored = cache.get("owned-session");
        assertNotSame(session, restored);
        assertTrue(restored.isAttributeChanged());
        var principal = (ImmutablePrincipalCollection) restored.getAttribute("principals");
        assertEquals(123L, ((SysUser) principal.getPrimaryPrincipal()).getUserId());
        restored.setAttribute("copy-only", true);
        assertNull(cache.get("owned-session").getAttribute("copy-only"));
    }

    @Test void unicodeKeysAndClearStayInsideExactApplicationAndGroup()
    {
        var other = manager(prefix + ":other", Duration.ofMinutes(10));
        Cache<String, Object> a = cacheManager.getCache("sys-config");
        Cache<String, Object> b = cacheManager.getCache("sys-dict");
        a.put("中文:*?[]", "first");
        assertEquals("first", a.put("中文:*?[]", "second"));
        b.put("same", "dictionary");
        other.getCache("sys-config").put("same", "other app");
        assertEquals(Set.of("中文:*?[]"), a.keys());
        assertEquals(List.of("second"), new ArrayList<>(a.values()));
        a.clear();
        assertEquals(0, a.size());
        assertEquals("dictionary", b.get("same"));
        assertEquals("other app", other.getCache("sys-config").get("same"));
    }

    @Test void expiryAndPasswordCounterReset() throws Exception
    {
        var shortTtl = manager(prefix, Duration.ofMillis(150));
        assertEquals(1, shortTtl.incrementLoginAttempts("user"));
        assertEquals(2, shortTtl.incrementLoginAttempts("user"));
        Thread.sleep(300);
        assertNull(shortTtl.getCache("loginRecordCache").get("user"));
        assertEquals(1, shortTtl.incrementLoginAttempts("user"));
        shortTtl.getCache("loginRecordCache").remove("user");
        assertEquals(1, shortTtl.incrementLoginAttempts("user"));
        var session = new OnlineSession(); session.setTimeout(100); session.setId("short");
        shortTtl.createSession(session);
        Thread.sleep(250);
        assertNull(shortTtl.getCache("shiro-activeSessionCache").get("short"));
    }

    @Test void passwordCounterIsAtomicAcrossClients() throws Exception
    {
        var other = manager(prefix, Duration.ofMinutes(10));
        var executor = Executors.newFixedThreadPool(8);
        try
        {
            var tasks = new ArrayList<Callable<Long>>();
            for (int i = 0; i < 80; i++)
            {
                var client = i % 2 == 0 ? cacheManager : other;
                tasks.add(() -> client.incrementLoginAttempts("concurrent-user"));
            }
            Set<Long> numbers = new HashSet<>();
            for (var future : executor.invokeAll(tasks)) numbers.add(future.get());
            assertEquals(80, numbers.size());
            assertEquals(80, ((AtomicInteger) other.getCache("loginRecordCache").get("concurrent-user")).get());
        }
        finally { executor.shutdownNow(); }
    }

    @Test void sharedQueueRemovesOnlyRequestedSessionAndHonorsKickoutOrder()
    {
        var other = manager(prefix, Duration.ofMinutes(10));
        assertTrue(cacheManager.registerSession("u", "a", 2, false).isEmpty());
        assertTrue(other.registerSession("u", "b", 2, false).isEmpty());
        assertEquals(List.of("a"), other.registerSession("u", "c", 2, false));
        assertEquals(List.of("d"), other.registerSession("u", "d", 2, true));
        cacheManager.removeSession("u", "b");
        Deque<?> remaining = (Deque<?>) other.getCache("sys-userCache").get("u");
        assertEquals(List.of("c"), new ArrayList<>(remaining));
        other.removeSession("u", "c");
        assertNull(cacheManager.getCache("sys-userCache").get("u"));
    }

    @Test void concurrentRegistrationDoesNotLoseQueueEntries() throws Exception
    {
        var executor = Executors.newFixedThreadPool(6);
        try
        {
            var tasks = new ArrayList<Callable<List<String>>>();
            for (int i = 0; i < 30; i++)
            {
                String id = "session-" + i;
                tasks.add(() -> cacheManager.registerSession("u", id, 100, false));
            }
            for (var future : executor.invokeAll(tasks)) assertTrue(future.get().isEmpty());
            assertEquals(30, ((Deque<?>) cacheManager.getCache("sys-userCache").get("u")).size());
        }
        finally { executor.shutdownNow(); }
    }

    @Test void authorizationUsesStableUserIdAndCanBeEvictedWithFreshPrincipal()
    {
        var realm = new UserRealm(); realm.setName("test-realm");
        realm.setAuthorizationCacheName("sys-authCache"); realm.setCacheManager(cacheManager);
        var first = new SysUser(); first.setUserId(123L); first.setLoginName("before");
        var second = new SysUser(); second.setUserId(123L); second.setLoginName("after");
        Object key = ReflectionTestUtils.invokeMethod(realm, "getAuthorizationCacheKey",
                ImmutablePrincipalCollection.ofSinglePrincipal(first, realm.getName()));
        assertEquals("123", key);
        var info = new SimpleAuthorizationInfo(Set.of("test-role"));
        cacheManager.getCache("sys-authCache").put(key, info);
        assertEquals(Set.of("test-role"), ((SimpleAuthorizationInfo) cacheManager.getCache("sys-authCache").get("123")).getRoles());
        realm.clearCachedAuthorizationInfo(second);
        assertNull(cacheManager.getCache("sys-authCache").get("123"));
    }

    private OnlineWebSessionManager sessionManager(ISysUserOnlineService online)
    {
        var service = new SysShiroService();
        ReflectionTestUtils.setField(service, "onlineService", online);
        ReflectionTestUtils.setField(service, "onlineSessionFactory", new OnlineSessionFactory());
        var dao = new OnlineSessionDAO();
        ReflectionTestUtils.setField(dao, "sysShiroService", service);
        var manager = new OnlineWebSessionManager();
        manager.setSessionDAO(dao); manager.setSessionFactory(new OnlineSessionFactory());
        manager.setCacheManager(cacheManager); manager.setSessionValidationSchedulerEnabled(false);
        return manager;
    }

    @Test void sessionAttributesDirtyFlagRemovalAndLogoutSurviveRedisCopies()
    {
        var online = mock(ISysUserOnlineService.class);
        var manager = sessionManager(online);
        var session = manager.start(new DefaultSessionContext());
        var key = new DefaultSessionKey(session.getId());
        manager.setAttribute(key, "csrf", "token");
        assertEquals("token", manager.getAttribute(key, "csrf"));
        var secondManager = sessionManager(online);
        assertEquals("token", secondManager.getAttribute(key, "csrf"));
        assertTrue(secondManager.getOnlineSession(key).isAttributeChanged());
        secondManager.removeAttribute(key, "csrf");
        assertNull(manager.getAttribute(key, "csrf"));
        manager.stop(key);
        verify(online, atLeastOnce()).deleteOnlineById(session.getId().toString());
        assertThrows(InvalidSessionException.class, () -> secondManager.getSession(key));
    }

    @Test void redisCacheMissStillRestoresMysqlSession() throws Exception
    {
        var stored = new OnlineSession(); stored.setId("persisted"); stored.setTimeout(1800000);
        stored.setAttribute("from-db", "restored");
        var bytes = new ByteArrayOutputStream();
        try (var stream = new ObjectOutputStream(bytes)) { stream.writeObject(stored); }
        var row = new SysUserOnline(); row.setSessionId("persisted"); row.setSessionData(bytes.toByteArray());
        var online = mock(ISysUserOnlineService.class);
        when(online.selectOnlineByIdForUpdate("persisted")).thenReturn(row);
        assertEquals("restored", sessionManager(online).getAttribute(new DefaultSessionKey("persisted"), "from-db"));
        assertNotNull(cacheManager.getCache("shiro-activeSessionCache").get("persisted"));
        verify(online).selectOnlineByIdForUpdate("persisted");
    }

    @Test void connectionFailuresDoNotFallBackToLocalCache()
    {
        var unavailable = mock(StringRedisTemplate.class);
        when(unavailable.opsForValue()).thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("test outage"));
        var manager = new RedisShiroCacheManager(unavailable, prefix, 1000,
                Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));
        assertThrows(org.springframework.data.redis.RedisConnectionFailureException.class,
                () -> manager.getCache("sys-authCache").get("user"));
    }

    @Test void namespaceAndCacheNamesCannotEscapeScope()
    {
        assertThrows(IllegalArgumentException.class, () -> manager("gas:*", Duration.ofMinutes(10)));
        assertThrows(CacheException.class, () -> cacheManager.getCache("unknown"));
        assertEquals(7, cacheManager.getCacheNames().length);
    }

    @Test void existingCacheMonitorAndNamedKeyDeletionWorkWithRedis()
    {
        try (var spring = mockStatic(SpringUtils.class))
        {
            spring.when(() -> SpringUtils.getBean(NamedCacheManager.class)).thenReturn(cacheManager);
            CacheUtils.put("sys-config", "shared-key", "config");
            CacheUtils.put("sys-cache", "shared-key", "general");
            var monitor = new CacheService();
            assertArrayEquals(new String[] {"sys-dict"}, monitor.getCacheNames());
            assertThrows(com.gas.common.exception.ServiceException.class, () -> monitor.getCacheKeys("shiro-activeSessionCache"));
            assertThrows(com.gas.common.exception.ServiceException.class, () -> monitor.getCacheValue("sys-config", "shared-key"));
            assertThrows(com.gas.common.exception.ServiceException.class, () -> monitor.clearCacheName("sys-userCache"));
            monitor.clearAll();
            assertEquals("general", CacheUtils.get("sys-cache", "shared-key"));
        }
    }

    @Test void successfulPasswordValidationClearsSharedRetryCount()
    {
        var passwords = new com.gas.framework.shiro.service.SysPasswordService();
        ReflectionTestUtils.setField(passwords, "cacheManager", cacheManager);
        ReflectionTestUtils.setField(passwords, "maxRetryCount", "5");
        passwords.init();
        var user = new SysUser(); user.setLoginName("password-test"); user.setSalt("owned-salt");
        user.setPassword(passwords.encryptPassword(user.getLoginName(), "owned-password", user.getSalt()));
        cacheManager.incrementLoginAttempts(user.getLoginName());
        cacheManager.incrementLoginAttempts(user.getLoginName());
        passwords.validate(user, "owned-password");
        assertNull(cacheManager.getCache("loginRecordCache").get(user.getLoginName()));
    }

    @Test void wrongPasswordLimitIsSharedBetweenServiceInstances()
    {
        class Passwords extends com.gas.framework.shiro.service.SysPasswordService
        {
            int audits;
            @Override protected void recordLoginFailure(String loginName, String messageCode, Object... args)
            {
                audits++; // Audit transport isolated: no application scheduler/MySQL in this Redis test.
            }
        }
        var first = new Passwords(); var second = new Passwords();
        for (var service : List.of(first, second))
        {
            ReflectionTestUtils.setField(service, "cacheManager", manager(prefix, Duration.ofMinutes(10)));
            ReflectionTestUtils.setField(service, "maxRetryCount", "5");
            service.init();
        }
        var user = new SysUser(); user.setLoginName("limited"); user.setSalt("salt");
        user.setPassword(first.encryptPassword("limited", "correct", "salt"));
        for (int i = 0; i < 5; i++)
        {
            var service = i % 2 == 0 ? first : second;
            assertThrows(com.gas.common.exception.user.UserPasswordNotMatchException.class,
                    () -> service.validate(user, "wrong"));
        }
        assertThrows(com.gas.common.exception.user.UserPasswordRetryLimitExceedException.class,
                () -> second.validate(user, "correct"));
        assertEquals(6, first.audits + second.audits);
        second.clearLoginRecordCache("limited");
        assertDoesNotThrow(() -> first.validate(user, "correct"));
    }

    @Test void kickoutFilterMarksPreviousSessionInSharedCache() throws Exception
    {
        var online = mock(ISysUserOnlineService.class);
        var sessions = sessionManager(online);
        var first = sessions.start(new DefaultSessionContext());
        var second = sessions.start(new DefaultSessionContext());
        var user = new SysUser(); user.setLoginName("kickout-user");
        var subject = mock(org.apache.shiro.subject.Subject.class);
        when(subject.isAuthenticated()).thenReturn(true);
        var filter = new com.gas.framework.shiro.web.filter.kickout.KickoutSessionFilter();
        filter.setCacheManager(cacheManager); filter.setSessionManager(sessions);
        filter.setMaxSession(1); filter.setKickoutAfter(false); filter.setKickoutUrl("/login?kickout=1");
        try (var shiro = mockStatic(com.gas.common.utils.ShiroUtils.class))
        {
            shiro.when(com.gas.common.utils.ShiroUtils::getSysUser).thenReturn(user);
            org.apache.shiro.util.ThreadContext.bind(subject);
            var request = new org.springframework.mock.web.MockHttpServletRequest();
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            when(subject.getSession()).thenReturn(first);
            assertEquals(Boolean.TRUE, ReflectionTestUtils.invokeMethod(filter, "onAccessDenied", request, response));
            when(subject.getSession()).thenReturn(second);
            assertEquals(Boolean.TRUE, ReflectionTestUtils.invokeMethod(filter, "onAccessDenied", request, response));
            assertEquals(true, sessions.getAttribute(new DefaultSessionKey(first.getId()), "kickout"));
            when(subject.getSession()).thenReturn(first);
            assertEquals(Boolean.FALSE, ReflectionTestUtils.invokeMethod(filter, "onAccessDenied", request, response));
            verify(subject).logout();
        }
        finally { org.apache.shiro.util.ThreadContext.unbindSubject(); }
    }

    @Test void realShiroLoginAuthorizationSessionReconstructionAndLogout()
    {
        var online = mock(ISysUserOnlineService.class);
        var sessions = sessionManager(online);
        var realm = new UserRealm(); realm.setName("test-realm");
        realm.setAuthorizationCacheName("sys-authCache"); realm.setCacheManager(cacheManager);
        var login = mock(com.gas.framework.shiro.service.SysLoginService.class);
        var user = new SysUser(); user.setUserId(1L); user.setLoginName("owned-admin");
        when(login.login("owned-admin", "owned-password")).thenReturn(user);
        ReflectionTestUtils.setField(realm, "loginService", login);
        var security = new org.apache.shiro.mgt.DefaultSecurityManager(realm);
        security.setCacheManager(cacheManager); security.setSessionManager(sessions);
        try
        {
            var subject = new org.apache.shiro.subject.Subject.Builder(security).buildSubject();
            org.apache.shiro.util.ThreadContext.bind(subject);
            subject.login(new org.apache.shiro.authc.UsernamePasswordToken("owned-admin", "owned-password"));
            assertTrue(subject.isAuthenticated());
            assertTrue(subject.isPermitted("system:user:list"));
            var id = subject.getSession().getId();
            var reconstructed = new org.apache.shiro.subject.Subject.Builder(security).sessionId(id).buildSubject();
            org.apache.shiro.util.ThreadContext.bind(reconstructed);
            assertTrue(reconstructed.isAuthenticated());
            assertEquals(1L, ((SysUser) reconstructed.getPrincipal()).getUserId());
            assertTrue(reconstructed.isPermitted("system:user:list"));
            reconstructed.logout();
            assertThrows(InvalidSessionException.class, () -> sessions.getSession(new DefaultSessionKey(id)));
            verify(online, atLeastOnce()).deleteOnlineById(id.toString());
        }
        finally { org.apache.shiro.util.ThreadContext.unbindSubject(); }
    }

    @Test void unexpectedSerializedClassesAreRejected()
    {
        Cache<String, Object> cache = cacheManager.getCache("sys-cache");
        cache.put("unapproved-class", new java.io.File("synthetic-path-only"));
        assertThrows(CacheException.class, () -> cache.get("unapproved-class"));
        cache.clear();
        assertNull(cache.get("unapproved-class"));
    }
}
