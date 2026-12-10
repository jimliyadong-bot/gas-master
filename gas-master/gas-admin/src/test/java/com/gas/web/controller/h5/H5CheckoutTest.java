package com.gas.web.controller.h5;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.GasOrder;
import com.gas.gas.h5.H5User;
import com.gas.gas.h5.H5UserContext;
import com.gas.gas.pay.PayGatewayRouter;
import com.gas.gas.service.IH5OrderService;

class H5CheckoutTest {
    final IH5OrderService orders = mock(IH5OrderService.class);
    final H5OrderController controller = new H5OrderController();
    final H5User member = H5User.member("fixture", 9L, true);
    H5CheckoutTest() {
        ReflectionTestUtils.setField(controller, "orderService", orders);
        ReflectionTestUtils.setField(controller, "gateways", new PayGatewayRouter());
        H5UserContext.set(member);
    }
    @AfterEach void clear() { H5UserContext.clear(); }

    @Test void missingCommandIsRejectedBeforeCallingTheOrderService() {
        assertEquals(500, controller.create(Map.of("gunId", 1, "orderAmount", "2")).get("code"));
        verifyNoInteractions(orders);
    }
    @Test void businessRefusalEchoesOnlyTheAttemptAndUnexpectedFailureRemainsUnknown() {
        String key = "request-123";
        var body = Map.<String,Object>of("requestId", key, "gunId", 1, "orderAmount", "2");
        when(orders.createOrder(member, 1L, new BigDecimal("2"), null, key))
                .thenThrow(new ServiceException("业务拒绝")).thenThrow(new IllegalStateException());
        var refused = controller.create(body);
        assertEquals(true, refused.get("stationWriteAttemptRejected"));
        assertEquals(key, refused.get("requestId"));
        assertThrows(IllegalStateException.class, () -> controller.create(body));
    }
    @Test void orderDetailAndCreateReportTheMissingGatewayWithoutLaunchingIt() {
        var order = new GasOrder();
        order.setOrderNo("SO123");
        when(orders.myOrder(member, "SO123")).thenReturn(order);
        when(orders.createOrder(member, 1L, new BigDecimal("2"), null, "request-123")).thenReturn(order);
        var created = controller.create(Map.of("requestId", "request-123", "gunId", 1, "orderAmount", "2"));
        assertEquals(0, created.get("code"));
        assertEquals(false, created.get("realPaymentAvailable"));
        assertEquals(false, controller.detail("SO123").get("realPaymentAvailable"));
        verify(orders, never()).pay(any(), anyString());
    }
}
