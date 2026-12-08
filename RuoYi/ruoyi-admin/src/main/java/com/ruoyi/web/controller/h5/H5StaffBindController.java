package com.ruoyi.web.controller.h5;

import java.util.Map;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;

/** Retired endpoint: never authenticates or stores a backend password. */
@Anonymous
@RestController
@RequestMapping("/api/h5/staff")
public class H5StaffBindController {
    @PostMapping("/bind")
    public AjaxResult bind(@RequestBody(required=false) Map<String,String> ignored){
        return AjaxResult.error("后台账号密码绑定已停用，请先验证手机号，再联系后台分配岗位和站点");
    }
}
