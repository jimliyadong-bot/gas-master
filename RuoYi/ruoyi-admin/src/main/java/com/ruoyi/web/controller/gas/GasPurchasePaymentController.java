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
import com.ruoyi.gas.domain.GasPurchasePayment;
import com.ruoyi.gas.service.IGasPurchaseBatchService;
import com.ruoyi.gas.service.IGasPurchasePaymentService;

/**
 * 采购付款登记（只登记：金额、日期、方式、凭证，无审批流程）
 *
 * @author gas
 */
@Controller
@RequestMapping("/gas/purchase/payment")
public class GasPurchasePaymentController extends BaseController
{
    private String prefix = "gas/purchase/payment";

    @Autowired
    private IGasPurchasePaymentService paymentService;

    @Autowired
    private IGasPurchaseBatchService batchService;
    @Autowired
    private GasStationAccess stationAccess;
    @Autowired
    private GasManagementSupport records;

    @RequiresPermissions("gas:payment:list")
    @GetMapping()
    public String payment()
    {
        stationAccess.scopedStationId("gas:payment:list");
        return prefix + "/payment";
    }

    @RequiresPermissions("gas:payment:list")
    @PostMapping("/list")
    @ResponseBody
    public TableDataInfo list(GasPurchasePayment payment)
    {
        stationAccess.scope(payment, "gas:payment:list");
        GasManagementSupport.page();
        List<GasPurchasePayment> list = paymentService.selectPaymentList(payment);
        records.actions(list, GasPurchasePayment::getStationId, "gas:payment:list", "gas:payment:remove");
        return getDataTable(list);
    }

    @Log(title = "采购付款", businessType = BusinessType.EXPORT)
    @RequiresPermissions("gas:payment:export")
    @PostMapping("/export")
    @ResponseBody
    public void export(GasPurchasePayment payment, HttpServletResponse response)
    {
        stationAccess.scope(payment, "gas:payment:list", "gas:payment:export");
        GasManagementSupport.export(response, GasPurchasePayment.class, () -> paymentService.selectPaymentList(payment), "采购付款登记(非转账)");
    }

    @RequiresPermissions("gas:payment:add")
    @GetMapping("/add")
    public String add(ModelMap mmap)
    {
        GasPurchaseBatch query = new GasPurchaseBatch();
        stationAccess.scope(query, "gas:payment:list", "gas:payment:add");
        mmap.put("batches", batchService.selectBatchList(query));
        return prefix + "/add";
    }

    @Log(title = "采购付款", businessType = BusinessType.INSERT)
    @RequiresPermissions("gas:payment:add")
    @PostMapping("/add")
    @ResponseBody
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult addSave(@Validated GasPurchasePayment payment)
    {
        records.batch(payment.getBatchId(), true, "gas:payment:list", "gas:payment:add");
        payment.setCreateBy(getLoginName());
        return toAjax(paymentService.insertPayment(payment));
    }

    @Log(title = "采购付款", businessType = BusinessType.DELETE)
    @RequiresPermissions("gas:payment:remove")
    @PostMapping("/remove")
    @ResponseBody
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult remove(String ids)
    {
        Long[] paymentIds = GasManagementSupport.ids(ids);
        records.lockPaymentBatches(paymentIds, "gas:payment:list", "gas:payment:remove");
        return toAjax(paymentService.deletePaymentByIds(paymentIds));
    }
}
