package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.*;
import org.apache.shiro.session.Session;
import org.apache.shiro.session.InvalidSessionException;
import org.apache.shiro.session.mgt.SimpleSession;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.service.RefundAdminAuthorizer;
import com.ruoyi.web.controller.gas.RefundAdminSessionGuard;

/** In-memory session / mocked Subject: no live cookie, HTTP, authentication or database proof. */
class GasM4RefundAdminSessionTest {
    final Subject subject=mock(Subject.class);
    final RefundAdminAuthorizer authorizer=mock(RefundAdminAuthorizer.class);
    final RefundAdminSessionGuard guard=new RefundAdminSessionGuard(authorizer);
    final SysUser user=new SysUser();
    final SimpleSession session=new SimpleSession();
    @BeforeEach void setup(){
        user.setUserId(40L);session.setId("fixture-session-a");ThreadContext.bind(subject);
        when(subject.isAuthenticated()).thenReturn(true);when(subject.getPrincipal()).thenReturn(user);
        when(subject.getSession(false)).thenReturn(session);
        when(authorizer.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(40,20L));
    }
    @AfterEach void clear(){ThreadContext.unbindSubject();}
    @Test void issueIsStableWithinSameAuthenticatedSession(){var first=guard.issue();var second=guard.issue();assertEquals(first,second);assertEquals(40,first.actorId());assertTrue(first.csrfToken().matches("[0-9a-f]{32}"));guard.requireBound(first.actorId(),first.csrfToken());verify(authorizer,times(2)).requireCurrent();}
    @Test void normalContextStringDoesNotRevealNonce(){var context=guard.issue();assertFalse(context.toString().contains(context.csrfToken()));assertEquals("RefundAdminContext[redacted]",context.toString());}
    @Test void wrongNonceCannotPass(){guard.issue();assertThrows(ServiceException.class,()->guard.requireBound(40,"0".repeat(32)));}
    @Test void missingOrMalformedNonceIsRejected(){for(String value:new String[]{null,"","short","A".repeat(32)})assertThrows(ServiceException.class,()->guard.requireBound(40,value));assertTrue(session.getAttributeKeys().isEmpty());}
    @Test void validationDoesNotBootstrapMissingBinding(){assertThrows(ServiceException.class,()->guard.requireBound(40,"a".repeat(32)));assertTrue(session.getAttributeKeys().isEmpty());verifyNoInteractions(authorizer);}
    @Test void expectedActorIsOnlyAMismatchCheck(){var context=guard.issue();assertThrows(ServiceException.class,()->guard.requireBound(41,context.csrfToken()));assertThrows(ServiceException.class,()->guard.requireBound(0,context.csrfToken()));}
    @Test void switchedAccountCannotReuseOldContextOrIssueOverIt(){var context=guard.issue();user.setUserId(41L);when(authorizer.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(41,20L));assertThrows(ServiceException.class,()->guard.requireBound(40,context.csrfToken()));assertThrows(ServiceException.class,()->guard.requireBound(41,context.csrfToken()));assertThrows(ServiceException.class,guard::issue);}
    @Test void sameAccountNewSessionCannotReuseOldContext(){var old=guard.issue();SimpleSession next=new SimpleSession();next.setId("fixture-session-b");when(subject.getSession(false)).thenReturn(next);assertThrows(ServiceException.class,()->guard.requireBound(40,old.csrfToken()));var current=guard.issue();assertNotEquals(old.csrfToken(),current.csrfToken());guard.requireBound(40,current.csrfToken());assertThrows(ServiceException.class,()->guard.requireBound(40,old.csrfToken()));}
    @Test void unauthenticatedOrRememberedOnlyCannotUseExistingBinding(){var context=guard.issue();when(subject.isAuthenticated()).thenReturn(false);when(subject.isRemembered()).thenReturn(true);assertThrows(ServiceException.class,()->guard.requireBound(40,context.csrfToken()));assertThrows(ServiceException.class,guard::issue);}
    @Test void noSessionIsCreatedForThisOperation(){when(subject.getSession(false)).thenReturn(null);assertThrows(ServiceException.class,guard::issue);assertThrows(ServiceException.class,()->guard.requireBound(40,"a".repeat(32)));verify(subject,never()).getSession();verify(subject,never()).getSession(true);}
    @Test void permissionFailureCannotMintBinding(){when(authorizer.requireCurrent()).thenThrow(new ServiceException("fixture denied"));assertThrows(ServiceException.class,guard::issue);assertTrue(session.getAttributeKeys().isEmpty());verify(subject,never()).getSession(true);}
    @Test void changedPrincipalBetweenPermissionAndSessionCheckCannotMintBinding(){when(authorizer.requireCurrent()).thenAnswer(call->{user.setUserId(41L);return new RefundAdminAuthorizer.Authorization(40,20L);});assertThrows(ServiceException.class,guard::issue);assertTrue(session.getAttributeKeys().isEmpty());}
    @Test void corruptSessionBindingIsNotOverwritten(){guard.issue();Object attribute=session.getAttributeKeys().iterator().next();session.setAttribute(attribute,"corrupt-fixture");assertThrows(ServiceException.class,guard::issue);assertEquals("corrupt-fixture",session.getAttribute(attribute));}
    @Test void malformedTypedBindingIsRejectedWithoutOverwrite() throws Exception {
        var context=guard.issue();Object key=session.getAttributeKeys().iterator().next();
        var constructor=session.getAttribute(key).getClass().getDeclaredConstructor(long.class,String.class,String.class);constructor.setAccessible(true);
        Object corrupt=constructor.newInstance(40L,null,null);session.setAttribute(key,corrupt);
        assertThrows(ServiceException.class,guard::issue);assertThrows(ServiceException.class,()->guard.requireBound(40,context.csrfToken()));
        assertSame(corrupt,session.getAttribute(key));
    }
    @Test void bindingSupportsJavaSerializationWithoutChangingContext() throws Exception {
        var context=guard.issue();Object key=session.getAttributeKeys().iterator().next();
        var bytes=new java.io.ByteArrayOutputStream();
        try(var out=new java.io.ObjectOutputStream(bytes)){out.writeObject(session.getAttribute(key));}
        try(var in=new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))){session.setAttribute(key,in.readObject());}
        assertEquals(context,guard.issue());guard.requireBound(40,context.csrfToken());
    }
    @Test void silentSessionWriteLossDoesNotReturnContext(){Session broken=mock(Session.class);when(subject.getSession(false)).thenReturn(broken);assertThrows(ServiceException.class,guard::issue);}
    private com.ruoyi.common.core.domain.AjaxResult login() {
        var body=new com.ruoyi.common.core.domain.model.LoginBody();body.setUsername("fixture-operator");
        return new com.ruoyi.web.controller.system.SysLoginController().ajaxLogin(body);
    }
    @Test void successfulLoginInvalidatesContextEvenWhenSessionIdIsReused(){var old=guard.issue();assertEquals(0,login().get("code"));assertThrows(ServiceException.class,()->guard.requireBound(40,old.csrfToken()));var next=guard.issue();assertNotEquals(old.csrfToken(),next.csrfToken());guard.requireBound(40,next.csrfToken());}
    @Test void authenticationAccountRoundTripCannotReviveOldContext(){
        var old=guard.issue();
        doAnswer(call->{user.setUserId(41L);return null;}).when(subject).login(any());
        assertEquals(0,login().get("code"));when(authorizer.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(41,20L));guard.issue();
        doAnswer(call->{user.setUserId(40L);return null;}).when(subject).login(any());
        assertEquals(0,login().get("code"));when(authorizer.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(40,20L));
        var current=guard.issue();assertNotEquals(old.csrfToken(),current.csrfToken());assertThrows(ServiceException.class,()->guard.requireBound(40,old.csrfToken()));
    }
    @Test void failedAuthenticationDoesNotPretendAccountChanged(){var current=guard.issue();doThrow(new org.apache.shiro.authc.AuthenticationException("fixture login rejected")).when(subject).login(any());assertEquals(500,login().get("code"));guard.requireBound(40,current.csrfToken());}
    @Test void failedPostLoginInvalidationCannotReportLoginSuccess(){Session broken=mock(Session.class);when(broken.getAttribute(any())).thenReturn("unchanged-fixture");when(subject.getSession(false)).thenReturn(broken);var result=login();assertEquals(500,result.get("code"));assertEquals("登录后的退款会话校验失败，请重新登录",result.get("msg"));verify(subject).logout();}
    private record Running<T>(Thread thread,java.util.concurrent.FutureTask<T> task) {}
    private <T> Running<T> start(java.util.concurrent.Callable<T> action) {
        var task=new java.util.concurrent.FutureTask<T>(()->{ThreadContext.bind(subject);try{return action.call();}finally{ThreadContext.unbindSubject();}});
        Thread thread=new Thread(task,"refund-session-fixture");thread.start();return new Running<>(thread,task);
    }
    private static void await(java.util.concurrent.CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5,java.util.concurrent.TimeUnit.SECONDS),"fixture barrier timed out");
    }
    @Test void bootstrapCapturedBeforeAuthorizationCannotCrossSuccessfulAuthentication() throws Exception {
        for(int iteration=0;iteration<2;iteration++) {
            var entered=new java.util.concurrent.CountDownLatch(1);var resume=new java.util.concurrent.CountDownLatch(1);
            when(authorizer.requireCurrent()).thenAnswer(call->{entered.countDown();await(resume);return new RefundAdminAuthorizer.Authorization(40,20L);});
            var old=start(guard::issue);
            try {
                await(entered);assertEquals(0,login().get("code"));resume.countDown();
                var failure=assertThrows(java.util.concurrent.ExecutionException.class,()->old.task().get(5,java.util.concurrent.TimeUnit.SECONDS));
                assertInstanceOf(ServiceException.class,failure.getCause());
                assertEquals("后台认证已变化，请重新加载",failure.getCause().getMessage());
                assertNull(session.getAttribute(RefundAdminSessionGuard.class.getName()+".binding"));
            } finally {resume.countDown();old.thread().join(5000);assertFalse(old.thread().isAlive());}
        }
        when(authorizer.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(40,20L));
        var fresh=guard.issue();guard.requireBound(40,fresh.csrfToken());verify(subject,never()).logout();
    }
    @Test void legitimateIssueCannotInterleaveRemovalAndConfirmationOrCauseLogout() throws Exception {
        guard.issue();SimpleSession shared=spy(session);when(subject.getSession(false)).thenReturn(shared);
        var removed=new java.util.concurrent.CountDownLatch(1);var confirm=new java.util.concurrent.CountDownLatch(1);
        doAnswer(call->{Object result=call.callRealMethod();removed.countDown();await(confirm);return result;})
                .when(shared).removeAttribute(RefundAdminSessionGuard.class.getName()+".binding");
        var authentication=start(this::login);Running<RefundAdminSessionGuard.Context> issuance=null;
        try {
            await(removed);
            // A distinct guard instance must still share the login coordinator.
            issuance=start(new RefundAdminSessionGuard(authorizer)::issue);
            var threads=java.lang.management.ManagementFactory.getThreadMXBean();long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            boolean settled=false;
            while(System.nanoTime()<deadline) {
                if(issuance.task().isDone()){settled=true;break;}
                var info=threads.getThreadInfo(issuance.thread().getId());
                if(info!=null && info.getThreadState()==Thread.State.BLOCKED && info.getLockOwnerId()==authentication.thread().getId()){settled=true;break;}
                Thread.yield();
            }
            assertTrue(settled,"issue neither completed nor reached the login monitor");
            confirm.countDown();assertEquals(0,authentication.task().get(5,java.util.concurrent.TimeUnit.SECONDS).get("code"));
            var context=issuance.task().get(5,java.util.concurrent.TimeUnit.SECONDS);guard.requireBound(40,context.csrfToken());verify(subject,never()).logout();
        } finally {
            confirm.countDown();authentication.thread().join(5000);assertFalse(authentication.thread().isAlive());
            if(issuance!=null){issuance.thread().join(5000);assertFalse(issuance.thread().isAlive());}
        }
    }
    @Test void sessionIdIsCapturedByValueBeforeAuthorization() {
        when(authorizer.requireCurrent()).thenAnswer(call->{session.setId("fixture-session-replaced");return new RefundAdminAuthorizer.Authorization(40,20L);});
        assertThrows(ServiceException.class,guard::issue);assertTrue(session.getAttributeKeys().isEmpty());
    }
    @Test void oldBindingCannotBeAcceptedAfterEpochChangesEvenIfWrittenBack() {
        var old=guard.issue();String key=RefundAdminSessionGuard.class.getName()+".binding";Object stale=session.getAttribute(key);
        assertEquals(0,login().get("code"));session.setAttribute(key,stale);
        assertThrows(ServiceException.class,()->guard.requireBound(40,old.csrfToken()));assertThrows(ServiceException.class,guard::issue);
        assertSame(stale,session.getAttribute(key));
    }
    @Test void expiredSessionExceptionIsSanitized(){when(subject.getSession(false)).thenThrow(new InvalidSessionException("fixture private session diagnostic"));ServiceException failure=assertThrows(ServiceException.class,guard::issue);assertEquals("后台会话已失效，请重新登录",failure.getMessage());assertNull(failure.getCause());}
}
