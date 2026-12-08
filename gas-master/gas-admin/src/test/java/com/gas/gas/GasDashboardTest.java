package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.exception.ServiceException;
import com.gas.gas.mapper.GasDashboardMapper;
import com.gas.gas.service.OrderReadAuthorizer;
import com.gas.gas.service.StationReadScope;
import com.gas.web.controller.gas.*;

class GasDashboardTest {
    GasDashboardMapper mapper=mock(GasDashboardMapper.class);
    GasStationAccess access=mock(GasStationAccess.class);
    OrderReadAuthorizer orders=mock(OrderReadAuthorizer.class);
    GasDashboardService service=new GasDashboardService(mapper,access,orders);
    @BeforeEach void setup() {
        when(orders.probeStation(any(String[].class))).thenReturn(StationReadScope.granted(null));
        when(access.probeStation(any(String[].class))).thenReturn(StationReadScope.granted(null));
        ReflectionTestUtils.setField(service,"clock",Clock.fixed(Instant.parse("2026-12-07T16:30:00Z"),ZoneId.of("Asia/Shanghai")));
        when(mapper.stations(anyBoolean(),anyList())).thenReturn(List.of(Map.of("id","40","name","本站"),Map.of("id","99","name","其他站")));
        when(mapper.sales(any(),any(),any())).thenReturn(Map.of("received",BigDecimal.TEN,"refunded",BigDecimal.ONE,"completed",2));
        when(mapper.trend(any(),any(),any())).thenReturn(List.of(Map.of("day","2026-12-08","received",10,"refunded",1)));
        when(mapper.orderTodos(any())).thenReturn(Map.of("redeem",1,"refunds",0));
        when(mapper.purchasePaid(any(),any(),any())).thenReturn(BigDecimal.ZERO);
    }
    @Test void mixedAllAndOwnScopesNeverWidenOneAnother() {
        when(orders.probeStation("gas:order:list")).thenReturn(StationReadScope.granted(40L));
        when(access.probeStation("gas:inventory:list")).thenReturn(StationReadScope.granted(40L));
        service.read("TODAY",7,null,1);
        verify(mapper).sales(40L,LocalDate.of(2026,12,8),LocalDate.of(2026,12,9));
        verify(mapper).inventory(40L,0);
        verify(mapper).purchasePaid(null,LocalDate.of(2026,12,8),LocalDate.of(2026,12,9));
    }
    @Test void selectedForeignStationHidesOwnOnlyModulesWithoutQueryingThem() {
        when(orders.probeStation("gas:order:list")).thenReturn(StationReadScope.granted(40L));
        when(access.probeStation("gas:inventory:list")).thenReturn(StationReadScope.granted(40L));
        var data=service.read("TODAY",7,99L,1);
        assertFalse(data.containsKey("orders"));assertFalse(data.containsKey("inventory"));
        verify(mapper,never()).sales(any(),any(),any());verify(mapper,never()).inventory(any(),anyInt());
        verify(mapper).purchasePaid(99L,LocalDate.of(2026,12,8),LocalDate.of(2026,12,9));
    }
    @Test void revokedGrantIsRecheckedOnEveryRequest() {
        service.read("TODAY",7,null,1);clearInvocations(mapper);
        when(orders.probeStation("gas:order:list")).thenReturn(StationReadScope.denied());
        var result=service.read("TODAY",7,null,1);
        assertFalse(result.containsKey("orders")); verify(mapper,never()).sales(any(),any(),any());
    }
    @Test void noGrantsReturnNoMetricsOrStationNames() {
        when(orders.probeStation("gas:order:list")).thenReturn(StationReadScope.denied());
        when(access.probeStation(any(String[].class))).thenReturn(StationReadScope.denied());
        when(mapper.stations(false,List.of())).thenReturn(List.of());
        var data=service.read("TODAY",7,null,1);
        assertEquals(List.of(),data.get("stations"));assertFalse(data.containsKey("orders"));assertFalse(data.containsKey("purchasePaid"));
        verify(mapper).stations(false,List.of());verify(mapper,never()).inventoryCount(any());
    }
    @Test void unknownStationAndBadParametersFailBeforeAggregateQueries() {
        assertThrows(ServiceException.class,()->service.read("TODAY",7,200L,1));
        for(String period:List.of("","ALL","today"))assertThrows(ServiceException.class,()->service.read(period,7,null,1));
        assertThrows(ServiceException.class,()->service.read(null,7,null,1));
        assertThrows(ServiceException.class,()->service.read("TODAY",365,null,1));
        assertThrows(ServiceException.class,()->service.read("TODAY",7,-1L,1));
        assertThrows(ServiceException.class,()->service.read("TODAY",7,null,0));
        verify(mapper,never()).sales(any(),any(),any());
    }
    @Test void calendarUsesShanghaiAndSeriesFillsMissingDays() {
        var result=service.read("MONTH",7,null,1);
        assertEquals("2026-12-01",result.get("begin"));assertEquals("2026-12-08",result.get("end"));
        var sales=(Map<?,?>)result.get("orders");var trend=(List<?>)sales.get("trend");
        assertEquals(7,trend.size());assertEquals("2026-12-02",((Map<?,?>)trend.get(0)).get("day"));
        assertEquals(0,((Map<?,?>)trend.get(0)).get("received"));
        verify(mapper).sales(null,LocalDate.of(2026,12,1),LocalDate.of(2026,12,9));
    }
    @Test void emptySeriesStaysDistinctFromFailedQuery() {
        when(mapper.trend(any(),any(),any())).thenReturn(List.of());
        var result=service.read("WEEK",30,null,1);
        assertEquals(false,((Map<?,?>)result.get("orders")).get("hasActivity"));
        when(mapper.sales(any(),any(),any())).thenThrow(new IllegalStateException("database unavailable"));
        assertThrows(IllegalStateException.class,()->service.read("TODAY",7,null,1));
    }
    @Test void stockIsCurrentAndPagesAreBounded() {
        when(mapper.inventoryCount(null)).thenReturn(21L);
        var result=service.read("MONTH",7,null,100);
        assertEquals(3,((Map<?,?>)result.get("inventory")).get("page"));verify(mapper).inventory(null,20);
    }
    @Test void responsePreventsBrowserCaching() {
        var response=new org.springframework.mock.web.MockHttpServletResponse();
        new GasDashboardController(service).data("TODAY",7,null,1,response);
        assertEquals("no-store",response.getHeader("Cache-Control"));
    }
}
