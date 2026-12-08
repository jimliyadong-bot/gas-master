package com.ruoyi.web.controller.gas;

import java.math.BigDecimal;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.service.IInventoryService;

/** Read and mutation scopes intersect with inventory:list. Inventory service owns all accounting writes. */
@Controller
@RequestMapping("/gas/inventory")
public class GasInventoryPoolController extends BaseController {
    private static final String PREFIX="gas/inventory";
    private final IInventoryService inventoryService;
    private final GasStationAccess access;
    private final GasManagementSupport records;
    public GasInventoryPoolController(IInventoryService inventoryService,GasStationAccess access,GasManagementSupport records) {
        this.inventoryService=inventoryService;this.access=access;this.records=records;
    }
    @RequiresPermissions("gas:inventory:list") @GetMapping
    public String pool() { access.scopedStationId("gas:inventory:list");return PREFIX+"/pool"; }
    @RequiresPermissions("gas:inventory:list") @PostMapping("/pool/list") @ResponseBody
    public TableDataInfo poolList(GasInventoryPool pool) {
        access.scope(pool,"gas:inventory:list");GasManagementSupport.page();
        var rows=inventoryService.selectPoolList(pool);
        records.actions(rows,GasInventoryPool::getStationId,"gas:inventory:list","gas:inventory:adjust","gas:inventory:alert");
        return getDataTable(rows);
    }
    @RequiresPermissions("gas:inventory:export") @PostMapping("/pool/export")
    @Log(title="库存池",businessType=BusinessType.EXPORT)
    public void exportPools(GasInventoryPool pool,HttpServletResponse response) {
        access.scope(pool,"gas:inventory:list","gas:inventory:export");
        GasManagementSupport.export(response,GasInventoryPool.class,()->inventoryService.selectPoolList(pool),"本站独立库存池");
    }
    @RequiresPermissions("gas:inventory:list") @GetMapping("/pool/receipts/{poolId}") @ResponseBody
    public AjaxResult receipts(@PathVariable Long poolId) {
        var pool=records.pool(poolId,"gas:inventory:list");
        return success(inventoryService.selectReceiptListOfPool(pool.getStationId(),pool.getGasType()));
    }
    @RequiresPermissions("gas:inventory:list") @GetMapping("/ledger")
    public String ledger() { access.scopedStationId("gas:inventory:list");return PREFIX+"/ledger"; }
    @RequiresPermissions("gas:inventory:list") @PostMapping("/ledger/list") @ResponseBody
    public TableDataInfo ledgerList(GasInventoryLedger ledger) {
        access.scope(ledger,"gas:inventory:list");GasManagementSupport.page();return getDataTable(inventoryService.selectLedgerList(ledger));
    }
    @RequiresPermissions("gas:inventory:export") @PostMapping("/ledger/export")
    @Log(title="库存流水",businessType=BusinessType.EXPORT)
    public void exportLedger(GasInventoryLedger ledger,HttpServletResponse response) {
        access.scope(ledger,"gas:inventory:list","gas:inventory:export");
        GasManagementSupport.export(response,GasInventoryLedger.class,()->inventoryService.selectLedgerList(ledger),"库存流水(保留调整留痕)");
    }
    @RequiresPermissions("gas:inventory:adjust") @GetMapping("/adjust/{poolId}")
    public String adjust(@PathVariable Long poolId,ModelMap model) {
        var pool=records.pool(poolId,"gas:inventory:list","gas:inventory:adjust");
        model.put("pool",pool);model.put("receipts",inventoryService.selectReceiptListOfPool(pool.getStationId(),pool.getGasType()));return PREFIX+"/adjust";
    }
    @RequiresPermissions("gas:inventory:adjust") @PostMapping("/adjust") @ResponseBody
    @Log(title="库存调整",businessType=BusinessType.UPDATE)
    public AjaxResult adjustSave(Long poolId,Long receiptId,BigDecimal qty,String reason) {
        var pool=records.pool(poolId,"gas:inventory:list","gas:inventory:adjust");
        inventoryService.adjust(pool.getStationId(),pool.getGasType(),receiptId,qty,reason,getLoginName());return success();
    }
    @RequiresPermissions("gas:inventory:alert") @GetMapping("/alert/{poolId}")
    public String alert(@PathVariable Long poolId,ModelMap model) {
        model.put("pool",records.pool(poolId,"gas:inventory:list","gas:inventory:alert"));return PREFIX+"/alert";
    }
    @RequiresPermissions("gas:inventory:alert") @PostMapping("/alert") @ResponseBody
    @Log(title="库存预警设置",businessType=BusinessType.UPDATE)
    public AjaxResult alertSave(Long poolId,BigDecimal alertThreshold) {
        records.pool(poolId,"gas:inventory:list","gas:inventory:alert");return toAjax(inventoryService.updateAlertThreshold(poolId,alertThreshold));
    }
}
