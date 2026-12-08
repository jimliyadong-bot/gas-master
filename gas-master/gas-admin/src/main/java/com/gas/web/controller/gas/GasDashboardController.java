package com.gas.web.controller.gas;

import jakarta.servlet.http.HttpServletResponse;
import org.apache.shiro.authz.annotation.RequiresAuthentication;
import org.springframework.web.bind.annotation.*;
import com.gas.common.core.domain.AjaxResult;

@RestController
@RequestMapping("/gas/dashboard")
@RequiresAuthentication
public class GasDashboardController {
    private final GasDashboardService service;
    public GasDashboardController(GasDashboardService service) {this.service=service;}

    @GetMapping
    public AjaxResult data(@RequestParam(defaultValue="TODAY") String period,
            @RequestParam(defaultValue="7") int trendDays, @RequestParam(required=false) Long stationId,
            @RequestParam(defaultValue="1") int inventoryPage, HttpServletResponse response) {
        response.setHeader("Cache-Control","no-store");
        response.setHeader("Pragma","no-cache");
        return AjaxResult.success(service.read(period,trendDays,stationId,inventoryPage));
    }
}
