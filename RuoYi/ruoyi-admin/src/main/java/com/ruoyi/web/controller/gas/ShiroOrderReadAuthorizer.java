package com.ruoyi.web.controller.gas;

import java.util.*;
import org.apache.shiro.authz.permission.WildcardPermission;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import com.ruoyi.common.core.domain.entity.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.ShiroUtils;
import com.ruoyi.gas.mapper.GasStationMapper;
import com.ruoyi.gas.service.OrderReadAuthorizer;
import com.ruoyi.system.mapper.SysRoleMapper;
import com.ruoyi.system.service.*;

/** No borrowing data scope from roles granting unrelated operations. No role/menu mutation. */
@Component
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class ShiroOrderReadAuthorizer implements OrderReadAuthorizer {
    private final ISysUserService users;
    private final ISysMenuService menus;
    private final SysRoleMapper roles;
    private final GasStationMapper stations;
    public ShiroOrderReadAuthorizer(ISysUserService users,ISysMenuService menus,SysRoleMapper roles,GasStationMapper stations) {
        this.users=users;this.menus=menus;this.roles=roles;this.stations=stations;
    }
    @Override public Long requireStation(String... permissions) {
        require(permissions!=null && permissions.length>0,"读取权限未指定");
        for(String permission:permissions)require(permission!=null && Set.of("gas:order:list","gas:order:query","gas:order:export").contains(permission),"读取权限不合法");
        var subject=ShiroUtils.getSubject();
        require(subject!=null && subject.isAuthenticated() && subject.getPrincipal() instanceof SysUser,"请先登录后台");
        var session=(SysUser)subject.getPrincipal();
        require(session.getUserId()!=null && session.getUserId()>0,"后台身份不可用");
        var user=users.selectUserById(session.getUserId());
        require(user!=null && Objects.equals(user.getUserId(),session.getUserId()) && "0".equals(user.getStatus()) && "0".equals(user.getDelFlag()),"后台账号不可用");
        if(user.isAdmin())return null;
        List<SysRole> assigned=roles.selectRolesByUserId(user.getUserId());
        require(assigned!=null,"订单读取数据范围未配置");
        Map<Long,Set<String>> grants=new HashMap<>();
        Long scope=null;
        for(String permission:permissions) {
            boolean all=false,own=false;
            for(SysRole role:assigned) {
                if(role==null || role.getRoleId()==null || role.getRoleId()<=0 || !"0".equals(role.getStatus()) || !"0".equals(role.getDelFlag()))continue;
                Set<String> perms=grants.computeIfAbsent(role.getRoleId(),id->{var p=menus.selectPermsByRoleId(id);return p==null?Set.of():p;});
                boolean grantsOperation=perms.stream().filter(Objects::nonNull).filter(p->!p.isBlank())
                        .anyMatch(p->new WildcardPermission(p).implies(new WildcardPermission(permission)));
                if(!grantsOperation)continue;
                if("1".equals(role.getDataScope()))all=true;
                if("3".equals(role.getDataScope()))own=true;
            }
            require(all || own,"无订单读取权限或数据范围不受支持");
            if(!all) {
                require(user.getDeptId()!=null && user.getDeptId()>0,"本站部门配置缺失");
                var station=stations.selectStationByDeptId(user.getDeptId());
                require(station!=null && Objects.equals(station.getDeptId(),user.getDeptId()) && station.getStationId()!=null && station.getStationId()>0,"本站配置缺失");
                scope=station.getStationId(); // Intersect ALL with OWN; all OWN roles refer to this same fresh dept.
            }
        }
        return scope;
    }
    private static void require(boolean condition,String message){if(!condition)throw new ServiceException(message);}
}
