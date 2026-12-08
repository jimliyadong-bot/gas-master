package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.math.BigDecimal;
import java.util.*;
import javax.sql.DataSource;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DataAccessResourceFailureException;
import com.gas.common.core.domain.entity.*;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.GasStation;
import com.gas.gas.mapper.*;
import com.gas.gas.service.OrderReadAuthorizer;
import com.gas.system.mapper.SysRoleMapper;
import com.gas.system.service.*;
import com.gas.web.controller.gas.*;

/** Production authorization targets + real Spring transaction proxies; JDBC and repositories are mocked.
 * Tests transaction participation/rollback without connecting to MySQL or starting the application. */
class GasDashboardTransactionTest {
    ISysUserService users=mock(ISysUserService.class);
    ISysMenuService menus=mock(ISysMenuService.class);
    SysRoleMapper roles=mock(SysRoleMapper.class);
    GasStationMapper stations=mock(GasStationMapper.class);
    GasDashboardMapper mapper=mock(GasDashboardMapper.class);
    Connection connection=mock(Connection.class);
    SysUser user=new SysUser();
    DataSourceTransactionManager transactions;
    GasStationAccess access;
    OrderReadAuthorizer orderAuth;

    @BeforeEach void setup() throws Exception {
        var dataSource=mock(DataSource.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);
        when(connection.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_READ_COMMITTED);
        transactions=new DataSourceTransactionManager(dataSource);
        user.setUserId(20L);user.setDeptId(30L);user.setStatus("0");user.setDelFlag("0");
        var subject=mock(Subject.class);when(subject.isAuthenticated()).thenReturn(true);when(subject.getPrincipal()).thenReturn(user);
        ThreadContext.bind(subject);when(users.selectUserById(20L)).thenReturn(user);
        var station=new GasStation();station.setStationId(40L);station.setDeptId(30L);when(stations.selectStationByDeptId(30L)).thenReturn(station);
        when(mapper.stations(anyBoolean(),anyList())).thenReturn(List.of(Map.of("id","40","name","本站")));
        when(mapper.sales(any(),any(),any())).thenReturn(Map.of("received",0,"refunded",0,"completed",0));
        when(mapper.orderTodos(any())).thenReturn(Map.of("redeem",0,"refunds",0));
        when(mapper.purchasePaid(any(),any(),any())).thenReturn(BigDecimal.ZERO);
        access=proxy(new GasStationAccess(users,roles,menus,stations),true);
        orderAuth=proxy(new ShiroOrderReadAuthorizer(users,menus,roles,stations),true);
    }
    @AfterEach void clear(){ThreadContext.unbindSubject();}
    @SuppressWarnings("unchecked") <T> T proxy(T target,boolean classProxy) {
        var factory=new ProxyFactory(target);factory.setProxyTargetClass(classProxy);
        factory.addAdvice(new TransactionInterceptor(transactions,new AnnotationTransactionAttributeSource()));
        return (T)factory.getProxy();
    }
    SysRole role(long id,String scope,String... permissions) {
        var role=new SysRole();role.setRoleId(id);role.setStatus("0");role.setDelFlag("0");role.setDataScope(scope);
        when(menus.selectPermsByRoleId(id)).thenReturn(Set.of(permissions));return role;
    }
    void assigned(SysRole... assigned) { when(roles.selectRolesByUserId(20L)).thenReturn(List.of(assigned)); }
    Map<String,Object> read() {return proxy(new GasDashboardService(mapper,access,orderAuth),true).read("TODAY",7,null,1);}
    @ParameterizedTest @ValueSource(booleans={true,false})
    void inventoryOnlySurvivesOrderDenialWithClassAndInterfaceProxies(boolean classProxy) throws Exception {
        orderAuth=proxy((OrderReadAuthorizer)new ShiroOrderReadAuthorizer(users,menus,roles,stations),classProxy);
        assigned(role(2,"3","gas:inventory:list"));
        var result=read();assertTrue(result.containsKey("inventory"));assertFalse(result.containsKey("orders"));
        verify(mapper).inventory(40L,0);verify(mapper,never()).sales(any(),any(),any());
        verify(connection).commit();verify(connection,never()).rollback();
    }
    @Test void ordersOnlySurviveBusinessModuleDenials() throws Exception {
        assigned(role(2,"3","gas:order:list"));
        var result=read();assertTrue(result.containsKey("orders"));assertFalse(result.containsKey("inventory"));
        verify(mapper).sales(eq(40L),any(),any());verify(connection).commit();verify(connection,never()).rollback();
    }
    @Test void noGrantsCommitAnEmptyDashboard() throws Exception {
        when(roles.selectRolesByUserId(20L)).thenReturn(List.of());
        when(mapper.stations(false,List.of())).thenReturn(List.of());
        var result=read();assertEquals(List.of(),result.get("stations"));
        assertTrue(((Map<?,?>)result.get("allowed")).values().stream().noneMatch(Boolean.TRUE::equals));
        verify(mapper,never()).inventoryCount(any());verify(connection).commit();verify(connection,never()).rollback();
    }
    @Test void unrelatedAllGrantDoesNotWidenOwnScope() throws Exception {
        assigned(role(2,"3","gas:order:list"),role(3,"1","gas:payment:list"));
        read();verify(mapper).sales(eq(40L),any(),any());verify(mapper).purchasePaid(isNull(),any(),any());
        verify(connection).commit();verify(connection,never()).rollback();
    }
    @Test void revocationAndDisabledAccountAreRechecked() throws Exception {
        var role=role(2,"1","gas:*");when(roles.selectRolesByUserId(20L)).thenReturn(List.of(role));
        assertTrue(read().containsKey("orders"));
        when(menus.selectPermsByRoleId(2L)).thenReturn(Set.of("gas:inventory:list"));
        assertFalse(read().containsKey("orders"));
        user.setStatus("1");assertFalse(read().containsKey("inventory"));
        verify(connection,times(3)).commit();verify(connection,never()).rollback();
    }
    @Test void infrastructureFailuresStillPropagateAndRollback() throws Exception {
        when(users.selectUserById(20L)).thenThrow(new DataAccessResourceFailureException("unavailable"));
        assertThrows(DataAccessResourceFailureException.class,this::read);
        verifyNoInteractions(mapper);verify(connection).rollback();verify(connection,never()).commit();
    }
    @Test void mandatoryAuthorizationStillRollsBackEvenIfCallerCatchesDenial() throws Exception {
        when(roles.selectRolesByUserId(20L)).thenReturn(List.of());
        var outer=new TransactionTemplate(transactions);
        assertThrows(UnexpectedRollbackException.class,()->outer.execute(status->{
            assertThrows(ServiceException.class,()->access.scopedStationId("gas:inventory:adjust"));return null;
        }));
        assertThrows(UnexpectedRollbackException.class,()->outer.execute(status->{
            assertThrows(ServiceException.class,()->orderAuth.requireStation("gas:order:query"));return null;
        }));
        verify(connection,times(2)).rollback();verify(connection,never()).commit();
    }
}
