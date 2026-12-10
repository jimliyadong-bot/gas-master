package com.gas.web.controller.gas;

import java.util.List;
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
import com.gas.common.annotation.Log;
import com.gas.common.core.controller.BaseController;
import com.gas.common.core.domain.AjaxResult;
import com.gas.common.core.page.TableDataInfo;
import com.gas.common.enums.BusinessType;
import com.gas.common.utils.StringUtils;
import com.gas.common.utils.poi.ExcelUtil;
import com.gas.gas.domain.GasGun;
import com.gas.gas.domain.GasStation;
import com.gas.gas.service.IGasGunService;
import com.gas.gas.service.IGasStationService;

/**
 * 枪号管理
 *
 * @author gas
 */
@Controller
@RequestMapping("/gas/gun")
public class GasGunController extends BaseController
{
    @Autowired private GasStationAccess access;

    private String prefix = "gas/gun";

    @Autowired
    private IGasGunService gunService;

    @Autowired
    private IGasStationService stationService;

    @RequiresPermissions("gas:gun:list")
    @GetMapping()
    public String gun()
    {
        access.scopedStationId("gas:gun:list");
        return prefix + "/gun";
    }

    @RequiresPermissions("gas:gun:list")
    @PostMapping("/list")
    @ResponseBody
    public TableDataInfo list(GasGun gun)
    {
        Long scope = access.scopedStationId("gas:gun:list");
        if (scope != null) gun.setStationId(scope);
        startPage();
        List<GasGun> list = gunService.selectGunList(gun);
        return getDataTable(list);
    }

    @Log(title = "枪号管理", businessType = BusinessType.EXPORT)
    @RequiresPermissions("gas:gun:export")
    @PostMapping("/export")
    @ResponseBody
    public AjaxResult export(GasGun gun)
    {
        Long scope = access.scopedStationId("gas:gun:list", "gas:gun:export");
        if (scope != null) gun.setStationId(scope);
        List<GasGun> list = GasManagementSupport.exportRows(() -> gunService.selectGunList(gun));
        ExcelUtil<GasGun> util = new ExcelUtil<GasGun>(GasGun.class);
        return util.exportExcel(list, "枪号数据");
    }

    @Log(title = "枪号管理", businessType = BusinessType.DELETE)
    @RequiresPermissions("gas:gun:remove")
    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @PostMapping("/remove")
    @ResponseBody
    public AjaxResult remove(String ids)
    {
        Long scope = access.scopedStationId("gas:gun:remove");
        if (StringUtils.isEmpty(ids))
        {
            return error("请选择要删除的枪号");
        }
        Long[] targets = GasManagementSupport.ids(ids);
        for (Long id : targets) checkGun(scope, id);
        return toAjax(gunService.deleteGunByIds(targets));
    }

    /**
     * 新增枪
     */
    @RequiresPermissions("gas:gun:add")
    @GetMapping("/add")
    public String add(ModelMap mmap)
    {
        mmap.put("stations", activeStations(access.scopedStationId("gas:gun:add")));
        return prefix + "/add";
    }

    @Log(title = "枪号管理", businessType = BusinessType.INSERT)
    @RequiresPermissions("gas:gun:add")
    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @PostMapping("/add")
    @ResponseBody
    public AjaxResult addSave(@Validated GasGun gun)
    {
        access.requireStation(gun.getStationId(), "gas:gun:add");
        if (!gunService.checkGunUnique(gun))
        {
            return error("新增失败，该站点下已存在枪号[" + gun.getGunNo() + "]");
        }
        gun.setCreateBy(getLoginName());
        return toAjax(gunService.insertGun(gun));
    }

    /**
     * 修改枪
     */
    @RequiresPermissions("gas:gun:edit")
    @GetMapping("/edit/{gunId}")
    public String edit(@PathVariable("gunId") Long gunId, ModelMap mmap)
    {
        Long scope = access.scopedStationId("gas:gun:edit");
        mmap.put("gun", checkGun(scope, gunId));
        mmap.put("stations", activeStations(scope));
        return prefix + "/edit";
    }

    @Log(title = "枪号管理", businessType = BusinessType.UPDATE)
    @RequiresPermissions("gas:gun:edit")
    @org.springframework.transaction.annotation.Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    @PostMapping("/edit")
    @ResponseBody
    public AjaxResult editSave(@Validated GasGun gun)
    {
        Long scope = access.scopedStationId("gas:gun:edit");
        GasGun current = checkGun(scope, gun.getGunId());
        if (!current.getStationId().equals(gun.getStationId())) return error("不允许更换枪的所属站点");
        if (!gunService.checkGunUnique(gun))
        {
            return error("修改失败，该站点下已存在枪号[" + gun.getGunNo() + "]");
        }
        gun.setUpdateBy(getLoginName());
        return toAjax(gunService.updateGun(gun));
    }

    /**
     * 校验站点下枪号唯一
     */
    @RequiresPermissions("gas:gun:list")
    @PostMapping("/checkGunUnique")
    @ResponseBody
    public boolean checkGunUnique(GasGun gun)
    {
        access.requireStation(gun.getStationId(), "gas:gun:list");
        return gunService.checkGunUnique(gun);
    }

    private GasGun checkGun(Long scope, Long gunId)
    {
        GasGun gun = gunService.selectGunById(gunId);
        GasStationAccess.check(scope, gun == null ? null : gun.getStationId());
        return gun;
    }

    private List<GasStation> activeStations(Long scope)
    {
        GasStation query = new GasStation();
        query.setStationId(scope);
        query.setStatus("0");
        return stationService.selectStationList(query);
    }
}
