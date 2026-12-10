package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.apache.shiro.cache.CacheException;
import org.apache.shiro.session.mgt.ValidatingSessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.core.cache.SessionRegistry;
import com.gas.common.core.session.OnlineSession;
import com.gas.common.utils.spring.SpringUtils;
import com.gas.framework.shiro.cache.RedisShiroCacheManager;
import com.gas.framework.shiro.service.SysShiroService;
import com.gas.framework.shiro.session.OnlineSessionDAO;
import com.gas.framework.shiro.session.OnlineSessionFactory;
import com.gas.framework.shiro.web.session.*;
import com.gas.system.domain.SysUserOnline;
import com.gas.system.mapper.SysUserOnlineMapper;
import com.gas.system.service.ISysUserOnlineService;
import com.gas.system.service.impl.SysUserOnlineServiceImpl;

/** Offline production-path tests. JDBC/Redis are mocked; the periodic executor test uses real threads. */
class GasSessionCleanupTest {
    final StringRedisTemplate redis=mock(StringRedisTemplate.class);
    final RedisShiroCacheManager registry=new RedisShiroCacheManager(redis,"gas:test:session-cleanup",60_000,
            Duration.ofMinutes(1),Duration.ofMinutes(1),Duration.ofMinutes(1));

    @ParameterizedTest @NullAndEmptySource @ValueSource(strings={" ","\t\r\n"})
    void anonymousQueueRemovalDoesNotAccessRedis(String login){
        assertDoesNotThrow(()->registry.removeSession(login,"anonymous-id"));verifyNoInteractions(redis);
    }
    @Test void authenticatedQueueRemovalPreservesExactLoginAndSessionId(){
        registry.removeSession("real-user","session-1");
        String key="gas:test:session-cleanup:sys-userCache:"+Base64.getUrlEncoder().withoutPadding().encodeToString("real-user".getBytes(StandardCharsets.UTF_8));
        verify(redis).execute(any(RedisScript.class),eq(List.of(key)),eq("session-1"));
    }
    @Test void generalCacheKeyValidationIsStillStrict(){
        var cache=registry.getCache("sys-userCache");
        assertThrows(CacheException.class,()->cache.remove(null));assertThrows(CacheException.class,()->cache.remove(new Object()));verifyNoInteractions(redis);
    }
    @Test void authenticatedQueueFailureStillPropagatesToItsCaller(){
        doThrow(new RedisConnectionFailureException("fixture outage")).when(redis).execute(any(RedisScript.class),anyList(),any(Object[].class));
        assertThrows(RedisConnectionFailureException.class,()->registry.removeSession("real-user","session-1"));
    }

