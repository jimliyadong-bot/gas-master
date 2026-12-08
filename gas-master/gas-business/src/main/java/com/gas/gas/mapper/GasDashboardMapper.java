package com.gas.gas.mapper;

import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

/** Read-only aggregates. Station scopes are resolved by the server before every call. */
public interface GasDashboardMapper {
    List<Map<String, Object>> stations(@Param("all") boolean all, @Param("ids") List<Long> ids);
    Map<String, Object> sales(@Param("station") Long station, @Param("begin") LocalDate begin, @Param("end") LocalDate end);
    List<Map<String, Object>> trend(@Param("station") Long station, @Param("begin") LocalDate begin, @Param("end") LocalDate end);
    Map<String, Object> orderTodos(@Param("station") Long station);
    BigDecimal purchasePaid(@Param("station") Long station, @Param("begin") LocalDate begin, @Param("end") LocalDate end);
    long pendingReceipts(@Param("station") Long station);
    long inventoryCount(@Param("station") Long station);
    List<Map<String, Object>> inventory(@Param("station") Long station, @Param("offset") int offset);
}
