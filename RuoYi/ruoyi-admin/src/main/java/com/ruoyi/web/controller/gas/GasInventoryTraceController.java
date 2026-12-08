package com.ruoyi.web.controller.gas;

import java.util.List;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.poi.ExcelUtil;
import com.ruoyi.gas.domain.GasConsumptionTrace;
import com.ruoyi.gas.domain.GasAllocationTrace;
import com.ruoyi.gas.mapper.GasInventoryTraceMapper;

/** Same station boundary on list, detail and exports; no write or retry endpoints. */
@Controller
@RequestMapping("/gas/inventory/trace")
public class GasInventoryTraceController extends BaseController
{
    private final GasInventoryTraceMapper mapper;
    private final GasStationAccess access;
    public GasInventoryTraceController(GasInventoryTraceMapper mapper, GasStationAccess access)
    {
        this.mapper=mapper;
        this.access=access;
    }

    @RequiresPermissions("gas:inventory:list")
    @GetMapping
    public String page() { access.scopedStationId("gas:inventory:list"); return "gas/inventory/trace"; }

    private GasConsumptionTrace scope(GasConsumptionTrace filter, String... permissions)
    {
        filter.setScopeStationId(access.scopedStationId(permissions));
        return filter;
    }

    @RequiresPermissions("gas:inventory:list")
    @PostMapping("/list")
    @ResponseBody
    public TableDataInfo list(GasConsumptionTrace filter)
    {
        scope(filter, "gas:inventory:list");
        GasManagementSupport.page();
        return getDataTable(mapper.selectConsumptions(filter));
    }

    @RequiresPermissions({"gas:inventory:list","gas:inventory:query"})
    @PostMapping("/export")
    @ResponseBody
    public void export(GasConsumptionTrace filter, HttpServletResponse response)
    {
        scope(filter, "gas:inventory:list", "gas:inventory:query");
        GasManagementSupport.export(response, GasConsumptionTrace.class, () -> mapper.selectConsumptions(filter), "完整消耗追溯");
    }

    private GasConsumptionTrace requireOrder(Long orderId, String... permissions)
    {
        GasConsumptionTrace filter=new GasConsumptionTrace();
        filter.setOrderId(orderId);
        List<GasConsumptionTrace> rows=mapper.selectConsumptions(scope(filter, permissions));
        if(rows.isEmpty()) throw new ServiceException("消耗记录不存在或无权访问");
        return rows.get(0);
    }

    @RequiresPermissions("gas:inventory:list")
    @GetMapping("/{orderId}")
    public String detail(@PathVariable Long orderId, ModelMap model)
    {
        model.put("consumption",requireOrder(orderId, "gas:inventory:list"));
        return "gas/inventory/allocations";
    }

    @RequiresPermissions("gas:inventory:list")
    @PostMapping("/{orderId}/allocations")
    @ResponseBody
    public TableDataInfo allocations(@PathVariable Long orderId)
    {
        GasConsumptionTrace row=requireOrder(orderId, "gas:inventory:list");
        GasManagementSupport.page();
        return getDataTable(mapper.selectAllocations(orderId,row.getStationId()));
    }

    @RequiresPermissions({"gas:inventory:list","gas:inventory:query"})
    @PostMapping("/{orderId}/export")
    @ResponseBody
    public void exportAllocations(@PathVariable Long orderId, HttpServletResponse response)
    {
        GasConsumptionTrace row=requireOrder(orderId, "gas:inventory:list", "gas:inventory:query");
        GasManagementSupport.export(response, GasAllocationTrace.class, () -> mapper.selectAllocations(orderId,row.getStationId()), "分摊事件追溯");
    }
}
