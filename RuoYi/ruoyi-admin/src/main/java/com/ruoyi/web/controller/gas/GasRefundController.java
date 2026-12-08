package com.ruoyi.web.controller.gas;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.shiro.authz.annotation.RequiresAuthentication;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.service.impl.RefundApplicationService;
import com.ruoyi.gas.service.impl.RefundQueryService;

/** Internal Shiro/cookie endpoints, not H5 or an open-platform API.
 * No @Log on these methods: session context must not enter request/response audit payloads.
 * Financial intent audit remains transactional in RefundApplicationService.
 */
@RestController
@RequestMapping("/gas/refund")
@RequiresAuthentication
@RequiresPermissions("gas:refund:apply")
public class GasRefundController extends BaseController {
    private final RefundAdminSessionGuard sessions;
    private final RefundApplicationService applications;
    private final RefundQueryService queries;
    public GasRefundController(RefundAdminSessionGuard sessions,RefundApplicationService applications,RefundQueryService queries) {
        this.sessions=sessions;this.applications=applications;this.queries=queries;
    }
    @GetMapping("/page")
    public org.springframework.web.servlet.ModelAndView page(
            @RequestParam(value="orderNo",defaultValue="") String orderNo,
            HttpServletRequest request,HttpServletResponse response) {
        protect(request,response);
        var context=sessions.issue(); // Fresh authorization; never put the refund nonce in the view model.
        if(!orderNo.isEmpty() && !orderNo.matches("[A-Za-z0-9_-]{1,64}"))
            throw new ServiceException("订单号格式不合法");
        return new org.springframework.web.servlet.ModelAndView("gas/refund/page",Map.of(
                "refundActorId",Long.toString(context.actorId()),"refundOrderNo",orderNo,
                "refundBasePath",request.getContextPath()));
    }
    @GetMapping("/context")
    public AjaxResult context(HttpServletRequest request,HttpServletResponse response) {
        protect(request,response);
        return success(sessions.issue());
    }
    @GetMapping("/order/{orderNo}")
    public AjaxResult status(@PathVariable("orderNo") String orderNo,
            @RequestParam(value="requestKey",required=false) String key,
            HttpServletRequest request,HttpServletResponse response) {
        protect(request,response);bind(request);
        return success(queries.admin(orderNo,key));
    }
    @PostMapping(value="/order/{orderNo}",consumes="application/json")
    public AjaxResult apply(@PathVariable("orderNo") String orderNo,@RequestBody Map<String,Object> body,
            HttpServletRequest request,HttpServletResponse response) {
        protect(request,response);bind(request);
        if(body==null || !body.keySet().equals(Set.of("requestKey","reason"))
                || !(body.get("requestKey") instanceof String) || !(body.get("reason") instanceof String))
            return error("仅接受字符串requestKey和reason，不接受身份、金额或渠道参数");
        return success(applications.applyAdmin(orderNo,(String)body.get("requestKey"),(String)body.get("reason")));
    }
    private void bind(HttpServletRequest request) {
        // Do not bind the secret header as a controller method argument (MVC argument tracing).
        String actor=request.getHeader("X-Refund-Actor"),context=request.getHeader("X-Refund-Context");
        if(actor==null || context==null)throw new ServiceException("缺少退款会话绑定头部");
        sessions.requireBound(actor(actor),context);
    }
    private static long actor(String value) {
        if(value==null || !value.matches("[1-9][0-9]{0,18}"))throw new ServiceException("后台页面身份标识不合法");
        try {return Long.parseLong(value);}catch(NumberFormatException invalid){throw new ServiceException("后台页面身份标识不合法");}
    }
    private static void protect(HttpServletRequest request,HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");response.setHeader("Pragma","no-cache");
        response.setHeader("X-Content-Type-Options","nosniff");
        String site=request.getHeader("Sec-Fetch-Site");
        if(site!=null && !Set.of("same-origin","none").contains(site))throw new ServiceException("退款入口仅允许同源访问");
        String origin=request.getHeader("Origin");
        if(origin==null)return; // Legacy/non-browser clients must still supply the session-bound nonce.
        try {
            URI uri=new URI(origin);
            int port=uri.getPort()<0?("https".equalsIgnoreCase(uri.getScheme())?443:80):uri.getPort();
            if(uri.getHost()==null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || !uri.getScheme().equalsIgnoreCase(request.getScheme()) || !uri.getHost().equalsIgnoreCase(request.getServerName())
                    || port!=request.getServerPort() || uri.getRawUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null
                    || (uri.getRawPath()!=null && !uri.getRawPath().isEmpty()))throw new IllegalArgumentException();
        } catch(Exception invalid) {throw new ServiceException("退款入口仅允许同源访问");}
    }
}
