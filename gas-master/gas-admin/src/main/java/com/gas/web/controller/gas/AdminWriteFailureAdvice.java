package com.gas.web.controller.gas;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.annotation.Order;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import com.gas.common.core.domain.AjaxResult;
import com.gas.common.exception.ServiceException;

@Order(0)
@RestControllerAdvice(assignableTypes = {GasPurchaseReceiptController.class, GasPurchasePaymentController.class, GasCouponController.class})
public class AdminWriteFailureAdvice {
    private final com.gas.framework.web.exception.GlobalExceptionHandler global;
    public AdminWriteFailureAdvice(com.gas.framework.web.exception.GlobalExceptionHandler global) { this.global = global; }

    @ExceptionHandler({ServiceException.class, BindException.class})
    public Object rejected(Exception failure, HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!"POST".equals(request.getMethod()) || !java.util.Set.of("/gas/purchase/receipt/add",
                "/gas/purchase/payment/add", "/gas/coupon/grant").contains(path)) {
            if (failure instanceof BindException bind) return global.handleBindException(bind);
            return global.handleServiceException((ServiceException) failure, request);
        }
        String message = failure instanceof BindException
                ? "请求参数校验失败，请核对后重试" : failure.getMessage();
        AjaxResult result = AjaxResult.error(message);
        String id = request.getParameter("requestId");
        if (id != null && id.matches("[0-9a-f]{32}")) result.put("adminWriteRejected", id);
        return result;
    }
}
