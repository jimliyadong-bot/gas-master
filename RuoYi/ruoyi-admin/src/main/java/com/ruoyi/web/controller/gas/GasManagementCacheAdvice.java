package com.ruoyi.web.controller.gas;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice(assignableTypes={GasPurchaseBatchController.class,GasPurchaseReceiptController.class,
    GasPurchasePaymentController.class,GasInventoryPoolController.class,GasInventoryTraceController.class,
    GasRemindController.class,GasShiftController.class})
public class GasManagementCacheAdvice {
    @ModelAttribute public void noStore(HttpServletResponse response) { response.setHeader("Cache-Control","no-store"); }
}
