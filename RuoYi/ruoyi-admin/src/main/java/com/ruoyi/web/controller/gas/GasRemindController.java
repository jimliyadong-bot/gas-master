package com.ruoyi.web.controller.gas;

import java.util.List;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.gas.domain.GasRemind;
import com.ruoyi.gas.service.IGasRemindService;

/**
 * 提醒记录（开票提醒、库存预警）
 *
 * @author gas
 */
@Controller
@RequestMapping("/gas/remind")
public class GasRemindController extends BaseController
{
    private String prefix = "gas/remind";

    @Autowired
    private IGasRemindService remindService;
    @Autowired
    private GasStationAccess stationAccess;

    @RequiresPermissions("gas:remind:list")
    @GetMapping()
    public String remind()
    {
        stationAccess.scopedStationId("gas:remind:list");
        return prefix + "/remind";
    }

    @RequiresPermissions("gas:remind:list")
    @PostMapping("/list")
    @ResponseBody
    public TableDataInfo list(GasRemind remind)
    {
        stationAccess.scope(remind, "gas:remind:list");
        GasManagementSupport.page();
        List<GasRemind> list = remindService.selectRemindList(remind);
        return getDataTable(list);
    }

    @RequiresPermissions("gas:remind:export")
    @PostMapping("/export")
    public void export(GasRemind remind, HttpServletResponse response)
    {
        stationAccess.scope(remind, "gas:remind:list", "gas:remind:export");
        GasManagementSupport.export(response, GasRemind.class, () -> remindService.selectRemindList(remind), "提醒记录(非送达回执)");
    }
}
