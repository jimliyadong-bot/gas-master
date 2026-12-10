package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import jakarta.validation.Validator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import com.github.pagehelper.PageHelper;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.GasPurchaseBatch;
import com.gas.gas.h5.H5User;
import com.gas.gas.h5.H5UserContext;
import com.gas.gas.identity.H5Identity;
import com.gas.gas.mapper.*;
import com.gas.gas.service.*;
import com.gas.gas.service.impl.H5StationServiceImpl;
import com.gas.web.controller.h5.H5StationController;

/** Offline service/controller/MyBatis contracts. No Spring application, database or Redis. */
class GasH5BatchDateFilterTest {
    private final H5User user = H5User.identity(new H5Identity.Principal(21L, 2L, 101L, 31L,
            H5User.ROLE_STATION_ADMIN, true, "station-admin"));
    private IGasShiftService identity;
    private GasPurchaseBatchMapper mapper;
    private H5StationServiceImpl service;
    @BeforeEach void setup() {
        identity = mock(IGasShiftService.class); mapper = mock(GasPurchaseBatchMapper.class);
        service = new H5StationServiceImpl(identity, mock(IGasPurchaseBatchService.class), mock(IInventoryService.class),
                mock(GasStationMapper.class), mock(GasBuyerMapper.class), mapper, mock(GasPurchaseReceiptMapper.class),
                mock(GasStationWriteRequestMapper.class), mock(Validator.class));
        when(mapper.selectBatchList(any())).thenReturn(List.of());
    }
    @AfterEach void cleanup() { H5UserContext.clear(); PageHelper.clearPage(); }
    @Test void capturesDateRangeGasAndServerStationBeforePagination() {
        when(identity.requireWorkUser(user, true)).thenAnswer(call -> { assertNull(PageHelper.getLocalPage()); return user; });
        when(mapper.selectBatchList(any())).thenAnswer(call -> {
            assertEquals(2, PageHelper.getLocalPage().getPageNum());
            assertEquals(10, PageHelper.getLocalPage().getPageSize());
            return List.of(new GasPurchaseBatch());
        });
        var result = service.batches(user, 2, 10, "LNG", null, "2026-12-01", "2026-12-09");
        var captor = ArgumentCaptor.forClass(GasPurchaseBatch.class); verify(mapper).selectBatchList(captor.capture());
        assertEquals(31L, captor.getValue().getStationId()); assertEquals("LNG", captor.getValue().getGasType());
        assertEquals("2026-12-01", captor.getValue().getParams().get("beginDate"));
        assertEquals("2026-12-09", captor.getValue().getParams().get("endDate"));
        assertEquals(Map.of("beginDate", "2026-12-01", "endDate", "2026-12-09"), result.get("filters"));
        assertEquals(1L, result.get("total")); assertNull(PageHelper.getLocalPage());
    }
    @Test void optionalBoundsAndLegacyCallRemainUnfiltered() {
        assertEquals(Map.of("beginDate", "", "endDate", ""), service.batches(user, 1, 10, null, null).get("filters"));
        assertEquals(Map.of("beginDate", "", "endDate", "2026-12-09"), service.batches(user, 1, 10, "", null, null, "2026-12-09").get("filters"));
        assertEquals(Map.of("beginDate", "2026-12-01", "endDate", ""), service.batches(user, 1, 10, "", null, "2026-12-01", "").get("filters"));
    }
    @Test void rejectsInvalidCalendarValuesAndReversedDatesBeforeQuery() {
        for (String date : List.of("2026-02-29", "2026-13-01", "2026-12-32", "2026-1-1", "0000-01-01", "2026-12-01 OR 1=1", "2026-12-01T00:00")) {
            assertThrows(ServiceException.class, () -> service.batches(user, 1, 10, "", null, date, ""));
            assertThrows(ServiceException.class, () -> service.batches(user, 1, 10, "", null, "", date));
        }
        assertThrows(ServiceException.class, () -> service.batches(user, 1, 10, "", null, "2026-12-10", "2026-12-09"));
        verifyNoInteractions(mapper); assertNull(PageHelper.getLocalPage());
    }
    @Test void acceptsLeapAndSameDayRanges() {
        assertEquals(Map.of("beginDate", "2024-02-29", "endDate", "2024-02-29"),
                service.batches(user, 1, 10, "CNG", null, "2024-02-29", "2024-02-29").get("filters"));
    }
    @Test void deniedIdentityNeverQueriesEvenWithValidDates() {
        when(identity.requireWorkUser(user, true)).thenThrow(new ServiceException("仅站管"));
        assertThrows(ServiceException.class, () -> service.batches(user, 1, 10, "CNG", null, "2026-12-01", "2026-12-09"));
        verifyNoInteractions(mapper);
    }
    @Test void controllerPassesBothDatesAndAuthenticatedIdentity() {
        IH5StationService target = mock(IH5StationService.class); H5UserContext.set(user);
        when(target.batches(user, 1, 10, "LNG", null, "2026-12-01", "2026-12-09")).thenReturn(Map.of("rows", List.of(), "total", 0));
        var response = new H5StationController(target).batches(1, 10, "LNG", null, "2026-12-01", "2026-12-09");
        assertEquals(0, response.get("code"));
        verify(target).batches(user, 1, 10, "LNG", null, "2026-12-01", "2026-12-09");
    }
    @Test void realMapperUsesBoundPurchaseDatesInclusiveEndAndStation() throws Exception {
        Configuration configuration = new Configuration();
        configuration.getTypeAliasRegistry().registerAlias("GasPurchaseBatch", GasPurchaseBatch.class);
        String resource = "mapper/gas/GasPurchaseBatchMapper.xml";
        try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(input); new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        GasPurchaseBatch query = new GasPurchaseBatch(); query.setStationId(31L);
        query.getParams().put("beginDate", "2026-12-01"); query.getParams().put("endDate", "2026-12-09");
        var statement = configuration.getMappedStatement(GasPurchaseBatchMapper.class.getName() + ".selectBatchList");
        var bound = statement.getBoundSql(query); String sql = bound.getSql().replaceAll("\\s+", " ");
        assertTrue(sql.contains("b.station_id = ?")); assertTrue(sql.contains("b.purchase_date >= ?"));
        assertTrue(sql.contains("b.purchase_date < DATE_ADD(?, INTERVAL 1 DAY)"));
        assertFalse(sql.contains("2026-12-09"));
        assertEquals(List.of("stationId", "params.beginDate", "params.endDate"),
                bound.getParameterMappings().stream().map(p -> p.getProperty()).toList());
    }
}
