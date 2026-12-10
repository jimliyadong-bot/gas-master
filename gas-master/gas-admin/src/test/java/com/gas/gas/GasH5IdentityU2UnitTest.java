package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import org.junit.jupiter.api.*;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.core.domain.entity.*;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.GasStation;
import com.gas.gas.mapper.GasStationMapper;
import com.gas.gas.h5.*;
import com.gas.gas.identity.*;
import com.gas.gas.service.IGasConfigService;
import com.gas.system.mapper.SysRoleMapper;
import com.gas.system.service.*;
import com.gas.web.controller.gas.ShiroH5IdentityAuthorizer;
import static com.gas.gas.identity.H5Identity.*;

class GasH5IdentityU2UnitTest {
    ISysUserService users=mock(ISysUserService.class);ISysMenuService menus=mock(ISysMenuService.class);
    SysRoleMapper roles=mock(SysRoleMapper.class);GasStationMapper stations=mock(GasStationMapper.class);
    Subject subject=mock(Subject.class);SysUser user=new SysUser();
    ShiroH5IdentityAuthorizer auth=new ShiroH5IdentityAuthorizer(users,roles,menus,stations);
    @BeforeEach void setup(){
        ThreadContext.bind(subject);when(subject.isAuthenticated()).thenReturn(true);
        user.setUserId(20L);user.setDeptId(30L);user.setStatus("0");user.setDelFlag("0");user.setLoginName("fixture-admin");
        when(subject.getPrincipal()).thenReturn(user);when(users.selectUserById(20L)).thenReturn(user);
        GasStation station=new GasStation();station.setStationId(40L);station.setDeptId(30L);when(stations.selectStationByDeptId(30L)).thenReturn(station);
    }
    @AfterEach void clear(){ThreadContext.unbindSubject();}
    SysRole role(long id,String scope,String...permissions){SysRole r=new SysRole();r.setRoleId(id);r.setStatus("0");r.setDelFlag("0");r.setDataScope(scope);when(menus.selectPermsByRoleId(id)).thenReturn(Set.of(permissions));return r;}
    void assigned(SysRole...r){when(roles.selectRolesByUserId(20L)).thenReturn(List.of(r));}
    @Test void unauthenticatedIsNeverGlobal(){when(subject.isAuthenticated()).thenReturn(false);assertThrows(ServiceException.class,()->auth.require("list"));verifyNoInteractions(roles);}
    @Test void disabledAndDeletedAccountDenied(){user.setStatus("1");assertThrows(ServiceException.class,()->auth.require("list"));user.setStatus("0");user.setDelFlag("2");assertThrows(ServiceException.class,()->auth.require("list"));}
    @Test void disabledRootDeniedAndNormalRootAllowed(){user.setUserId(1L);when(users.selectUserById(1L)).thenReturn(user);user.setStatus("1");assertThrows(ServiceException.class,()->auth.require("bind"));user.setStatus("0");assertNull(auth.require("bind").stationId());}
    @Test void unrelatedAllGrantDoesNotExpandScope(){assigned(role(1,"1","gas:order:*"),role(2,"3","gas:h5User:*"));assertEquals(40,auth.require("list","bind").stationId());}
    @Test void operationScopesIntersect(){assigned(role(1,"1","gas:h5User:list","gas:h5User:query"),role(2,"3","gas:h5User:bind"));assertEquals(40,auth.require("list","query","bind").stationId());}
    @Test void wildcardAllAndRoleRemovalAreReadFresh(){assigned(role(1,"1","gas:*"));assertNull(auth.require("list","status").stationId());assigned();assertThrows(ServiceException.class,()->auth.require("list","status"));}
    @Test void inactiveRoleAndUnsupportedScopeDenied(){SysRole role=role(1,"1","*");role.setStatus("1");assigned(role);assertThrows(ServiceException.class,()->auth.require("list"));assigned(role(2,"2","*"));assertThrows(ServiceException.class,()->auth.require("list"));}
    @Test void missingOperationAndCrossStationAreDenied(){assigned(role(1,"3","gas:h5User:list"));assertThrows(ServiceException.class,()->auth.require("list","bind"));assertThrows(ServiceException.class,()->auth.require("list").check(null));assertThrows(ServiceException.class,()->auth.require("list").check(41L));}
    @Test void gateDefaultsClosedBeforeQuery(){var repo=mock(H5IdentityRepository.class);assertThrows(ServiceException.class,()->new H5IdentityGate(repo,false).active());verifyNoInteractions(repo);}
    H5TokenService tokenService(){
        H5TokenService tokens=new H5TokenService();var config=mock(IGasConfigService.class);
        when(config.selectConfigValue("h5.jwt.expire.hours","168")).thenReturn("1");
        ReflectionTestUtils.setField(tokens,"configService",config);ReflectionTestUtils.setField(tokens,"envSecret","u2-test-secret-only-never-production-123456789");
        return tokens;
    }
    @Test void tokenNamespacesAreMutuallyExclusiveAndHaveNoBackendClaims(){
        var tokens=tokenService();var p=new Principal(7,3,9L,2L,"STAFF",true,"staff");
        String modern=tokens.issueIdentity(p);assertEquals(7,tokens.verifyIdentityClaims(modern).memberId());
        assertThrows(JWTVerificationException.class,()->tokens.verify(modern));
        String legacy=tokens.issue(H5User.staff("openid",7L,2L,"STAFF"));assertThrows(JWTVerificationException.class,()->tokens.verifyIdentityClaims(legacy));
        var decoded=JWT.decode(modern);assertFalse(decoded.getClaims().containsKey("uid"));assertFalse(decoded.getClaims().containsKey("role"));assertFalse(modern.contains("openid"));
    }
    @Test void newTokenMustExpireAndHaveValidVersion(){
        var tokens=tokenService();var key=Algorithm.HMAC256("u2-test-secret-only-never-production-123456789");
        String previous=JWT.create().withIssuer("gas-h5-identity-v1").withSubject("7").withClaim("identity_schema",1)
                .withClaim("av",1L).withIssuedAt(new Date()).withExpiresAt(new Date(System.currentTimeMillis()+60000)).sign(key);
        assertThrows(JWTVerificationException.class,()->tokens.verifyIdentityClaims(previous));
        String noExpiry=JWT.create().withIssuer("gas-h5-identity-v2").withSubject("7").withClaim("identity_schema",1).withClaim("av",1L).sign(key);
        assertThrows(JWTVerificationException.class,()->tokens.verifyIdentityClaims(noExpiry));
        String expired=JWT.create().withIssuer("gas-h5-identity-v2").withSubject("7").withClaim("identity_schema",1).withClaim("av",1L).withIssuedAt(new Date(0)).withExpiresAt(new Date(1000)).sign(key);
        assertThrows(JWTVerificationException.class,()->tokens.verifyIdentityClaims(expired));
        assertThrows(JWTVerificationException.class,()->tokens.issueIdentity(new Principal(1,0,null,null,"MEMBER",false,"")));
    }
    @Test void everyTokenAuthenticationReloadsLiveIdentity(){
        var tokens=tokenService();var sessions=mock(H5IdentitySessions.class);var service=new H5IdentityTokens(tokens,sessions);
        var p=new Principal(7,3,null,null,"MEMBER",true,"a");String token=tokens.issueIdentity(p);
        when(sessions.refresh(7,3)).thenReturn(p).thenThrow(new ServiceException("revoked"));
        assertSame(p,service.authenticate(token));assertThrows(ServiceException.class,()->service.authenticate(token));verify(sessions,times(2)).refresh(7,3);
    }
    @Test void menuCandidatesAreReadOnlyAndCoverExactlySixOperations()throws Exception {
        String sql=java.nio.file.Files.readString(java.nio.file.Path.of("../sql/identity/h5_identity_v1/menu-candidates.sql"));
        var statements=GasM4FixtureSchema.split(sql);assertEquals(3,statements.size());
        assertTrue(statements.stream().allMatch(s->s.startsWith("select ")));
        for(String op:List.of("list","query","bind","unbind","status","audit"))assertTrue(statements.get(0).contains("gas:h5User:"+op));
        assertFalse(statements.get(0).contains("insert"));assertFalse(statements.get(0).contains("sys_role_menu"));
    }
}
