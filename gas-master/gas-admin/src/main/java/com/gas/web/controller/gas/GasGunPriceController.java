package com.gas.web.controller.gas;

import java.util.Date;
import java.util.List;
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
import com.gas.common.utils.DateUtils;
import com.gas.common.utils.StringUtils;
import com.gas.gas.domain.GasGun;
import com.gas.gas.domain.GasGunPrice;
import com.gas.gas.service.IGasGunPriceService;
import com.gas.gas.service.IGasGunService;

/**
 * 枪价管理（按枪维护销售价格，带生效时间，新价自动结束旧价，历史保留）
 *
 * @author gas
 */
@Controller
@RequestMapping("/gas/price")
public class GasGunPriceController extends BaseController
{
    @Autowired private GasStationAccess access;

    private String prefix = "gas/price";

    @Autowired
    private IGasGunPriceService priceService;

    @Autowired
    private IGasGunService gunService;

    @RequiresPermissions("gas:price:list")
    @GetMapping()
    public String price(ModelMap mmap)
    {
        Long scope = access.scopedStationId("gas:price:list");
        // 供筛选用的正常站点与枪列表
        GasGun query = new GasGun();
        query.setStationId(scope);
        query.setStatus("0");
        mmap.put("guns", gunService.selectGunList(query));
        return prefix + "/price";
    }

    @RequiresPermissions("gas:price:list")
    @PostMapping("/list")
    @ResponseBody
    public TableDataInfo list(GasGunPrice price)
    {
        Long scope = access.scopedStationId("gas:price:list");
        if (scope != null) price.setStationId(scope);
        startPage();
        List<GasGunPrice> list = priceService.selectPriceList(price);
        return getDataTable(list);
    }

    @Log(title = "枪价管理", businessType = BusinessType.DELETE)
    @RequiresPermissions("gas:price:remove")
    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @PostMapping("/remove")
    @ResponseBody
    public AjaxResult remove(String ids)
    {
        Long scope = access.scopedStationId("gas:price:remove");
        if (StringUtils.isEmpty(ids))
        {
            return error("请选择要删除的价格记录");
        }
        Long[] targets = GasManagementSupport.ids(ids);
        for (Long id : targets)
        {
            GasGunPrice price = priceService.selectPriceById(id);
            GasStationAccess.check(scope, price == null ? null : price.getStationId());
        }
        return toAjax(priceService.deletePriceByIds(targets));
    }

    /**
     * 新增枪价（只增不改：新价生效时自动结束旧价）
     */
    @RequiresPermissions("gas:price:add")
    @GetMapping("/add")
    public String add(ModelMap mmap)
    {
        GasGun query = new GasGun();
        query.setStationId(access.scopedStationId("gas:price:add"));
        query.setStatus("0");
        mmap.put("guns", gunService.selectGunList(query));
        mmap.put("now", DateUtils.parseDateToStr(DateUtils.YYYY_MM_DD_HH_MM_SS, new Date()));
        return prefix + "/add";
    }

    @Log(title = "枪价管理", businessType = BusinessType.INSERT)
    @RequiresPermissions("gas:price:add")
    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @PostMapping("/add")
    @ResponseBody
    public AjaxResult addSave(@Validated GasGunPrice price)
    {
        GasGun gun = gunService.selectGunById(price.getGunId());
        access.requireStation(gun == null ? null : gun.getStationId(), "gas:price:add");
        price.setCreateBy(getLoginName());
        return toAjax(priceService.insertPrice(price));
    }
}
