package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.shiro.authc.UsernamePasswordToken;
import org.apache.shiro.session.InvalidSessionException;
import org.apache.shiro.session.mgt.DefaultSessionKey;
import org.apache.shiro.subject.Subject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.yaml.snakeyaml.Yaml;
import com.gas.common.core.domain.entity.SysUser;
import com.gas.common.core.session.OnlineSession;
import com.gas.common.utils.ShiroUtils;
import com.gas.common.utils.spring.SpringUtils;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;
import com.gas.framework.shiro.cache.SessionUpdateConflictException;
import com.gas.framework.shiro.realm.UserRealm;
import com.gas.framework.shiro.service.SysLoginService;
import com.gas.framework.shiro.service.SysShiroService;
import com.gas.framework.shiro.session.OnlineSessionDAO;
import com.gas.framework.shiro.session.OnlineSessionFactory;
import com.gas.framework.shiro.web.session.OnlineWebSessionManager;
import com.gas.system.domain.SysUserOnline;
import com.gas.system.mapper.SysUserOnlineMapper;
import com.gas.system.service.ISysUserOnlineService;
import com.gas.system.service.impl.SysUserOnlineServiceImpl;
import com.gas.web.controller.monitor.SysUserOnlineController;

/** Opt-in real Redis/MySQL. Production Mapper is redirected before construction to one owned table.
 * No application context, jobs, business fixtures, original-row writes, or runtime restart.
 */
@EnabledIfEnvironmentVariable(named = "GAS_ALLOW_REDIS_SESSION_DB_TEST", matches = "true")
class GasRedisSessionConcurrencyTest
{
    private static DriverManagerDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static SysUserOnlineMapper mapper;
    private static LettuceConnectionFactory connection;
    private static StringRedisTemplate redis;
    private static final String OWNER = UUID.randomUUID().toString().replace("-", "");
    private static final String TABLE = "gas_redis_session_test_" + OWNER.substring(0, 16);
    private static final String PREFIX = "gas:test:session:" + OWNER;
    private static boolean created;
    private String prefix;
    private Client first;
    private Client second;
    private SysUserOnlineServiceImpl online;

