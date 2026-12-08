package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.identity.*;
import com.ruoyi.gas.service.IWxApiService;
import static com.ruoyi.gas.identity.H5Identity.*;

@EnabledIfEnvironmentVariable(named="GAS_ALLOW_H5_IDENTITY_U2",matches="true")
@SpringBootTest(classes=GasH5IdentityU2DatabaseTest.Context.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class GasH5IdentityU2DatabaseTest {
    @Configuration(proxyBeanMethods=false) static class Context {}
    @Autowired Environment env;
    H5IdentityU2Fixture f;H5IdentityRepository repo;H5IdentityAdminService service;H5IdentitySessions sessions;
    H5IdentityAuthorizer auth;TransactionTemplate tx;IWxApiService wx;
    @BeforeEach void setup()throws Exception {
        f=new H5IdentityU2Fixture(env);repo=new H5IdentityRepository(f.source);
        auth=mock(H5IdentityAuthorizer.class);when(auth.require(any(String[].class))).thenReturn(new Authorization(1,"root",null));
        var gate=new H5IdentityGate(repo,true);var manager=new DataSourceTransactionManager(f.source);tx=new TransactionTemplate(manager);
        service=proxy(new H5IdentityAdminService(repo,auth,gate),manager);
        wx=mock(IWxApiService.class);sessions=proxy(new H5IdentitySessions(repo,gate,wx),manager);
    }
    @SuppressWarnings("unchecked") static <T>T proxy(T bean,DataSourceTransactionManager manager){
        ProxyFactory factory=new ProxyFactory(bean);factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(manager,new AnnotationTransactionAttributeSource()));return (T)factory.getProxy();
    }
    @AfterEach void cleanup()throws Exception {if(f!=null)f.close();}
    Command command(long id,long v,String action,Long station,String role){return new Command(id,v,action,station,role,"U2 owned fixture",UUID.randomUUID().toString());}
    Receipt change(Command c){return service.change(c,1);}
    @Test void bindReplayAndConflictingVersionKeepOneIdentityAndAudit(){
        f.member(71,true);Command c=command(71,1,"BIND",1L,"STAFF");
        assertEquals("2",change(c).version());assertTrue(change(c).replayed());
        assertThrows(Rejected.class,()->change(command(71,1,"REBIND",2L,"STATION_ADMIN")));
        assertEquals(1L,f.jdbc.queryForObject("select count(*) from gas_h5_identity_binding",Long.class));
        assertEquals(1,service.audits(71,1,20).size());
        assertEquals("139****0071",service.detail(71).user().phone());
    }
    @Test void missingPhoneDisabledStationAndScopeCannotBind(){
        f.member(72,false);assertThrows(Rejected.class,()->change(command(72,1,"BIND",1L,"STAFF")));
        f.member(73,true);f.jdbc.update("update gas_station set status='1' where station_id=2");
        assertThrows(Rejected.class,()->change(command(73,1,"BIND",2L,"STAFF")));
        when(auth.require(any(String[].class))).thenReturn(new Authorization(1,"scoped",1L));
        assertThrows(ServiceException.class,()->service.detail(73));
        assertThrows(Rejected.class,()->change(command(73,1,"BIND",1L,"STAFF")));
        assertEquals(0,service.list(Map.of(),1,20).total());
    }
    @Test void scopeIncludesBothOldAndNewStationAndNeverUnboundPool(){
        f.member(74,true);f.member(75,true);change(command(74,1,"BIND",1L,"STAFF"));change(command(75,1,"BIND",2L,"STAFF"));
        when(auth.require(any(String[].class))).thenReturn(new Authorization(1,"scoped",1L));
        assertEquals(1,service.list(Map.of(),1,20).total());
        assertThrows(ServiceException.class,()->service.detail(75));
        assertThrows(Rejected.class,()->change(command(74,2,"REBIND",2L,"STATION_ADMIN")));
        Command unbind=command(74,2,"UNBIND",null,null);change(unbind);
        assertTrue(change(unbind).replayed()); // Scope disappears after unbind, original receipt remains correlatable.
        assertThrows(ServiceException.class,()->service.detail(74));
    }
    @Test void disableEnableInvalidatesOldSessionsAndPreservesHistory(){
        f.member(76,true);change(command(76,1,"BIND",1L,"STAFF"));
        assertEquals("STAFF",sessions.refresh(76,2).role());
        change(command(76,2,"DISABLE",null,null));assertThrows(ServiceException.class,()->sessions.refresh(76,2));
        change(command(76,3,"ENABLE",null,null));assertThrows(ServiceException.class,()->sessions.refresh(76,2));
        assertEquals(4,sessions.refresh(76,4).version());assertEquals(3,service.audits(76,1,20).size());
        assertEquals(1L,f.jdbc.queryForObject("select count(*) from gas_h5_identity_binding",Long.class));
    }
    @Test void activeShiftBlocksRoleChangesButNotEmergencyDisable(){
        f.member(77,true);change(command(77,1,"BIND",1L,"STAFF"));
        Binding b=repo.binding(77,false);
        f.jdbc.update("insert into gas_shift(shift_id,station_id,user_id,staff_name,started_at,active_flag,h5_member_id,h5_binding_id,h5_auth_version) values(1,1,null,'员工',now(),1,77,?,2)",b.id());
        assertThrows(Rejected.class,()->change(command(77,2,"UNBIND",null,null)));
        assertThrows(Rejected.class,()->change(command(77,2,"REBIND",2L,"STAFF")));
        change(command(77,2,"DISABLE",null,null));assertEquals(1,repo.activeShifts(77));
    }
    @Test void auditFailureRollsBackBindingVersionAndInvalidation(){
        f.member(78,true);
        H5IdentityRepository failing=spy(repo);doThrow(new ServiceException("injected audit failure")).when(failing).audit(any(),any(),anyString(),anyString(),anyString(),anyLong());
        var manager=new DataSourceTransactionManager(f.source);
        var broken=proxy(new H5IdentityAdminService(failing,auth,new H5IdentityGate(failing,true)),manager);
        assertThrows(Rejected.class,()->broken.change(command(78,1,"BIND",1L,"STAFF"),1));
        assertNull(repo.binding(78,false));assertEquals(1,repo.member(78,false).version());
        assertEquals(0,service.audits(78,1,20).size());
    }
    @Test void concurrentBindingsSerializeOneWinner()throws Exception {
        f.member(79,true);var start=new CountDownLatch(1);ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> results=new ArrayList<>();
            for(long station:List.of(1L,2L))results.add(pool.submit(()->{start.await();try{change(command(79,1,"BIND",station,"STAFF"));return true;}catch(Rejected conflict){return false;}}));
            start.countDown();int wins=0;for(var r:results)if(r.get(10,TimeUnit.SECONDS))wins++;
            assertEquals(1,wins);assertEquals(2,repo.member(79,false).version());assertEquals(1,service.audits(79,1,20).size());
        }finally{pool.shutdownNow();assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS));}
    }
    @Test void transactionLockPreventsDisablePassingInFlightWork()throws Exception {
        f.member(80,true);change(command(80,1,"BIND",1L,"STAFF"));
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var disableStarted=new CountDownLatch(1);ExecutorService pool=Executors.newFixedThreadPool(2);
        try {
            var work=pool.submit(()->tx.execute(s->{var p=sessions.lockWork(80,2,"STAFF",1L);entered.countDown();try{assertTrue(release.await(8,TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}return p;}));
            assertTrue(entered.await(8,TimeUnit.SECONDS));
            var disable=pool.submit(()->{disableStarted.countDown();return change(command(80,2,"DISABLE",null,null));});
            assertTrue(disableStarted.await(8,TimeUnit.SECONDS));assertThrows(TimeoutException.class,()->disable.get(250,TimeUnit.MILLISECONDS));
            release.countDown();assertEquals(80,work.get(8,TimeUnit.SECONDS).memberId());disable.get(8,TimeUnit.SECONDS);
            assertThrows(ServiceException.class,()->tx.execute(s->sessions.lockWork(80,2,"STAFF",1L)));
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(20,TimeUnit.SECONDS));}
    }
    @Test void loginUsesIndependentMemberAndRequiresActiveGate(){
        when(wx.getOpenidByCode("owned")).thenReturn("u2-new-openid");
        var first=sessions.loginByCode("owned");var again=sessions.loginByCode("owned");
        assertEquals(first.memberId(),again.memberId());assertEquals("MEMBER",first.role());assertFalse(first.phoneBound());
        f.jdbc.update("update gas_h5_identity_migration set stage='READ_ONLY'");
        assertThrows(ServiceException.class,()->sessions.refresh(first.memberId(),1));
        assertThrows(ServiceException.class,()->service.list(Map.of(),1,20));
    }
    @Test void filterValidationIdempotencyPayloadAndActorMismatch(){
        f.member(81,true);Command c=command(81,1,"BIND",1L,"STAFF");change(c);
        assertThrows(ServiceException.class,()->change(new Command(81,1,"BIND",2L,"STAFF",c.reason(),c.requestId())));
        assertThrows(ServiceException.class,()->service.change(command(81,2,"UNBIND",null,null),999));
        assertThrows(ServiceException.class,()->service.list(Map.of("phone","139"),1,20));
        assertThrows(ServiceException.class,()->service.list(Map.of(),1,101));
        assertEquals(1,service.list(Map.of("phone","13900000081","role","STAFF"),1,20).total());
    }
    @Test void invalidationSeparatesLegacyIdsAndReviewedMappingBlocksHandover(){
        f.member(82,true);change(command(82,1,"BIND",1L,"STAFF"));Binding b=repo.binding(82,false);
        f.jdbc.update("insert into gas_redeem_verification(verification_id,order_id,station_id,staff_id,shift_id,token_id,token_digest,state_log_id,verification_status,verified_at,expires_at,h5_member_id,h5_binding_id,h5_auth_version) values(repeat('a',32),1,1,null,1,1,repeat('a',64),0,'ACTIVE',now(6),date_add(now(6),interval 30 minute),82,?,2)",b.id());
        f.jdbc.update("insert into gas_redeem_verification(verification_id,order_id,station_id,staff_id,shift_id,token_id,token_digest,state_log_id,verification_status,verified_at,expires_at) values(repeat('b',32),2,1,82,2,2,repeat('b',64),0,'ACTIVE',now(6),date_add(now(6),interval 30 minute))");
        change(command(82,2,"DISABLE",null,null));
        assertEquals("INVALIDATED",f.jdbc.queryForObject("select verification_status from gas_redeem_verification where h5_member_id=82",String.class));
        assertEquals("ACTIVE",f.jdbc.queryForObject("select verification_status from gas_redeem_verification where staff_id=82",String.class));
        change(command(82,3,"ENABLE",null,null));
        f.jdbc.update("insert into gas_h5_legacy_staff_map(legacy_user_id,legacy_binding_id,member_id,mapping_status,evidence_hash,verified_by,verified_at,reason) values(82,1,82,'VERIFIED',repeat('a',64),1,now(6),'owned mapping')");
        f.jdbc.update("insert into gas_shift(station_id,user_id,staff_name,started_at,active_flag) values(1,82,'legacy employee',now(),1)");
        assertThrows(Rejected.class,()->change(command(82,4,"UNBIND",null,null)));
        change(command(82,4,"DISABLE",null,null));
        assertEquals("INVALIDATED",f.jdbc.queryForObject("select verification_status from gas_redeem_verification where staff_id=82",String.class));
    }
}
