package com.ruoyi.web.controller.gas;

import java.util.List;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ModelMap;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.core.text.Convert;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.common.utils.poi.ExcelUtil;
import com.ruoyi.gas.domain.GasPurchaseBatch;
import com.ruoyi.gas.domain.GasStation;
import com.ruoyi.gas.service.IGasPurchaseBatchService;
import com.ruoyi.gas.service.IGasStationService;

/**
 * 采购批次管理（采购商 + 站点 + 气种，票据状态维护）
 *
 * @author gas
 */
@Controller
@RequestMapping("/gas/purchase/batch")
public class GasPurchaseBatchController extends BaseController
{
    private String prefix = "gas/purchase/batch";

    @Autowired
    private IGasPurchaseBatchService batchService;

    @Autowired
    private IGasStationService stationService;

    @Autowired
    private GasStationAccess stationAccess;

    @Autowired
    private GasManagementSupport records;

    @RequiresPermissions("gas:batch:list")
    @GetMapping()
    public String batch(ModelMap mmap)
    {
        mmap.put("stations", activeStations("gas:batch:list"));
        return prefix + "/batch";
    }

    @RequiresPermissions("gas:batch:list")
    @PostMapping("/list")
    @ResponseBody
    public TableDataInfo list(GasPurchaseBatch batch)
    {
        scopeBatch(batch, "gas:batch:list");
        GasManagementSupport.page();
        List<GasPurchaseBatch> list = batchService.selectBatchList(batch);
        records.actions(list, GasPurchaseBatch::getStationId, "gas:batch:list", "gas:batch:edit", "gas:batch:remove", "gas:batch:invoice");
        return getDataTable(list);
    }

    @Log(title = "采购批次", businessType = BusinessType.EXPORT)
    @RequiresPermissions("gas:batch:export")
    @PostMapping("/export")
    @ResponseBody
    public void export(GasPurchaseBatch batch, HttpServletResponse response)
    {
        scopeBatch(batch, "gas:batch:list", "gas:batch:export");
        GasManagementSupport.export(response, GasPurchaseBatch.class, () -> batchService.selectBatchList(batch), "采购批次数据");
    }

    @RequiresPermissions("gas:batch:add")
    @GetMapping("/add")
    public String add(ModelMap mmap)
    {
        mmap.put("stations", activeStations("gas:batch:list", "gas:batch:add"));
        mmap.put("nextBatchNo", batchService.generateBatchNo());
        return prefix + "/add";
    }

    @Log(title = "采购批次", businessType = BusinessType.INSERT)
    @RequiresPermissions("gas:batch:add")
    @PostMapping("/add")
    @ResponseBody
    public AjaxResult addSave(@Validated GasPurchaseBatch batch)
    {
        stationAccess.requireStation(batch.getStationId(), "gas:batch:list", "gas:batch:add");
        if (!batchService.checkBatchNoUnique(batch))
        {
            return error("新增采购批次失败，批次号已存在");
        }
        batch.setCreateBy(getLoginName());
        return toAjax(batchService.insertBatch(batch));
    }

    @RequiresPermissions("gas:batch:edit")
    @GetMapping("/edit/{batchId}")
    public String edit(@PathVariable("batchId") Long batchId, ModelMap mmap)
    {
        mmap.put("batch", records.batch(batchId, false, "gas:batch:list", "gas:batch:edit"));
        mmap.put("stations", activeStations("gas:batch:list", "gas:batch:edit"));
        return prefix + "/edit";
    }

    @Log(title = "采购批次", businessType = BusinessType.UPDATE)
    @RequiresPermissions("gas:batch:edit")
    @PostMapping("/edit")
    @ResponseBody
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult editSave(@Validated GasPurchaseBatch batch)
    {
        records.batch(batch.getBatchId(), true, "gas:batch:list", "gas:batch:edit");
        stationAccess.requireStation(batch.getStationId(), "gas:batch:list", "gas:batch:edit");
        if (!batchService.checkBatchNoUnique(batch))
        {
            return error("修改采购批次失败，批次号已存在");
        }
        batch.setUpdateBy(getLoginName());
        return toAjax(batchService.updateBatch(batch));
    }

    @Log(title = "采购批次", businessType = BusinessType.DELETE)
    @RequiresPermissions("gas:batch:remove")
    @PostMapping("/remove")
    @ResponseBody
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult remove(String ids)
    {
        stationAccess.scopedStationId("gas:batch:list", "gas:batch:remove");
        Long[] batchIds = GasManagementSupport.ids(ids);
        for (Long batchId : batchIds)
        {
            records.batch(batchId, true, "gas:batch:list", "gas:batch:remove");
        }
        return toAjax(batchService.deleteBatchByIds(batchIds));
    }

    /**
     * 维护票据状态（改为已开票需填发票号；本接口不发送短信或启用提醒调度）
     */
    @RequiresPermissions("gas:batch:invoice")
    @GetMapping("/invoice/{batchId}")
    public String invoice(@PathVariable("batchId") Long batchId, ModelMap mmap)
    {
        mmap.put("batch", records.batch(batchId, false, "gas:batch:list", "gas:batch:invoice"));
        return prefix + "/invoice";
    }

    @Log(title = "采购批次-票据状态", businessType = BusinessType.UPDATE)
    @RequiresPermissions("gas:batch:invoice")
    @PostMapping("/invoice")
    @ResponseBody
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult invoice(Long batchId, String invoiceStatus, String invoiceNo)
    {
        records.batch(batchId, true, "gas:batch:list", "gas:batch:invoice");
        return toAjax(batchService.updateBatchInvoice(batchId, invoiceStatus, invoiceNo, getLoginName()));
    }

    @RequiresPermissions("gas:batch:list")
    @PostMapping("/checkBatchNoUnique")
    @ResponseBody
    public boolean checkBatchNoUnique(GasPurchaseBatch batch)
    {
        if (batch.getBatchId() == null) stationAccess.scopedStationId("gas:batch:list", "gas:batch:add");
        else records.batch(batch.getBatchId(), false, "gas:batch:list", "gas:batch:edit");
        return batchService.checkBatchNoUnique(batch);
    }

    private void scopeBatch(GasPurchaseBatch batch, String... permissions)
    {
        stationAccess.scope(batch, permissions);
    }

    private List<GasStation> activeStations(String... permissions)
    {
        GasStation query = new GasStation();
        query.setStatus("0");
        Long scoped = stationAccess.scopedStationId(permissions);
        if (scoped != null)
        {
            query.setStationId(scoped);
        }
        return stationService.selectStationList(query);
    }
}
