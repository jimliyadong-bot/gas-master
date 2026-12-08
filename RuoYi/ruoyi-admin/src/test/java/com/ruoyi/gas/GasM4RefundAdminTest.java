package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.ruoyi.common.core.domain.entity.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.mapper.GasStationMapper;
import com.ruoyi.gas.service.RefundAdminAuthorizer;
import com.ruoyi.gas.pay.PaymentRouteSnapshot;
import com.ruoyi.system.service.*;
import com.ruoyi.web.controller.gas.ShiroRefundAdminAuthorizer;

/** Pure authorization/intent tests: mocked Subject/DAO and transaction flags, not a real login or DB. */
class GasM4RefundAdminTest {
    final GasM4RefundApplicationTest f=new GasM4RefundApplicationTest();
    final RefundAdminAuthorizer authorizer=mock(RefundAdminAuthorizer.class);
    @BeforeEach void setup(){f.setup();ReflectionTestUtils.setField(f.service,"adminAuthorizer",authorizer);when(authorizer.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(40,20L));}
    @AfterEach void clear(){try{f.clear();}finally{ThreadContext.unbindSubject();}}
    com.ruoyi.gas.service.impl.RefundApplicationService.Receipt apply(){return f.service.applyAdmin("ORDER-1",f.key,"退款");}
    GasRefund previous(){var row=GasRefund.intent(PaymentRouteSnapshot.refundRequest(f.payment,f.merchant,"MOCK","RF-ADMIN","退款"),f.key,"ADMIN",40,30,10,20,"admin:40");row.setRefundId(9L);return row;}
    @Test void adminActorIsDistinctFromBeneficiaryAndNoMemberImpersonation(){apply();verify(f.refunds).insertIntent(argThat(r->"ADMIN".equals(r.getSource()) && r.getActorId()==40L && r.getMemberId()==30L && "admin:40".equals(r.getOperator())));verify(f.logs).insertLog(argThat(l->"ADMIN".equals(l.getOperatorType()) && "admin:40".equals(l.getOperator())));verifyNoInteractions(f.members);}
    @Test void authorizationCompletesBeforeOrderLockAndOriginalMoneyFactsAreReused(){assertEquals("REFUNDING",apply().orderStatus());var sequence=inOrder(authorizer,f.orders,f.refunds);sequence.verify(authorizer).requireCurrent();sequence.verify(f.orders).selectOrderByNoForUpdate("ORDER-1");sequence.verify(f.refunds).lockRequest("ADMIN",40L,f.key);verify(f.inventory).hold(1L,2L);verify(f.refunds).insertIntent(argThat(r->r.toRequest().refundAmountFen()==8800 && r.getTxnId()==2L));}
    @Test void wrongStationDeniedBeforeIdempotencyAndPaymentReads(){when(authorizer.requireCurrent()).thenReturn(new RefundAdminAuthorizer.Authorization(40,99L));assertThrows(ServiceException.class,this::apply);verifyNoInteractions(f.refunds,f.payments,f.inventory);}
    @Test void missingAuthorizationProviderFailsClosed(){ReflectionTestUtils.setField(f.service,"adminAuthorizer",null);assertThrows(ServiceException.class,this::apply);verifyNoInteractions(f.orders,f.refunds);}
    @Test void revokedPermissionCannotReplayAnOldRequest(){when(authorizer.requireCurrent()).thenThrow(new ServiceException("fixture revoked"));assertThrows(ServiceException.class,this::apply);verifyNoInteractions(f.orders,f.refunds);}
    @Test void adminReplayUsesOwnNamespaceAndDoesNotRepeatEffects(){when(f.refunds.lockRequest("ADMIN",40L,f.key)).thenReturn(previous());f.order.setStatus("REFUNDING");assertEquals("RF-ADMIN",apply().refundNo());verify(f.refunds,never()).lockRequest(eq("CUSTOMER"),anyLong(),any());verifyNoInteractions(f.members,f.payments,f.inventory,f.logs);}
    @Test void customerRowCannotBeAcceptedAsAdminReplay(){when(f.refunds.lockRequest("ADMIN",40L,f.key)).thenReturn(f.previous());assertThrows(IllegalArgumentException.class,this::apply);verify(f.refunds,never()).insertIntent(any());}
    @Test void adminCannotBypassCustomerActiveRefundWithAnotherKey(){when(f.refunds.lockOrderHistory(1)).thenReturn(List.of(f.previous()));assertThrows(ServiceException.class,this::apply);verifyNoInteractions(f.payments);}
    @Test void adminCannotRefundCompletedOrders(){f.order.setStatus("COMPLETED");assertThrows(ServiceException.class,this::apply);verify(f.refunds,never()).insertIntent(any());}
    @Test void adminResourceFailureEscapesForRollback(){doThrow(new ServiceException("fixture hold failure")).when(f.inventory).hold(1L,2L);assertThrows(ServiceException.class,this::apply);}
    @Test void adminOriginalRouteMutationStillBlocked(){f.merchant.setMerchantNo("CHANGED");assertThrows(ServiceException.class,this::apply);verify(f.refunds,never()).insertIntent(any());}

