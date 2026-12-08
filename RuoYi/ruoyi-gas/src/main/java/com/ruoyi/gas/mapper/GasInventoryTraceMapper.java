package com.ruoyi.gas.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.ruoyi.gas.domain.GasConsumptionTrace;
import com.ruoyi.gas.domain.GasAllocationTrace;

/** Read only. Controllers must supply the authenticated station scope on every query/export. */
public interface GasInventoryTraceMapper
{
    List<GasConsumptionTrace> selectConsumptions(GasConsumptionTrace filter);
    List<GasAllocationTrace> selectAllocations(@Param("orderId") Long orderId, @Param("stationId") Long stationId);
}
