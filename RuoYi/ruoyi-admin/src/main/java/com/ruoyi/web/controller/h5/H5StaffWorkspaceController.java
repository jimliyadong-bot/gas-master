package com.ruoyi.web.controller.h5;

import jakarta.servlet.http.HttpServletResponse;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.gas.h5.H5UserContext;
import com.ruoyi.gas.service.impl.StaffWorkspaceService;
import org.springframework.web.bind.annotation.*;

/** JWT interceptor plus fresh service-level staff/binding/station/shift checks. */
@Anonymous
@RestController
@RequestMapping("/api/h5/s")
public class H5StaffWorkspaceController {
    private final StaffWorkspaceService service;
    public H5StaffWorkspaceController(StaffWorkspaceService service) { this.service = service; }
    @ModelAttribute
    public void noStore(HttpServletResponse response) { response.setHeader("Cache-Control", "no-store"); }
    @GetMapping("/orders/pending")
    public AjaxResult pending(@RequestParam(defaultValue="PAID") String status, @RequestParam(defaultValue="1") int page) {
        return AjaxResult.success(service.pending(H5UserContext.require(), status, page));
    }
    @GetMapping("/shifts/history")
    public AjaxResult history(@RequestParam(defaultValue="1") int page) {
        return AjaxResult.success(service.history(H5UserContext.require(), page));
    }
    @GetMapping("/shift/{shiftId}/summary")
    public AjaxResult summary(@PathVariable Long shiftId) {
        return AjaxResult.success(service.summary(H5UserContext.require(), shiftId));
    }
}
