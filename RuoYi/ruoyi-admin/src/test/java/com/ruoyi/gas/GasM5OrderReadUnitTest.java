package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import com.ruoyi.common.core.domain.entity.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.service.*;
import com.ruoyi.gas.service.impl.OrderReadService;
import com.ruoyi.system.mapper.SysRoleMapper;
import com.ruoyi.system.service.*;
import com.ruoyi.web.controller.gas.ShiroOrderReadAuthorizer;

class GasM5OrderReadUnitTest {
    ISysUserService users=mock(ISysUserService.class);ISysMenuService menus=mock(ISysMenuService.class);
    SysRoleMapper roles=mock(SysRoleMapper.class);GasStationMapper stations=mock(GasStationMapper.class);
    Subject subject=mock(Subject.class);SysUser user=new SysUser();
    ShiroOrderReadAuthorizer authorizer=new ShiroOrderReadAuthorizer(users,menus,roles,stations);
    @BeforeEach void identity(){
        ThreadContext.bind(subject);when(subject.isAuthenticated()).thenReturn(true);
        user.setUserId(20L);user.setDeptId(30L);user.setStatus("0");user.setDelFlag("0");
        when(subject.getPrincipal()).thenReturn(user);when(users.selectUserById(20L)).thenReturn(user);
        GasStation station=new GasStation();station.setStationId(40L);station.setDeptId(30L);when(stations.selectStationByDeptId(30L)).thenReturn(station);
    }
    @AfterEach void clear(){ThreadContext.unbindSubject();}
    private SysRole role(long id,String scope,String...perms){SysRole role=new SysRole();role.setRoleId(id);role.setStatus("0");role.setDelFlag("0");role.setDataScope(scope);when(menus.selectPermsByRoleId(id)).thenReturn(Set.of(perms));return role;}
    private void assigned(SysRole...items){when(roles.selectRolesByUserId(20L)).thenReturn(List.of(items));}
    private OrderReadAuthorizer unrestricted(){var auth=mock(OrderReadAuthorizer.class);when(auth.requireStation(any(String[].class))).thenReturn(null);return auth;}
    @Test void unauthenticatedNeverMeansAll(){when(subject.isAuthenticated()).thenReturn(false);assertThrows(ServiceException.class,()->authorizer.requireStation(OrderReadService.LIST));verifyNoInteractions(roles,menus);}
    @Test void deletedUserFailsClosed(){user.setDelFlag("2");assertThrows(ServiceException.class,()->authorizer.requireStation(OrderReadService.LIST));}
    @Test void disabledRootIsNotAllowed(){user.setUserId(1L);user.setStatus("1");when(users.selectUserById(1L)).thenReturn(user);assertThrows(ServiceException.class,()->authorizer.requireStation(OrderReadService.LIST));}
    @Test void normalRootHasAll(){user.setUserId(1L);when(users.selectUserById(1L)).thenReturn(user);assertNull(authorizer.requireStation(OrderReadService.LIST,OrderReadService.EXPORT));verifyNoInteractions(roles,menus);}
    @Test void unrelatedAllRoleCannotExpandOrderScope(){assigned(role(1,"1","gas:inventory:*"),role(2,"3","gas:order:*"));assertEquals(40L,authorizer.requireStation(OrderReadService.LIST,OrderReadService.QUERY));}
    @Test void exportIntersectsItsOwnGrantWithListGrant(){assigned(role(1,"1",OrderReadService.LIST),role(2,"3",OrderReadService.EXPORT));assertEquals(40L,authorizer.requireStation(OrderReadService.LIST,OrderReadService.EXPORT));}
    @Test void allPermissionWildcardIsRecognized(){assigned(role(1,"1","gas:order:*"));assertNull(authorizer.requireStation(OrderReadService.LIST,OrderReadService.QUERY,OrderReadService.EXPORT));}
    @Test void inactiveGrantCannotExpandScope(){var disabled=role(1,"1","*");disabled.setStatus("1");assigned(disabled,role(2,"3","gas:order:*"));assertEquals(40L,authorizer.requireStation(OrderReadService.LIST));}
    @Test void unsupportedAndMissingScopesFailClosed(){assigned(role(1,"2","gas:order:*"));assertThrows(ServiceException.class,()->authorizer.requireStation(OrderReadService.LIST));when(roles.selectRolesByUserId(20L)).thenReturn(List.of());assertThrows(ServiceException.class,()->authorizer.requireStation(OrderReadService.LIST));}
    @Test void missingStationDoesNotBecomeAll(){assigned(role(1,"3","gas:order:*"));when(stations.selectStationByDeptId(30L)).thenReturn(null);assertThrows(ServiceException.class,()->authorizer.requireStation(OrderReadService.LIST));}
    @Test void queryGrantIsRequiredSeparately(){assigned(role(1,"1",OrderReadService.LIST));assertThrows(ServiceException.class,()->authorizer.requireStation(OrderReadService.LIST,OrderReadService.QUERY));}
    @Test void filtersRejectInvalidDatesIdsAndSqlColumnInjection(){
        for(var input:List.of(Map.of("beginDate","2026-02-30"),Map.of("beginDate","2026-12-02","endDate","2026-12-01"),Map.of("buyerId","0"),Map.of("stationId","9223372036854775808"),Map.of("timeBasis","paid_at or 1=1"),Map.of("gasType","ALL"),Map.of("status","REJECTED"),Map.of("memberPhone","138%"),Map.of("orderNo","x' OR 1=1"),Map.of("pendingOnly","1")))assertThrows(ServiceException.class,()->OrderReadService.Filter.parse(input));
    }
    @Test void filterDatesAndUnknownParametersCannotSetScope(){var f=OrderReadService.Filter.parse(Map.of("beginDate","2024-02-29","timeBasis","PAID","scope","999","params[dataScope]","or 1=1"));assertEquals("2024-02-29",f.beginDate().toString());assertNull(f.stationId());}
    @Test void listAndExportPassServerScopeSeparately(){
        var mapper=mock(GasOrderReadMapper.class);var auth=mock(OrderReadAuthorizer.class);when(auth.requireStation(OrderReadService.LIST)).thenReturn(40L);when(auth.requireStation(OrderReadService.LIST,OrderReadService.EXPORT)).thenReturn(40L);
        var service=new OrderReadService(mapper,auth);service.list(Map.of("stationId","999"),2,20);service.export(Map.of("stationId","999"));
        verify(mapper).rows(argThat(f->f.stationId()==999L),eq(40L),eq(20),eq(20));verify(mapper).rows(any(),eq(40L),eq(0),eq(5000));
    }
    @Test void oversizedExportFailsBeforeRows(){var mapper=mock(GasOrderReadMapper.class);var auth=unrestricted();when(mapper.count(any(),isNull())).thenReturn(5001L);assertThrows(ServiceException.class,()->new OrderReadService(mapper,auth).export(Map.of()));verify(mapper,never()).rows(any(),any(),anyInt(),anyInt());}
    @Test void invalidPagingRejectedWithoutDatabaseRead(){var mapper=mock(GasOrderReadMapper.class);var service=new OrderReadService(mapper,mock(OrderReadAuthorizer.class));for(int page:List.of(0,-1,100001))assertThrows(ServiceException.class,()->service.list(Map.of(),page,20));assertThrows(ServiceException.class,()->service.list(Map.of(),1,101));verifyNoInteractions(mapper);}
    @Test void foreignDetailsAndAllChildKindsAreDeniedBeforeRecordRead(){var mapper=mock(GasOrderReadMapper.class);var auth=mock(OrderReadAuthorizer.class);when(auth.requireStation(OrderReadService.LIST,OrderReadService.QUERY)).thenReturn(40L);when(mapper.rows(any(),eq(40L),eq(0),eq(1))).thenReturn(List.of());var service=new OrderReadService(mapper,auth);assertThrows(ServiceException.class,()->service.detail("OTHER"));for(var kind:OrderReadService.Kind.values())assertThrows(ServiceException.class,()->service.records("OTHER",kind.name(),1,20));verify(mapper,never()).records(anyString(),any(),anyString(),anyInt(),anyInt());}
    @Test void recordPaginationAndKindAreBounded(){var mapper=mock(GasOrderReadMapper.class);when(mapper.rows(any(),isNull(),eq(0),eq(1))).thenReturn(List.of(new GasOrderReadRow()));var service=new OrderReadService(mapper,unrestricted());assertThrows(ServiceException.class,()->service.records("OWN","gas_pay_txn;drop",1,20));service.records("OWN","PAYMENTS",3,20);verify(mapper).records("OWN",null,"PAYMENTS",40,20);}
    @Test void largeIdsSerializeWithoutJavascriptPrecisionLoss(){var row=new GasOrderReadRow();row.orderId=9007199254740993L;row.buyerId=9007199254740994L;var tree=new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(row);assertTrue(tree.path("orderId").isTextual());assertEquals("9007199254740993",tree.path("orderId").asText());assertEquals("9007199254740994",tree.path("buyerId").asText());}
    @Test void permissionArgumentsCannotBeOmittedEvenForRoot(){user.setUserId(1L);when(users.selectUserById(1L)).thenReturn(user);assertThrows(ServiceException.class,()->authorizer.requireStation());assertThrows(ServiceException.class,()->authorizer.requireStation("gas:refund:apply"));assertThrows(ServiceException.class,()->authorizer.requireStation((String)null));}
    @Test void projectionHasNoCapabilitiesOrRawPaymentFields(){var names=Arrays.stream(GasOrderReadRow.class.getFields()).map(java.lang.reflect.Field::getName).toList();for(String secret:List.of("rawNotify","token","tokenDigest","verificationId","leaseToken","requestKey","payUrl","merchantNo"))assertFalse(names.contains(secret));}
}
