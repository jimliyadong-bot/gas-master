package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;
import com.ruoyi.gas.domain.GasOrder;

/** Pure guard tests: no Spring context, application configuration or database connection. */
class GasOrderScanWindowTest
{
    @Test void unrelatedBacklogIsAnExplicitEnvironmentPrecondition()
    {
        List<GasOrder> fullWindow = LongStream.rangeClosed(1, 200)
                .mapToObj(id -> order(id, 99L)).toList();
        var failure = assertThrows(TestAbortedException.class,
                () -> GasOrderServiceTest.ownedScanWindow(fullWindow, List.of(7L), List.of(201L)));
        assertTrue(failure.getMessage().contains("LIMIT 200"));
    }

    @Test void partialOwnedWindowCannotSilentlyOmitAnotherExpiredFixture()
    {
        assertThrows(TestAbortedException.class, () -> GasOrderServiceTest.ownedScanWindow(
                List.of(order(1L, 7L), order(2L, 99L)), List.of(7L), List.of(1L, 3L)));
    }

    @Test void completeOwnedWindowPreservesRowsAndNeverReturnsUnrelatedOrders()
    {
        GasOrder owned = order(1L, 7L);
        assertEquals(List.of(owned), GasOrderServiceTest.ownedScanWindow(
                List.of(order(2L, 99L), owned), List.of(7L), List.of(1L)));
        assertTrue(GasOrderServiceTest.ownedScanWindow(
                List.of(order(2L, 99L)), List.of(7L), List.of()).isEmpty());
    }

    private static GasOrder order(Long id, Long buyer)
    {
        GasOrder order = new GasOrder();
        order.setOrderId(id);
        order.setBuyerId(buyer);
        return order;
    }
}
