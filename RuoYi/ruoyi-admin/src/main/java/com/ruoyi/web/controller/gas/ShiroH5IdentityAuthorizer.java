package com.ruoyi.web.controller.gas;

import java.util.*;
import org.apache.shiro.authz.permission.WildcardPermission;
import org.springframework.stereotype.Component;
import com.ruoyi.common.core.domain.entity.*;
import com.ruoyi.common.utils.ShiroUtils;
import com.ruoyi.gas.identity.*;
import com.ruoyi.gas.mapper.GasStationMapper;
import com.ruoyi.system.mapper.SysRoleMapper;
import com.ruoyi.system.service.*;
import static com.ruoyi.gas.identity.H5Identity.*;

@Component
public class ShiroH5IdentityAuthorizer implements H5IdentityAuthorizer {
    private final ISysUserService users;private final SysRoleMapper roles;private final ISysMenuService menus;private final GasStationMapper stations;
    public ShiroH5IdentityAuthorizer(ISysUserService users,SysRoleMapper roles,ISysMenuService menus,GasStationMapper stations){
        this.users=users;this.roles=roles;this.menus=menus;this.stations=stations;
    }
    @Override public Authorization require(String... operations){
        H5Identity.require(operations!=null && operations.length>0,"未指定H5管理权限");
        for(String op:operations)H5Identity.require(op!=null && Set.of("list","query","bind","unbind","status","audit").contains(op),"H5管理权限无效");
        var subject=ShiroUtils.getSubject();
        H5Identity.require(subject!=null && subject.isAuthenticated() && subject.getPrincipal() instanceof SysUser,"请先登录后台");
        var principal=(SysUser)subject.getPrincipal();
        H5Identity.require(principal.getUserId()!=null && principal.getUserId()>0,"后台身份无效");
        var user=users.selectUserById(principal.getUserId());
        H5Identity.require(user!=null && Objects.equals(user.getUserId(),principal.getUserId()) && "0".equals(user.getStatus()) && "0".equals(user.getDelFlag()),"后台账号不可用");
        String name=user.getLoginName()==null?Long.toString(user.getUserId()):user.getLoginName();
        if(user.isAdmin())return new Authorization(user.getUserId(),name,null);
        List<SysRole> assigned=roles.selectRolesByUserId(user.getUserId());H5Identity.require(assigned!=null,"管理权限未配置");
        Map<Long,Set<String>> grants=new HashMap<>();Long scope=null;
        for(String op:operations){
            boolean all=false,own=false;
            for(SysRole role:assigned){
                if(role==null || role.getRoleId()==null || role.getRoleId()<=0 || !"0".equals(role.getStatus()) || !"0".equals(role.getDelFlag()))continue;
                Set<String> perms=grants.computeIfAbsent(role.getRoleId(),id->{Set<String> p=menus.selectPermsByRoleId(id);return p==null?Set.of():p;});
                if(perms.stream().filter(Objects::nonNull).filter(p->!p.isBlank()).noneMatch(p->new WildcardPermission(p).implies(new WildcardPermission(PREFIX+op))))continue;
                all|="1".equals(role.getDataScope());own|="3".equals(role.getDataScope());
            }
            H5Identity.require(all || own,"无H5管理权限或数据范围不受支持");
            if(!all){
                H5Identity.require(user.getDeptId()!=null && user.getDeptId()>0,"本站部门未配置");
                var station=stations.selectStationByDeptId(user.getDeptId());
                H5Identity.require(station!=null && Objects.equals(station.getDeptId(),user.getDeptId()) && station.getStationId()!=null && station.getStationId()>0,"本站未配置");
                scope=station.getStationId();
            }
        }
        return new Authorization(user.getUserId(),name,scope);
    }
}
