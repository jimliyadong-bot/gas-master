package com.ruoyi.web.controller.gas;

import java.util.Map;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.shiro.authz.annotation.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.utils.poi.ExcelUtil;
import com.ruoyi.gas.domain.GasOrderReadRow;
import com.ruoyi.gas.service.OrderReadAuthorizer;
import com.ruoyi.gas.service.impl.OrderReadService;

@Controller
@RequestMapping("/gas/order")
@RequiresAuthentication
@RequiresPermissions("gas:order:list")
public class GasOrderReadController {
    private final OrderReadService orders;
    private final OrderReadAuthorizer auth;
    public GasOrderReadController(OrderReadService orders,OrderReadAuthorizer auth){this.orders=orders;this.auth=auth;}
    @ModelAttribute public void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");response.setHeader("Pragma","no-cache");response.setHeader("X-Content-Type-Options","nosniff");
    }
    @GetMapping public String page(){auth.requireStation(OrderReadService.LIST);return "gas/order/list";}
    @PostMapping("/list") @ResponseBody
    public TableDataInfo list(@RequestParam Map<String,String> filters,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize) {
        var result=orders.list(filters,pageNum,pageSize);return new TableDataInfo(result.rows(),result.total());
    }
    @GetMapping("/detail/{orderNo}") @RequiresPermissions("gas:order:query")
    public String detail(@PathVariable String orderNo,ModelMap model) {model.put("order",orders.detail(orderNo));return "gas/order/detail";}
    @GetMapping("/records/{orderNo}") @RequiresPermissions("gas:order:query") @ResponseBody
    public TableDataInfo records(@PathVariable String orderNo,@RequestParam String kind,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize) {
        var result=orders.records(orderNo,kind,pageNum,pageSize);return new TableDataInfo(result.rows(),result.total());
    }
    @PostMapping("/export") @RequiresPermissions("gas:order:export")
    public void export(@RequestParam Map<String,String> filters,HttpServletResponse response) {
        // Stream after scope/count checks; do not create a shared, unscoped /common/download artifact.
        var rows=orders.export(filters);new ExcelUtil<>(GasOrderReadRow.class).exportExcel(response,rows,"销售订单(非渠道到账)");
    }
}
