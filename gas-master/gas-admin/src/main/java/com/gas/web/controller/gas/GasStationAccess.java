package com.gas.web.controller.gas;

import java.util.*;
import org.apache.shiro.authz.permission.WildcardPermission;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import com.gas.common.core.domain.BaseEntity;
import com.gas.common.core.domain.entity.*;
import com.gas.common.exception.ServiceException;
import com.gas.common.utils.ShiroUtils;
import com.gas.gas.mapper.GasStationMapper;
import com.gas.gas.service.StationReadScope;
import com.gas.system.mapper.SysRoleMapper;
import com.gas.system.service.*;

/** Fresh operation-specific scope. Unrelated ALL roles never widen a grant. No grants are installed. */
@Component
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
public class GasStationAccess {
    private static final Set<String> PERMISSIONS=Set.of(
        "gas:station:list","gas:station:export","gas:station:add","gas:station:edit","gas:station:remove",
        "gas:gun:list","gas:gun:export","gas:gun:add","gas:gun:edit","gas:gun:remove",
        "gas:price:list","gas:price:add","gas:price:remove",
        "gas:batch:list","gas:batch:export","gas:batch:add","gas:batch:edit","gas:batch:remove","gas:batch:invoice",
        "gas:receipt:list","gas:receipt:export","gas:receipt:add",
        "gas:payment:list","gas:payment:export","gas:payment:add","gas:payment:remove",
        "gas:inventory:list","gas:inventory:query","gas:inventory:export","gas:inventory:adjust","gas:inventory:alert",
        "gas:remind:list","gas:remind:export","gas:shift:list","gas:shift:force");
    private final ISysUserService users;
    private final SysRoleMapper roles;
    private final ISysMenuService menus;
    private final GasStationMapper stations;
    public GasStationAccess(ISysUserService users,SysRoleMapper roles,ISysMenuService menus,GasStationMapper stations) {
        this.users=users;this.roles=roles;this.menus=menus;this.stations=stations;
    }
    /** null=ALL only after authentication and all requested grants. Multiple operation scopes intersect. */
    public Long scopedStationId(String... permissions) {
        require(permissions!=null && permissions.length>0,"必须指定业务权限");
        for(String p:permissions)require(p!=null && PERMISSIONS.contains(p),"业务权限不合法");
        var subject=ShiroUtils.getSubject();
        require(subject!=null && subject.isAuthenticated() && subject.getPrincipal() instanceof SysUser,"请先登录后台");
        var principal=(SysUser)subject.getPrincipal();
        require(principal.getUserId()!=null && principal.getUserId()>0,"后台身份不可用");
        var user=users.selectUserById(principal.getUserId());
        require(user!=null && Objects.equals(user.getUserId(),principal.getUserId()) && "0".equals(user.getStatus()) && "0".equals(user.getDelFlag()),"后台账号不可用");
        if(user.isAdmin())return null;
        var assigned=roles.selectRolesByUserId(user.getUserId());
        require(assigned!=null,"业务数据范围未配置");
        Map<Long,Set<String>> grants=new HashMap<>();
        Long scope=null;
        for(String permission:permissions) {
            boolean all=false,own=false;
            for(SysRole role:assigned) {
                if(role==null || role.getRoleId()==null || role.getRoleId()<=0 || !"0".equals(role.getStatus()) || !"0".equals(role.getDelFlag()))continue;
                var permissionsForRole=grants.computeIfAbsent(role.getRoleId(),id->{var p=menus.selectPermsByRoleId(id);return p==null?Set.of():p;});
                boolean granted=permissionsForRole.stream().filter(Objects::nonNull).filter(p->!p.isBlank())
                    .anyMatch(p->new WildcardPermission(p).implies(new WildcardPermission(permission)));
                if(!granted)continue;
                all|="1".equals(role.getDataScope());own|="3".equals(role.getDataScope());
            }
            require(all || own,"无业务权限或数据范围不受支持");
            if(!all) {
                require(user.getDeptId()!=null && user.getDeptId()>0,"本站部门配置缺失");
                var station=stations.selectStationByDeptId(user.getDeptId());
                require(station!=null && Objects.equals(station.getDeptId(),user.getDeptId()) && station.getStationId()!=null && station.getStationId()>0,"本站配置缺失");
                scope=station.getStationId();
            }
        }
        return scope;
    }
    /** Catch an optional read denial inside this target, before the transaction proxy sees it. */
    public StationReadScope probeStation(String... permissions) {
        try { return StationReadScope.granted(scopedStationId(permissions)); }
        catch(ServiceException denied) { return StationReadScope.denied(); }
    }
    public boolean allowed(String... permissions) {
        try { scopedStationId(permissions); return true; }
        catch(ServiceException e) { return false; }
    }
    public boolean allowsGlobal(String permission) {
        StationReadScope scope = probeStation(permission);
        return scope.allowed() && scope.station() == null;
    }

    public void requireGlobal(String permission) {
        require(scopedStationId(permission) == null, "基础资料维护需要该操作的全站数据权限");
    }

    public void requireStation(Long stationId,String... permissions) { check(scopedStationId(permissions),stationId); }
    public void scope(BaseEntity filter,String... permissions) {
        // Always overwrite, including ALL=null. Client params cannot manufacture a server scope.
        filter.getParams().put("m5StationScope",scopedStationId(permissions));
        var begin=date(filter.getParams().get("beginDate"));
        var end=date(filter.getParams().get("endDate"));
        require(begin==null || end==null || !begin.isAfter(end),"开始日期不能晚于结束日期");
    }
    private static java.time.LocalDate date(Object value) {
        if(value==null || "".equals(value))return null;
        require(value instanceof String && ((String)value).matches("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}"),"日期必须为yyyy-MM-dd");
        try{return java.time.LocalDate.parse((String)value);}
        catch(java.time.format.DateTimeParseException e){throw new ServiceException("日期无效");}
    }
    public static void check(Long scope,Long stationId) {
        require(stationId!=null && stationId>0 && (scope==null || scope.equals(stationId)),"记录不存在或无权访问本站以外的数据");
    }
    private static void require(boolean ok,String message){if(!ok)throw new ServiceException(message);}
}
