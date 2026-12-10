package com.gas.web.controller.gas;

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
import com.gas.common.annotation.Log;
import com.gas.common.core.controller.BaseController;
import com.gas.common.core.domain.AjaxResult;
import com.gas.common.core.page.TableDataInfo;
import com.gas.common.enums.BusinessType;
import com.gas.common.utils.poi.ExcelUtil;
import com.gas.gas.domain.GasPurchaseBatch;
import com.gas.gas.domain.GasPurchaseReceipt;
import com.gas.gas.service.IGasPurchaseBatchService;
import com.gas.gas.service.IGasPurchaseReceiptService;
import com.gas.gas.service.IInventoryService;

/**
 * 到货入库（登记后经 InventoryService 入库：池累计 + IN 流水）
 *
 * @author gas
 */
@Controller
@RequestMapping("/gas/purchase/receipt")
public class GasPurchaseReceiptController extends BaseController
{
    private String prefix = "gas/purchase/receipt";

    @Autowired private AdminWriteRequests writeRequests;

    @Autowired
    private IGasPurchaseReceiptService receiptService;

    @Autowired
    private IGasPurchaseBatchService batchService;

    @Autowired
    private IInventoryService inventoryService;

    @Autowired
    private GasStationAccess stationAccess;
    @Autowired
    private GasManagementSupport records;

    @RequiresPermissions("gas:receipt:list")
    @GetMapping()
    public String receipt()
    {
        stationAccess.scopedStationId("gas:receipt:list");
        return prefix + "/receipt";
    }

    @RequiresPermissions("gas:receipt:list")
    @PostMapping("/list")
    @ResponseBody
    public TableDataInfo list(GasPurchaseReceipt receipt)
    {
        stationAccess.scope(receipt, "gas:receipt:list");
        GasManagementSupport.page();
        List<GasPurchaseReceipt> list = receiptService.selectReceiptList(receipt);
        return getDataTable(list);
    }

    @Log(title = "到货入库", businessType = BusinessType.EXPORT)
    @RequiresPermissions("gas:receipt:export")
    @PostMapping("/export")
    @ResponseBody
    public void export(GasPurchaseReceipt receipt, HttpServletResponse response)
    {
        stationAccess.scope(receipt, "gas:receipt:list", "gas:receipt:export");
        GasManagementSupport.export(response, GasPurchaseReceipt.class, () -> receiptService.selectReceiptList(receipt), "到货入库数据");
    }

    @RequiresPermissions("gas:receipt:add")
    @GetMapping("/add")
    public String add(ModelMap mmap)
    {
        GasPurchaseBatch query = new GasPurchaseBatch();
        stationAccess.scope(query, "gas:receipt:list", "gas:receipt:add");
        mmap.put("batches", batchService.selectBatchList(query));
        return prefix + "/add";
    }

    /**
     * 到货登记 = 新增到货记录 + 入库（池累计/流水），同一事务
     */
    @Log(title = "到货入库", businessType = BusinessType.INSERT)
    @RequiresPermissions("gas:receipt:add")
    @PostMapping("/add")
    @ResponseBody
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AjaxResult addSave(@Validated GasPurchaseReceipt receipt, String requestId)
    {
        records.batch(receipt.getBatchId(), true, "gas:receipt:list", "gas:receipt:add");
        receipt.setCreateBy(getLoginName());
        long id = writeRequests.execute(getUserId(), "RECEIPT", requestId,
                () -> inventoryService.receive(receipt).getReceiptId(),
                receipt.getBatchId(), receipt.getQty(), receipt.getReceivedAt(), receipt.getRemark());
        AjaxResult result = success("到货登记成功");
        result.put("receiptId", id);
        return result;
    }
}
