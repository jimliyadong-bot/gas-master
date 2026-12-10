package com.gas.web.controller.monitor;

import java.util.List;
import org.apache.shiro.authz.annotation.Logical;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import com.gas.common.annotation.Log;
import com.gas.common.core.controller.BaseController;
import com.gas.common.core.domain.AjaxResult;
import com.gas.common.core.page.TableDataInfo;
import com.gas.common.core.session.OnlineSession;
import com.gas.common.enums.BusinessType;
import com.gas.common.utils.ShiroUtils;
import com.gas.framework.shiro.session.OnlineSessionDAO;
import com.gas.system.domain.SysUserOnline;
import com.gas.system.service.ISysUserOnlineService;

/**
 * 在线用户监控
 * 
 * @author ruoyi
 */
@Controller
@RequestMapping("/monitor/online")
public class SysUserOnlineController extends BaseController
{
    private String prefix = "monitor/online";

    @Autowired
    private ISysUserOnlineService userOnlineService;

    @Autowired
    private OnlineSessionDAO onlineSessionDAO;

    @RequiresPermissions("monitor:online:view")
    @GetMapping()
    public String online()
    {
        return prefix + "/online";
    }

    @RequiresPermissions("monitor:online:list")
    @PostMapping("/list")
    @ResponseBody
    public TableDataInfo list(SysUserOnline userOnline)
    {
        startPage();
        List<SysUserOnline> list = userOnlineService.selectUserOnlineList(userOnline);
        return getDataTable(list);
    }

    @RequiresPermissions(value = { "monitor:online:batchForceLogout", "monitor:online:forceLogout" }, logical = Logical.OR)
    @Log(title = "在线用户", businessType = BusinessType.FORCE)
    @PostMapping("/batchForceLogout")
    @ResponseBody
    public AjaxResult batchForceLogout(String ids)
    {
        if (ids == null || !ids.matches("[0-9a-f]{64}(,[0-9a-f]{64}){0,99}")) return error("会话管理编号无效");
        if (ids.contains(",")) ShiroUtils.getSubject().checkPermission("monitor:online:batchForceLogout");
        List<String> requested = java.util.Arrays.stream(ids.split(",")).distinct().toList();
        List<SysUserOnline> targets = userOnlineService.selectOnlineByManagementIds(requested);
        if (targets.size() != requested.size()) return error("部分用户已下线，请刷新列表");
        String currentSession = ShiroUtils.getSessionId();
        if (targets.stream().anyMatch(row -> currentSession.equals(row.getSessionId()))) return error("当前登录用户无法强退");
        for (SysUserOnline online : targets)
        {
            String sessionId = online.getSessionId();
            OnlineSession onlineSession;
            try {
                onlineSession = (OnlineSession) onlineSessionDAO.readSession(sessionId);
            } catch (org.apache.shiro.session.UnknownSessionException alreadyOffline) {
                continue;
            }
            if (onlineSession == null) continue;
            onlineSessionDAO.delete(onlineSession);
            userOnlineService.removeUserCache(online.getLoginName(), sessionId);
        }
        return success();
    }
}