    static SysUserOnline row(String id,String login,boolean stopped){
        var s=new OnlineSession();s.setId(id);s.setTimeout(60_000);if(stopped)s.stop();
        var r=new SysUserOnline();r.setSessionId(id);r.setLoginName(login);r.setSession(s);return r;
    }
    static OnlineWebSessionManager manager(ISysUserOnlineService online){
        var service=new SysShiroService();ReflectionTestUtils.setField(service,"onlineService",online);
        ReflectionTestUtils.setField(service,"onlineSessionFactory",new OnlineSessionFactory());
        var dao=new OnlineSessionDAO();ReflectionTestUtils.setField(dao,"sysShiroService",service);
        var manager=new OnlineWebSessionManager();manager.setSessionDAO(dao);manager.setSessionValidationSchedulerEnabled(false);manager.setGlobalSessionTimeout(60_000);return manager;
    }
    class Fixture {
        final Map<String,SysUserOnline> rows=new LinkedHashMap<>();
        final SysUserOnlineMapper mapper=mock(SysUserOnlineMapper.class);
        final SysUserOnlineServiceImpl online=spy(new SysUserOnlineServiceImpl());
        final OnlineWebSessionManager manager;
        Fixture(SysUserOnline... candidates){
            for(var row:candidates)rows.put(row.getSessionId(),row);
            ReflectionTestUtils.setField(online,"userOnlineDao",mapper);
            when(mapper.selectOnlineByExpired(anyString())).thenAnswer(c->new ArrayList<>(rows.values()));
            when(mapper.selectOnlineById(anyString())).thenAnswer(c->rows.get(c.<String>getArgument(0)));
            doAnswer(c->rows.remove(c.<String>getArgument(0)) == null ? 0 : 1).when(mapper).deleteOnlineById(anyString());
            manager=manager(online);
        }
        void run(){
            try(var spring=mockStatic(SpringUtils.class)){
                spring.when(()->SpringUtils.getBean(ISysUserOnlineService.class)).thenReturn(online);
                spring.when(()->SpringUtils.getBean(SessionRegistry.class)).thenReturn(registry);
                manager.validateSessions();
            }
        }
    }
    @ParameterizedTest @NullAndEmptySource @ValueSource(strings={" ","\t"})
    void anonymousStoppedSessionIsDeletedAndLaterCandidatesStillRun(String login){
        var f=new Fixture(row("anon",login,true),row("expired-user","user",true),row("active","user",false));
        assertDoesNotThrow(f::run);assertEquals(Set.of("active"),f.rows.keySet());
        verify(f.online).batchDeleteOnline(List.of("anon","expired-user"));
        verify(f.mapper).deleteOnlineById("anon");verify(f.mapper).deleteOnlineById("expired-user");verify(f.mapper,never()).deleteOnlineById("active");
        verify(redis,times(1)).execute(any(RedisScript.class),anyList(),eq("expired-user"));
    }
    @Test void queueFailureCannotPreventDeletingInvalidSessionsOrScanningOthers(){
        var f=new Fixture(row("first","user",true),row("second",null,true),row("active","user",false));
        doThrow(new RedisConnectionFailureException("fixture queue outage")).when(redis).execute(any(RedisScript.class),anyList(),any(Object[].class));
        assertDoesNotThrow(f::run);assertEquals(Set.of("active"),f.rows.keySet());verify(f.online).batchDeleteOnline(List.of("first","second"));
    }
    @Test void failedSessionReadIsNotTreatedAsExpiredAndCanBeRetried(){
        var f=new Fixture(row("unreadable","user",false),row("stopped",null,true));
        when(f.mapper.selectOnlineById("unreadable")).thenThrow(new DataAccessResourceFailureException("fixture read outage"));
        assertDoesNotThrow(f::run);assertEquals(Set.of("unreadable"),f.rows.keySet());
        verify(f.mapper,never()).deleteOnlineById("unreadable");verify(f.online).batchDeleteOnline(List.of("stopped"));
        doAnswer(c->f.rows.get("unreadable")).when(f.mapper).selectOnlineById("unreadable");
        assertDoesNotThrow(f::run);assertEquals(Set.of("unreadable"),f.rows.keySet());
    }
    @Test void failedSessionDeletionKeepsItsPersistenceRowForRetry(){
        var f=new Fixture(row("failed-delete","user",true),row("other",null,true));
        doThrow(new DataAccessResourceFailureException("fixture delete outage")).when(f.mapper).deleteOnlineById("failed-delete");
        assertDoesNotThrow(f::run);assertEquals(Set.of("failed-delete"),f.rows.keySet());
        verify(f.online).batchDeleteOnline(List.of("other"));verify(f.online,never()).removeUserCache("user","failed-delete");
    }

    SpringSessionValidationScheduler scheduler(ScheduledExecutorService executor,ValidatingSessionManager manager){
        var scheduler=new SpringSessionValidationScheduler();ReflectionTestUtils.setField(scheduler,"executorService",executor);
        ReflectionTestUtils.setField(scheduler,"sessionManager",manager);scheduler.setSessionValidationInterval(10);return scheduler;
    }
    @Test void aThrownValidationErrorDoesNotCancelFuturePeriodicExecutions() throws Exception {
        var delegate=Executors.newSingleThreadScheduledExecutor();var executor=mock(ScheduledExecutorService.class);
        var manager=mock(ValidatingSessionManager.class);var calls=new AtomicInteger();var laterRuns=new CountDownLatch(2);
        var future=new AtomicReference<ScheduledFuture<?>>();
        doAnswer(c->{if(calls.incrementAndGet()==1)throw new DataAccessResourceFailureException("fixture scan outage");laterRuns.countDown();return null;}).when(manager).validateSessions();
        // Run the production Runnable on a real periodic executor, only shortening wall-clock delays for the test.
        when(executor.scheduleAtFixedRate(any(Runnable.class),eq(1000L),eq(600000L),eq(TimeUnit.MILLISECONDS))).thenAnswer(c->{
            var task=delegate.scheduleAtFixedRate(c.getArgument(0),0,10,TimeUnit.MILLISECONDS);future.set(task);return task;
        });
        try {
            var scheduler=scheduler(executor,manager);scheduler.enableSessionValidation();assertTrue(scheduler.isEnabled());
            assertTrue(laterRuns.await(5,TimeUnit.SECONDS),"must execute again after the first failure");
            assertTrue(calls.get()>=3);assertNotNull(future.get());assertFalse(future.get().isDone());
        } finally {delegate.shutdownNow();assertTrue(delegate.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void schedulingRejectionDoesNotLeaveAnEnabledFlagWithoutATask(){
        var executor=mock(ScheduledExecutorService.class);
        when(executor.scheduleAtFixedRate(any(Runnable.class),anyLong(),anyLong(),any())).thenThrow(new RejectedExecutionException("fixture shutdown"));
        var scheduler=scheduler(executor,mock(ValidatingSessionManager.class));assertDoesNotThrow(scheduler::enableSessionValidation);assertFalse(scheduler.isEnabled());
    }
}
