package com.ruoyi.web.controller.gas;

import java.util.Objects;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import org.apache.shiro.authz.permission.WildcardPermission;
import org.apache.shiro.subject.Subject;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.ruoyi.common.core.domain.entity.SysRole;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.ShiroUtils;
import com.ruoyi.gas.domain.GasStation;
import com.ruoyi.gas.mapper.GasStationMapper;
import com.ruoyi.gas.service.RefundAdminAuthorizer;
import com.ruoyi.system.service.ISysMenuService;
import com.ruoyi.system.mapper.SysRoleMapper;
import com.ruoyi.system.service.ISysUserService;

/** Read fresh user/roles/menu grants in one snapshot, not Shiro's possibly stale permission cache.
 * Invoked before the application locks an order. No menu grant or scheduling installation here.
 */
@Component
@Transactional(propagation=Propagation.REQUIRES_NEW,isolation=Isolation.REPEATABLE_READ,readOnly=true)
public class ShiroRefundAdminAuthorizer implements RefundAdminAuthorizer {
    public static final String PERMISSION="gas:refund:apply";
    private final ISysUserService users;
    private final ISysMenuService menus;
    private final GasStationMapper stations;
    private final SysRoleMapper roles;
    public ShiroRefundAdminAuthorizer(ISysUserService users,ISysMenuService menus,GasStationMapper stations,SysRoleMapper roles) {
        this.users=users;this.menus=menus;this.stations=stations;this.roles=roles;
    }
    @Override public Authorization requireCurrent() {
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_REPEATABLE_READ).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Refund authorization requires an independent repeatable-read snapshot");
        Subject subject=ShiroUtils.getSubject();
        require(subject!=null && subject.isAuthenticated(),"请先登录后台");
        require(subject.getPrincipal() instanceof SysUser,"后台身份不合法");
        SysUser session=(SysUser)subject.getPrincipal();
        require(session.getUserId()!=null && session.getUserId()>0,"后台身份不合法");
        SysUser user=users.selectUserById(session.getUserId());
        require(user!=null && Objects.equals(user.getUserId(),session.getUserId()) && "0".equals(user.getStatus())
                && "0".equals(user.getDelFlag()),"后台账号不可用");
        if(user.isAdmin())return new Authorization(user.getUserId(),null); // RuoYi super-admin semantics.
        // The generic user join does not expose role deletion flags. Query assigned roles explicitly.
        List<SysRole> assigned=roles.selectRolesByUserId(user.getUserId());
        require(assigned!=null,"退款数据范围未配置");
        List<SysRole> active=assigned.stream().filter(Objects::nonNull)
                .filter(r->r.getRoleId()!=null && r.getRoleId()>0 && "0".equals(r.getStatus()) && "0".equals(r.getDelFlag())).toList();
        // Data scope belongs to the role granting THIS operation, not unrelated read-only roles.
        List<SysRole> refundRoles=new ArrayList<>();
        for(SysRole role:active) {
            Set<String> permissions=menus.selectPermsByRoleId(role.getRoleId());
            if(permissions!=null && permissions.stream().filter(Objects::nonNull).filter(p->!p.isBlank())
                    .anyMatch(p->new WildcardPermission(p).implies(new WildcardPermission(PERMISSION))))refundRoles.add(role);
        }
        require(!refundRoles.isEmpty(),"没有退款操作权限");
        boolean ownDepartment=false;
        for(SysRole role:refundRoles) {
            if("1".equals(role.getDataScope()))return new Authorization(user.getUserId(),null);
            if("3".equals(role.getDataScope()))ownDepartment=true;
        }
        // Confirmed project roles use ALL or OWN_DEPT. Never interpret other/custom scopes as ALL.
        require(ownDepartment && user.getDeptId()!=null && user.getDeptId()>0,"退款数据范围不受支持或不可用");
        GasStation station=stations.selectStationByDeptId(user.getDeptId());
        require(station!=null && Objects.equals(station.getDeptId(),user.getDeptId()) && station.getStationId()!=null
                && station.getStationId()>0,"本站配置缺失，不能申请退款");
        return new Authorization(user.getUserId(),station.getStationId());
    }
    private static void require(boolean ok,String message){if(!ok)throw new ServiceException(message);}
}
