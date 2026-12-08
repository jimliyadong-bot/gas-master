package com.ruoyi.web.controller.h5;

import java.util.Map;
import java.util.Set;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.gas.h5.H5UserContext;
import com.ruoyi.gas.service.impl.RefundApplicationService;
import com.ruoyi.gas.service.impl.RefundQueryService;
import org.springframework.web.bind.annotation.*;

/** Shiro anonymous bypass ONLY: /api/h5/c/** remains protected by H5AuthInterceptor. */
@Anonymous
@RestController
@RequestMapping("/api/h5/c/order")
public class H5RefundController extends BaseController {
    private final RefundApplicationService applications;
    private final RefundQueryService queries;
    public H5RefundController(RefundApplicationService applications,RefundQueryService queries) {
        this.applications=applications;this.queries=queries;
    }
    @PostMapping("/{orderNo}/refund")
    public AjaxResult apply(@PathVariable("orderNo") String orderNo,@RequestBody Map<String,Object> body) {
        if(body==null || !body.keySet().equals(Set.of("requestKey","reason"))
                || !(body.get("requestKey") instanceof String) || !(body.get("reason") instanceof String))
            return error("仅接受字符串requestKey和reason，不接受身份、金额或渠道参数");
        return success(applications.applyCustomer(H5UserContext.require(),orderNo,(String)body.get("requestKey"),(String)body.get("reason")));
    }
    @GetMapping("/{orderNo}/refund")
    public AjaxResult status(@PathVariable("orderNo") String orderNo,@RequestParam(value="requestKey",required=false) String requestKey) {
        return success(queries.customer(H5UserContext.require(),orderNo,requestKey));
    }
}