    @BeforeAll @SuppressWarnings("unchecked")
    static void initialize() throws Exception
    {
        assertTrue(TABLE.matches("gas_redis_session_test_[0-9a-f]{16}"));
        // Reuse local credentials without logging them. The destination is fixed and allowlisted.
        Map<String,Object> config;
        try (var in = GasRedisSessionConcurrencyTest.class.getResourceAsStream("/application-druid.yml"))
        { config = new Yaml().load(in); }
        Map<String,Object> spring = (Map<String,Object>) config.get("spring");
        Map<String,Object> ds = (Map<String,Object>) spring.get("datasource");
        Map<String,Object> druid = (Map<String,Object>) ds.get("druid");
        Map<String,Object> master = (Map<String,Object>) druid.get("master");
        dataSource = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:3306/ry?useSSL=false&serverTimezone=Asia/Shanghai",
                Objects.toString(master.get("username")), Objects.toString(master.get("password")));
        jdbc = new JdbcTemplate(dataSource);
        assertEquals("ry", jdbc.queryForObject("select database()", String.class));
        assertEquals(3306, jdbc.queryForObject("select @@port", Integer.class));
        assertEquals("InnoDB", jdbc.queryForObject("select engine from information_schema.tables where table_schema=database() and table_name='sys_user_online'", String.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.columns where table_schema=database() and table_name='sys_user_online' and column_name='session_data'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=database() and table_name=?", Integer.class, TABLE));
        jdbc.execute("create table " + TABLE + " like sys_user_online");
        created = true;
        jdbc.execute("alter table " + TABLE + " comment='" + OWNER + "'");
        receipt("CREATED");
        var configuration = new org.apache.ibatis.session.Configuration();
        configuration.setEnvironment(new Environment("owned-session-fixture", new SpringManagedTransactionFactory(), dataSource));
        configuration.getTypeAliasRegistry().registerAlias("SysUserOnline", SysUserOnline.class);
        String xml;
        try (var in = GasRedisSessionConcurrencyTest.class.getResourceAsStream("/mapper/system/SysUserOnlineMapper.xml"))
        { xml = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("sys_user_online", TABLE); }
        assertFalse(xml.contains("sys_user_online"));
        new XMLMapperBuilder(new StringReader(xml), configuration, "owned-session-mapper", configuration.getSqlFragments()).parse();
        mapper = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration)).getMapper(SysUserOnlineMapper.class);
        connection = new LettuceConnectionFactory("127.0.0.1", 6379);
        connection.afterPropertiesSet(); connection.start(); redis = new StringRedisTemplate(connection);
        assertEquals("PONG", redis.execute((org.springframework.data.redis.core.RedisCallback<String>) c -> c.ping()));
    }

    private static void receipt(String status) throws Exception
    {
        String destination = System.getenv("GAS_REDIS_SESSION_TEST_EVIDENCE");
        if (destination != null) Files.writeString(Path.of(destination),
                "{\"owner\":\"" + OWNER + "\",\"table\":\"" + TABLE + "\",\"status\":\"" + status + "\"}");
    }

    @AfterAll static void close() throws Exception
    {
        try
        {
            if (created)
            {
                assertEquals(OWNER, jdbc.queryForObject("select table_comment from information_schema.tables where table_schema=database() and table_name=?", String.class, TABLE));
                jdbc.execute("drop table " + TABLE);
                assertEquals(0, jdbc.queryForObject("select count(*) from information_schema.tables where table_schema=database() and table_name=?", Integer.class, TABLE));
                receipt("CLEANED");
            }
            if (redis != null)
                try (var keys = redis.scan(ScanOptions.scanOptions().match(PREFIX + ":*").build()))
                { assertFalse(keys.hasNext(), "All owned Redis values, revocation markers included, must be cleaned"); }
        }
        finally { if (connection != null) connection.destroy(); }
    }

    @BeforeEach void setup()
    {
        prefix = PREFIX + ":" + UUID.randomUUID().toString().replace("-", "");
        online = spy(new SysUserOnlineServiceImpl());
        ReflectionTestUtils.setField(online, "userOnlineDao", mapper);
        first = client(); second = client();
    }

    @AfterEach void cleanup()
    {
        // SQL is statically limited to the table created by this suite; never the source table.
        jdbc.update("delete from " + TABLE);
        try (var keys = redis.scan(ScanOptions.scanOptions().match(prefix + ":*").build()))
        { while (keys.hasNext()) redis.delete(keys.next()); }
        try (var keys = redis.scan(ScanOptions.scanOptions().match(prefix + ":*").build()))
        { assertFalse(keys.hasNext()); }
        org.apache.shiro.util.ThreadContext.remove();
    }

    static class QueuedDao extends OnlineSessionDAO
    {
        final Queue<TimerTask> tasks = new ConcurrentLinkedQueue<>();
        @Override protected void submitSync(TimerTask task) { tasks.add(task); }
        void drain() { TimerTask task; while ((task = tasks.poll()) != null) task.run(); }
    }

    private class Client
    {
        RedisShiroCacheManager cache;
        QueuedDao dao;
        OnlineWebSessionManager sessions;
        org.apache.shiro.mgt.DefaultSecurityManager security;
        SysShiroService service;
    }

    private Client client()
    {
        var client = new Client();
        client.cache = new RedisShiroCacheManager(redis, prefix, 1800000,
                Duration.ofHours(1), Duration.ofMinutes(10), Duration.ofMinutes(10));
        var target = new SysShiroService();
        ReflectionTestUtils.setField(target, "onlineService", online);
        ReflectionTestUtils.setField(target, "onlineSessionFactory", new OnlineSessionFactory());
        var proxy = new ProxyFactory(target); proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(dataSource), new AnnotationTransactionAttributeSource()));
        client.service = (SysShiroService) proxy.getProxy();
        client.dao = new QueuedDao();
        ReflectionTestUtils.setField(client.dao, "sysShiroService", client.service);
        ReflectionTestUtils.setField(client.dao, "dbSyncPeriod", 1);
        client.sessions = new OnlineWebSessionManager();
        client.sessions.setSessionDAO(client.dao); client.sessions.setSessionFactory(new OnlineSessionFactory());
        client.sessions.setCacheManager(client.cache); client.sessions.setSessionValidationSchedulerEnabled(false);
        var realm = new UserRealm(); realm.setName("owned-session-realm");
        realm.setAuthorizationCacheName("sys-authCache"); realm.setCacheManager(client.cache);
        var login = mock(SysLoginService.class); var user = new SysUser(); user.setUserId(1L); user.setLoginName("owned-session-user");
        when(login.login("owned-session-user", "owned-password")).thenReturn(user);
        ReflectionTestUtils.setField(realm, "loginService", login);
        client.security = new org.apache.shiro.mgt.DefaultSecurityManager(realm);
        client.security.setCacheManager(client.cache); client.security.setSessionManager(client.sessions);
        return client;
    }

    private Subject login()
    {
        var subject = new Subject.Builder(first.security).buildSubject();
        subject.login(new UsernamePasswordToken("owned-session-user", "owned-password"));
        assertTrue(subject.isAuthenticated());
        first.dao.mutate(subject.getSession().getId(), s -> {
            s.setUserId(1L); s.setLoginName("owned-session-user"); s.setHost("127.0.0.1"); s.markAttributeChanged();
        });
        return subject;
    }

    private OnlineSession snapshot(Object id) { return (OnlineSession) first.dao.readSession(id.toString()); }
    private OnlineSession persisted(Object id)
    {
        SysUserOnline row = online.selectOnlineById(id.toString());
        return row == null ? null : (OnlineSession) new OnlineSessionFactory().createSession(row);
    }
    private void sync(Object id) { first.dao.syncToDb(snapshot(id)); first.dao.drain(); }
    private void assertLoggedOut(Object id)
    {
        assertNull(first.cache.getCache("shiro-activeSessionCache").get(id));
        assertNull(online.selectOnlineById(id.toString()));
        assertFalse(new Subject.Builder(second.security).sessionId(id.toString()).buildSubject().isAuthenticated());
    }

    @Test void staleRequestCannotRestoreLogoutOrQueueItsOldAuthentication()
    {
        var subject = login(); var id = subject.getSession().getId(); var stale = snapshot(id);
        subject.logout();
        assertThrows(InvalidSessionException.class, () -> first.dao.update(stale));
        first.dao.syncToDb(stale); first.dao.drain();
        assertLoggedOut(id);
    }

    @Test void queuedTaskRunsAfterLogoutWithoutReinsertingMysqlRow()
    {
        var subject = login(); var id = subject.getSession().getId();
        first.dao.syncToDb(snapshot(id)); assertEquals(1, first.dao.tasks.size());
        subject.logout(); first.dao.drain(); assertLoggedOut(id);
    }

    @Test void oldSnapshotCannotEraseKickoutAndDatabaseReceivesCurrentFlag()
    {
        var subject = login(); var id = subject.getSession().getId(); var stale = snapshot(id);
        second.sessions.setAttribute(new DefaultSessionKey(id), "kickout", true);
        assertThrows(SessionUpdateConflictException.class, () -> first.dao.update(stale));
        first.dao.syncToDb(stale); first.dao.drain();
        assertEquals(true, snapshot(id).getAttribute("kickout"));
        assertEquals(true, persisted(id).getAttribute("kickout"));
    }

    @Test void reversedSyncJobsPersistLatestAttributesAndKeepThrottleMetadata()
    {
        var subject = login(); var id = subject.getSession().getId();
        subject.getSession().setAttribute("revision", "old"); first.dao.syncToDb(snapshot(id));
        subject.getSession().setAttribute("revision", "new"); second.dao.syncToDb(snapshot(id));
        second.dao.drain(); first.dao.drain();
        assertEquals("new", persisted(id).getAttribute("revision"));
        assertFalse(snapshot(id).isAttributeChanged());
        first.dao.syncToDb(snapshot(id)); assertTrue(first.dao.tasks.isEmpty());
    }

    @Test void databaseRowLockMakesLogoutWaitForAlreadyRunningSync() throws Exception
    {
        var subject = login(); var id = subject.getSession().getId(); var stale = snapshot(id);
        first.dao.syncToDb(stale);
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        doAnswer(call -> { entered.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); return call.callRealMethod(); })
                .when(online).updateOnline(any());
        var pool = Executors.newFixedThreadPool(2);
        try
        {
            var syncing = pool.submit(first.dao::drain); assertTrue(entered.await(5, TimeUnit.SECONDS));
            var deleting = pool.submit(() -> second.dao.delete(stale));
            assertThrows(TimeoutException.class, () -> deleting.get(200, TimeUnit.MILLISECONDS));
            release.countDown(); syncing.get(5, TimeUnit.SECONDS); deleting.get(5, TimeUnit.SECONDS);
            assertLoggedOut(id);
        }
        finally { release.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test void databaseRowLockPreventsLateRecoveryFromUndoingLogout() throws Exception
    {
        var subject = login(); var id = subject.getSession().getId(); sync(id); var stale = snapshot(id);
        first.cache.getCache("shiro-activeSessionCache").remove(id);
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1); var once = new AtomicBoolean();
        doAnswer(call -> {
            Object row = call.callRealMethod();
            if (once.compareAndSet(false, true)) { entered.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); }
            return row;
        }).when(online).selectOnlineByIdForUpdate(id.toString());
        var pool = Executors.newFixedThreadPool(2);
        try
        {
            var recovery = pool.submit(() -> first.sessions.getSession(new DefaultSessionKey(id)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var deleting = pool.submit(() -> second.dao.delete(stale));
            assertThrows(TimeoutException.class, () -> deleting.get(200, TimeUnit.MILLISECONDS));
            release.countDown(); recovery.get(5, TimeUnit.SECONDS); deleting.get(5, TimeUnit.SECONDS);
            assertLoggedOut(id);
        }
        finally { release.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test void concurrentAttributeMutationsRetryWithoutLosingOtherAttributes() throws Exception
    {
        var subject = login(); var id = subject.getSession().getId(); var pool = Executors.newFixedThreadPool(4);
        try
        {
            var tasks = new ArrayList<Callable<Void>>();
            for (int i = 0; i < 24; i++)
            {
                int index = i; var client = i % 2 == 0 ? first : second;
                tasks.add(() -> { client.sessions.setAttribute(new DefaultSessionKey(id), "key-" + index, index); return null; });
            }
            for (var future : pool.invokeAll(tasks)) future.get();
            for (int i = 0; i < 24; i++) assertEquals(i, snapshot(id).getAttribute("key-" + i));
        }
        finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test void recoveryUsesNewCacheGenerationAndRejectsPreEvictionSnapshots()
    {
        var subject = login(); var id = subject.getSession().getId(); sync(id); var stale = snapshot(id);
        first.cache.getCache("shiro-activeSessionCache").remove(id);
        assertTrue(new Subject.Builder(second.security).sessionId(id).buildSubject().isAuthenticated());
        assertNotEquals(stale.getCacheToken(), snapshot(id).getCacheToken());
        assertThrows(SessionUpdateConflictException.class, () -> first.dao.update(stale));
    }

    @Test void failedDatabaseCommitDoesNotAcknowledgeDirtySession()
    {
        var subject = login(); var id = subject.getSession().getId(); sync(id);
        subject.getSession().setAttribute("uncommitted", "value");
        doAnswer(call -> { call.callRealMethod(); throw new IllegalStateException("owned transaction rollback"); }).when(online).updateOnline(any());
        first.dao.syncToDb(snapshot(id)); assertThrows(IllegalStateException.class, first.dao::drain);
        assertTrue(snapshot(id).isAttributeChanged()); assertNull(persisted(id).getAttribute("uncommitted"));
    }

    @Test void revocationRemainsClosedWhenDatabaseDeletionRollsBack()
    {
        var subject = login(); var id = subject.getSession().getId(); sync(id);
        doThrow(new IllegalStateException("owned deletion rollback")).when(online).deleteOnlineById(id.toString());
        assertThrows(IllegalStateException.class, () -> first.dao.delete(snapshot(id)));
        assertNotNull(online.selectOnlineById(id.toString()));
        first.cache.getCache("shiro-activeSessionCache").clear();
        assertThrows(RuntimeException.class, () -> second.sessions.getSession(new DefaultSessionKey(id)));
        assertNull(first.cache.getCache("shiro-activeSessionCache").get(id));
    }

    @Test void sessionChangedDuringDatabaseWriteRetainsDirtyFlagAndKickout()
    {
        var subject = login(); var id = subject.getSession().getId();
        doAnswer(call -> {
            second.sessions.setAttribute(new DefaultSessionKey(id), "kickout", true);
            return call.callRealMethod();
        }).when(online).updateOnline(any());
        sync(id);
        assertTrue(snapshot(id).isAttributeChanged()); assertEquals(true, snapshot(id).getAttribute("kickout"));
        doCallRealMethod().when(online).updateOnline(any()); sync(id);
        assertEquals(true, persisted(id).getAttribute("kickout"));
    }

    @Test void validationDoesNotDeleteLiveRedisSessionBecauseDatabaseTimestampIsOld()
    {
        var subject = login(); var id = subject.getSession().getId();
        jdbc.update("update " + TABLE + " set last_access_time=date_sub(now(), interval 1 hour) where sessionId=?", id.toString());
        try (var spring = mockStatic(SpringUtils.class))
        {
            spring.when(() -> SpringUtils.getBean(ISysUserOnlineService.class)).thenReturn(online);
            first.sessions.validateSessions();
        }
        assertNotNull(online.selectOnlineById(id.toString())); assertNotNull(snapshot(id));
    }

    @Test void adminForcedLogoutCannotBeUndoneByPendingSync()
    {
        var subject = login(); var id = subject.getSession().getId(); sync(id);
        subject.getSession().setAttribute("dirty", true); first.dao.syncToDb(snapshot(id));
        var controller = new SysUserOnlineController();
        ReflectionTestUtils.setField(controller, "userOnlineService", online);
        ReflectionTestUtils.setField(controller, "onlineSessionDAO", first.dao);
        try (var shiro = mockStatic(ShiroUtils.class); var spring = mockStatic(SpringUtils.class))
        {
            shiro.when(ShiroUtils::getSessionId).thenReturn("another-admin");
            spring.when(() -> SpringUtils.getBean(com.gas.common.core.cache.SessionRegistry.class)).thenReturn(first.cache);
            assertEquals(0, controller.batchForceLogout(id.toString()).get("code"));
        }
        first.dao.drain(); assertLoggedOut(id);
    }
}
