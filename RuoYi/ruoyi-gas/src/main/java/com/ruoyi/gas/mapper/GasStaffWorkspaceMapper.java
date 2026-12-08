package com.ruoyi.gas.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.ruoyi.gas.domain.GasOrder;
import com.ruoyi.gas.domain.GasShift;

/** Read-only workspace. All scope parameters originate from freshly verified H5 identity. */
public interface GasStaffWorkspaceMapper {
    long pendingCount(@Param("stationId") Long stationId, @Param("status") String status);
    List<GasOrder> pending(@Param("stationId") Long stationId, @Param("status") String status, @Param("offset") int offset);
    long historyCount(@Param("stationId") Long stationId, @Param("memberId") Long memberId);
    List<GasShift> history(@Param("stationId") Long stationId, @Param("memberId") Long memberId, @Param("offset") int offset);
    GasShift ownShift(@Param("stationId") Long stationId, @Param("memberId") Long memberId, @Param("shiftId") Long shiftId);
}
