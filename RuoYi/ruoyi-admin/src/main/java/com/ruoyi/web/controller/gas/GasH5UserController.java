package com.ruoyi.web.controller.gas;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import jakarta.servlet.http.*;
import org.apache.shiro.authz.annotation.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.constant.ShiroConstants;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.core.page.TableDataInfo;
import com.ruoyi.common.utils.ShiroUtils;
import com.ruoyi.gas.identity.*;
import static com.ruoyi.gas.identity.H5Identity.require;

@Controller
@RequestMapping("/gas/h5User")
@RequiresAuthentication
@RequiresPermissions("gas:h5User:list")
public class GasH5UserController {
    private final H5IdentityAdminService service;
    public GasH5UserController(H5IdentityAdminService service){this.service=service;}
    @ModelAttribute public void noStore(HttpServletResponse response){response.setHeader("Cache-Control","no-store");response.setHeader("Pragma","no-cache");response.setHeader("X-Content-Type-Options","nosniff");}
    @GetMapping public String page(ModelMap model){model.put("identityAdminId",Long.toString(service.pageAccess().adminId()));return "gas/h5User/list";}
    @PostMapping("/list") @ResponseBody
    public TableDataInfo list(@RequestParam Map<String,String> filters,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize){
        var result=service.list(filters,pageNum,pageSize);return new TableDataInfo(result.rows(),result.total());
    }
    @GetMapping("/{id}") @ResponseBody @RequiresPermissions("gas:h5User:query")
    public AjaxResult detail(@PathVariable long id){return AjaxResult.success(service.detail(id));}
    @GetMapping("/{id}/audit") @ResponseBody @RequiresPermissions("gas:h5User:audit")
    public AjaxResult audit(@PathVariable long id,@RequestParam(defaultValue="1") int pageNum,@RequestParam(defaultValue="20") int pageSize){return AjaxResult.success(service.audits(id,pageNum,pageSize));}
    @GetMapping("/stations") @ResponseBody @RequiresPermissions("gas:h5User:bind")
    public AjaxResult stations(){return AjaxResult.success(service.stations());}
    @PostMapping("/change") @ResponseBody
    public AjaxResult change(@RequestBody H5Identity.Command command,@RequestHeader("X-H5-Admin-Id") long expectedAdmin,HttpServletRequest request){
        // Service checks action-specific fresh permissions; cached Shiro annotations are not the boundary.
        checkCsrf(request);
        try { return AjaxResult.success(service.change(command,expectedAdmin)); }
        catch(H5Identity.Rejected rejected) {
            // Proxy rollback completed and service confirmed no matching committed request first.
            // Auth/scope-before-lookup and infrastructure errors never erase an unknown old request.
            AjaxResult result=AjaxResult.error(rejected.getMessage());
            if(command!=null){result.put("identityRejected",true);result.put("requestId",command.requestId());result.put("memberId",Long.toString(command.memberId()));}
            return result;
        }
    }
    static void checkCsrf(HttpServletRequest request){
        var subject=ShiroUtils.getSubject();
        require(subject!=null && subject.isAuthenticated(),"请先登录后台");
        var session=subject.getSession(false);require(session!=null,"后台会话已失效");
        Object expected=session.getAttribute(ShiroConstants.CSRF_TOKEN);
        String supplied=request.getHeader(ShiroConstants.X_CSRF_TOKEN);
        require(expected instanceof String && !((String)expected).isBlank() && supplied!=null
            && MessageDigest.isEqual(((String)expected).getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)),"安全验证失败，请刷新页面");
        require(!"cross-site".equalsIgnoreCase(request.getHeader("Sec-Fetch-Site")),"禁止跨站提交");
    }
}