    class AuthFixture {
        final Subject subject=mock(Subject.class);
        final ISysUserService users=mock(ISysUserService.class);
        final ISysMenuService menus=mock(ISysMenuService.class);
        final GasStationMapper stations=mock(GasStationMapper.class);
        final com.ruoyi.system.mapper.SysRoleMapper roles=mock(com.ruoyi.system.mapper.SysRoleMapper.class);
        final ShiroRefundAdminAuthorizer service=new ShiroRefundAdminAuthorizer(users,menus,stations,roles);
        final SysUser session=new SysUser(),fresh=new SysUser();final SysRole role=new SysRole();
        AuthFixture(){
            TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            session.setUserId(40L);fresh.setUserId(40L);fresh.setStatus("0");fresh.setDelFlag("0");fresh.setDeptId(50L);
            role.setRoleId(5L);role.setStatus("0");role.setDelFlag("0");role.setDataScope("3");fresh.setRoles(List.of(role));
            when(roles.selectRolesByUserId(40L)).thenAnswer(call->fresh.getRoles());
            when(subject.isAuthenticated()).thenReturn(true);when(subject.getPrincipal()).thenReturn(session);ThreadContext.bind(subject);
            when(users.selectUserById(40L)).thenReturn(fresh);when(menus.selectPermsByRoleId(5L)).thenReturn(Set.of(ShiroRefundAdminAuthorizer.PERMISSION));
            GasStation station=new GasStation();station.setStationId(20L);station.setDeptId(50L);when(stations.selectStationByDeptId(50L)).thenReturn(station);
        }
    }
    @Test void authenticatedOwnDepartmentUsesFreshMapping(){var a=new AuthFixture();var grant=a.service.requireCurrent();assertEquals(40,grant.userId());assertEquals(20L,grant.stationId());grant.requireStation(20L);assertThrows(ServiceException.class,()->grant.requireStation(21L));verify(a.subject,never()).isPermitted(anyString());}
    @Test void rememberedButNotAuthenticatedIsRejected(){var a=new AuthFixture();when(a.subject.isAuthenticated()).thenReturn(false);when(a.subject.isRemembered()).thenReturn(true);assertThrows(ServiceException.class,a.service::requireCurrent);verifyNoInteractions(a.users,a.menus,a.stations);}
    @Test void h5OrArbitraryPrincipalCannotBecomeAdmin(){var a=new AuthFixture();when(a.subject.getPrincipal()).thenReturn("not a backend principal");assertThrows(ServiceException.class,a.service::requireCurrent);verifyNoInteractions(a.users);}
    @Test void disabledFreshUserCannotUseAnOldSession(){var a=new AuthFixture();a.fresh.setStatus("1");assertThrows(ServiceException.class,a.service::requireCurrent);verifyNoInteractions(a.menus,a.stations);}
    @Test void deletedFreshUserCannotUseAnOldSession(){var a=new AuthFixture();a.fresh.setDelFlag("2");assertThrows(ServiceException.class,a.service::requireCurrent);}
    @Test void staleShiroPermissionDoesNotOverrideFreshRevocation(){var a=new AuthFixture();when(a.subject.isPermitted(anyString())).thenReturn(true);when(a.menus.selectPermsByRoleId(5L)).thenReturn(Set.of("gas:order:view"));assertThrows(ServiceException.class,a.service::requireCurrent);}
    @Test void explicitAllScopeAllowsAllStations(){var a=new AuthFixture();a.role.setDataScope("1");assertNull(a.service.requireCurrent().stationId());verifyNoInteractions(a.stations);}
    private static SysRole extraRole(String scope) {
        SysRole role=new SysRole();role.setRoleId(6L);role.setStatus("0");role.setDelFlag("0");role.setDataScope(scope);return role;
    }
    @Test void readOnlyAllRoleCannotExpandOwnStationRefundPermission() {
        var a=new AuthFixture();SysRole readOnly=extraRole("1");
        when(a.menus.selectPermsByRoleId(6L)).thenReturn(Set.of("gas:order:view"));
        for(var ordering:List.of(List.of(a.role,readOnly),List.of(readOnly,a.role))) {
            a.fresh.setRoles(ordering);
            var grant=a.service.requireCurrent();assertEquals(20L,grant.stationId());
            assertThrows(ServiceException.class,()->grant.requireStation(99L));
        }
    }
    @Test void unsupportedRefundScopeCannotBorrowReadOnlyOwnDepartmentScope() {
        var a=new AuthFixture();a.role.setDataScope("2");SysRole readOnly=extraRole("3");
        when(a.menus.selectPermsByRoleId(6L)).thenReturn(Set.of("gas:order:view"));
        for(var ordering:List.of(List.of(a.role,readOnly),List.of(readOnly,a.role))) {
            a.fresh.setRoles(ordering);assertThrows(ServiceException.class,a.service::requireCurrent);
        }
        verifyNoInteractions(a.stations);
    }
    @Test void allRoleActuallyGrantingRefundByWildcardCanExpandScope() {
        var a=new AuthFixture();SysRole refundAll=extraRole("1");
        when(a.menus.selectPermsByRoleId(6L)).thenReturn(Set.of("gas:refund:*"));
        for(var ordering:List.of(List.of(a.role,refundAll),List.of(refundAll,a.role))) {
            a.fresh.setRoles(ordering);var grant=a.service.requireCurrent();
            assertNull(grant.stationId());grant.requireStation(99L);
        }
        verifyNoInteractions(a.stations);
    }
    @Test void disabledAllRoleDoesNotOverrideActiveOwnDepartment(){var a=new AuthFixture();SysRole disabled=new SysRole();disabled.setRoleId(6L);disabled.setDelFlag("0");disabled.setStatus("1");disabled.setDataScope("1");a.fresh.setRoles(List.of(disabled,a.role));assertEquals(20L,a.service.requireCurrent().stationId());}
    @Test void deletedAllRoleCannotGrantScopeOrPermission(){var a=new AuthFixture();SysRole deleted=new SysRole();deleted.setRoleId(6L);deleted.setStatus("0");deleted.setDelFlag("2");deleted.setDataScope("1");a.fresh.setRoles(List.of(deleted,a.role));assertEquals(20L,a.service.requireCurrent().stationId());verify(a.menus,never()).selectPermsByRoleId(6L);a.fresh.setRoles(List.of(deleted));assertThrows(ServiceException.class,a.service::requireCurrent);}
    @Test void unsupportedScopeIsNotSilentlyPromotedToAll(){var a=new AuthFixture();for(String scope:List.of("2","4","5","unknown")){a.role.setDataScope(scope);assertThrows(ServiceException.class,a.service::requireCurrent);}verifyNoInteractions(a.stations);}
    @Test void missingStationMappingFailsClosed(){var a=new AuthFixture();when(a.stations.selectStationByDeptId(50L)).thenReturn(null);assertThrows(ServiceException.class,a.service::requireCurrent);}
    @Test void sessionDepartmentCannotOverrideFreshUserDepartment(){var a=new AuthFixture();a.session.setDeptId(99L);assertEquals(20L,a.service.requireCurrent().stationId());verify(a.stations,never()).selectStationByDeptId(99L);}
    @Test void freshRootAdminUsesExistingRuoYiSemanticsOnlyWhenActive(){var a=new AuthFixture();a.session.setUserId(1L);a.fresh.setUserId(1L);when(a.users.selectUserById(1L)).thenReturn(a.fresh);assertNull(a.service.requireCurrent().stationId());verifyNoInteractions(a.menus);a.fresh.setStatus("1");assertThrows(ServiceException.class,a.service::requireCurrent);}
    @Test void authorizationRequiresActualRepeatableReadContext(){var a=new AuthFixture();TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);assertThrows(IllegalStateException.class,a.service::requireCurrent);verifyNoInteractions(a.users,a.menus);}
    @Test void authorizationIsIndependentReadOnlySnapshotByDeclaration(){var annotation=ShiroRefundAdminAuthorizer.class.getAnnotation(org.springframework.transaction.annotation.Transactional.class);assertTrue(annotation.readOnly());assertEquals(org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,annotation.propagation());assertEquals(org.springframework.transaction.annotation.Isolation.REPEATABLE_READ,annotation.isolation());}
}
