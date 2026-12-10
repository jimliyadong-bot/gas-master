package com.gas.gas.service.impl;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Set;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.GasShift;
import com.gas.gas.h5.H5User;
import com.gas.gas.mapper.GasShiftMapper;
import com.gas.gas.mapper.GasStaffWorkspaceMapper;
import com.gas.gas.service.IGasShiftService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Minimal read projections; no credentials, customer identity or financial commands. */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class StaffWorkspaceService {
    private final IGasShiftService shifts;
    private final GasShiftMapper summaries;
    private final GasStaffWorkspaceMapper mapper;
    public StaffWorkspaceService(IGasShiftService shifts, GasShiftMapper summaries, GasStaffWorkspaceMapper mapper) {
        this.shifts = shifts; this.summaries = summaries; this.mapper = mapper;
    }
    public record Page<T>(List<T> rows, long total, int page, int size) {}
    public record Pending(String orderNo, String status, Integer gunNo, String gasType, BigDecimal estVolume,
            @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") Date createdAt) {}
    public record Summary(String shiftId, String stationId, String staffName, String stationName, boolean active,
            @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") Date startedAt,
            @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") Date endedAt,
            String endedBy, String endReason, Integer proxyCount, Integer redeemCount,
            BigDecimal cngVolume, BigDecimal lngVolume, BigDecimal completedPayAmount) {}

    public Page<Pending> pending(H5User user, String status, int page) {
        shifts.requireWorkUser(user, false);
        int offset = offset(page);
        if (status == null || !Set.of("ALL", "WAIT_CONFIRM", "WAIT_PAY", "PAID", "DRILL_READY", "REFUNDING").contains(status))
            throw new ServiceException("待办状态不支持");
        GasShift active = shifts.selectActiveByStation(user.getStationId());
        if (active == null || !active.isActive() || !user.owns(active)
                || !user.getStationId().equals(active.getStationId()))
            throw new ServiceException("仅本人当班时可查看本站待办，请刷新工作台");
        long count = mapper.pendingCount(user.getStationId(), status);
        var rows = mapper.pending(user.getStationId(), status, offset).stream().map(o -> new Pending(
                o.getOrderNo(), o.getStatus(), o.getGunNo(), o.getGasType(), o.getEstVolume(), o.getCreateTime())).toList();
        return new Page<>(rows, count, page, 20);
    }
    public Page<Summary> history(H5User user, int page) {
        shifts.requireWorkUser(user, false);
        int offset = offset(page);
        long count = mapper.historyCount(user.getStationId(), user.getMemberId());
        var rows = mapper.history(user.getStationId(), user.getMemberId(), offset).stream().map(s -> summary(s, s)).toList();
        return new Page<>(rows, count, page, 20);
    }
    public Summary summary(H5User user, Long shiftId) {
        shifts.requireWorkUser(user, false);
        if (shiftId == null || shiftId <= 0) throw new ServiceException("班次编号无效");
        GasShift shift = mapper.ownShift(user.getStationId(), user.getMemberId(), shiftId);
        if (shift == null) throw new ServiceException("班次不存在或无权查看");
        // Ended shifts use the stored handover snapshot, never recompute from later order changes.
        if(shift.isActive() && !user.owns(shift))throw new ServiceException("班次身份版本已变化");
        GasShift totals = shift.isActive() ? summaries.selectShiftSummary(shiftId) : shift;
        return summary(shift, totals);
    }
    private static Summary summary(GasShift shift, GasShift totals) {
        return new Summary(shift.getShiftId().toString(), shift.getStationId().toString(), shift.getStaffName(),
                shift.getStationName(), shift.isActive(), shift.getStartedAt(), shift.getEndedAt(),
                shift.getEndedBy(), shift.getEndReason(), totals.getProxyCount(), totals.getRedeemCount(),
                totals.getCngVolume(), totals.getLngVolume(), totals.getPayAmount());
    }
    private static int offset(int page) {
        if (page < 1 || page > 100000) throw new ServiceException("页码必须为1至100000");
        return (page - 1) * 20;
    }
}
