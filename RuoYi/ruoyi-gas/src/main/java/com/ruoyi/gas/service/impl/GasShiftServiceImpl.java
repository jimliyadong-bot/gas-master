package com.ruoyi.gas.service.impl;

import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.ruoyi.common.core.domain.entity.SysUser;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.GasShift;
import com.ruoyi.gas.h5.H5User;
import com.ruoyi.gas.mapper.GasShiftMapper;
import com.ruoyi.gas.service.IGasShiftService;

/** 班次服务实现 */
@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class GasShiftServiceImpl implements IGasShiftService
{
    @Autowired
    private GasShiftMapper shiftMapper;
    @Autowired private com.ruoyi.gas.identity.H5IdentitySessions identities;

    @Override @Deprecated public SysUser requireStaffUser(H5User user) { throw new ServiceException("旧后台员工身份已停用"); }
    @Override @Deprecated public SysUser requireStationAdminUser(H5User user) { throw new ServiceException("旧后台员工身份已停用"); }
    @Override
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.MANDATORY)
    public H5User requireWorkUser(H5User user, boolean adminOnly) {
        if(user==null || !user.isIdentityV1() || user.isMember() || user.getStationId()==null
            || !("STAFF".equals(user.getRole()) || "STATION_ADMIN".equals(user.getRole())))throw new ServiceException("该操作仅限有效工作身份");
        var p=identities.lockWork(user.getMemberId(),user.getAuthVersion(),adminOnly?"STATION_ADMIN":user.getRole(),user.getStationId());
        if(!java.util.Objects.equals(user.getBindingId(),p.bindingId()))throw new ServiceException("工作绑定已变化");
        return H5User.identity(p);
    }
    @Override @Transactional(isolation=Isolation.READ_COMMITTED)
    public GasShift forceEndShiftForH5(H5User user,Long shiftId,String reason) {
        H5User admin=requireWorkUser(user,true);
        return forceEndShift(shiftId,admin.operator(),reason,admin.getStationId());
    }

    @Override
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public GasShift startShift(H5User user)
    {
        H5User staff = requireWorkUser(user, false);
        GasShift active = shiftMapper.selectActiveByStationForUpdate(user.getStationId());
        if (active != null)
        {
            if (user.owns(active))
            {
                return active;
            }
            throw new ServiceException("当前由[" + active.getStaffName() + "]当班，请先交班");
        }
        GasShift ownOther = shiftMapper.selectActiveByH5Member(user.getMemberId());
        if (ownOther != null)
        {
            throw new ServiceException("您在[" + ownOther.getStationName() + "]仍有未交班班次");
        }
        GasShift shift = new GasShift();
        shift.setStationId(user.getStationId());
        shift.setH5MemberId(user.getMemberId());
        shift.setH5BindingId(user.getBindingId());
        shift.setH5AuthVersion(user.getAuthVersion());
        shift.setStaffName(staff.displayName());
        try
        {
            shiftMapper.insertShift(shift);
        }
        catch (DuplicateKeyException e)
        {
            GasShift current = shiftMapper.selectActiveByStation(user.getStationId());
            throw new ServiceException(current == null ? "开班冲突，请刷新重试"
                    : "当前由[" + current.getStaffName() + "]当班，请先交班");
        }
        return shiftMapper.selectShiftById(shift.getShiftId());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public GasShift endShift(H5User user, Long shiftId)
    {
        H5User staff = requireWorkUser(user, false);
        GasShift shift = requireOwnActiveShift(user, shiftId);
        return finishShift(shift, staff.operator(), null);
    }

    @Override
    public GasShift requireOwnActiveShift(H5User user, Long shiftId)
    {
        requireWorkUser(user, false);
        if (shiftId == null)
        {
            throw new ServiceException("缺少班次信息，请刷新工作台");
        }
        GasShift shift = shiftMapper.selectShiftByIdForUpdate(shiftId);
        if (shift == null || !shift.isActive() || !user.owns(shift)
                || !user.getStationId().equals(shift.getStationId()))
        {
            throw new ServiceException("班次已变更，请刷新工作台后重试");
        }
        return shift;
    }

    @Override
    public GasShift selectActiveByStation(Long stationId)
    {
        return shiftMapper.selectActiveByStation(stationId);
    }

    @Override
    public GasShift selectShiftById(Long shiftId)
    {
        return shiftMapper.selectShiftById(shiftId);
    }

    @Override
    public List<GasShift> selectShiftList(GasShift query)
    {
        return shiftMapper.selectShiftList(query);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public GasShift forceEndShift(Long shiftId, String operator, String reason, Long scopedStationId)
    {
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty() || trimmedReason.length() > 255)
        {
            throw new ServiceException("强制交班原因必填，且不能超过255字");
        }
        GasShift shift = shiftMapper.selectShiftByIdForUpdate(shiftId);
        if (shift == null || !shift.isActive())
        {
            throw new ServiceException("班次不存在或已交班");
        }
        if (scopedStationId != null && !scopedStationId.equals(shift.getStationId()))
        {
            throw new ServiceException("无权操作其他站点的班次");
        }
        return finishShift(shift, operator, trimmedReason);
    }

    @Autowired
    private com.ruoyi.gas.mapper.GasRedeemVerificationMapper verifications;

    private GasShift finishShift(GasShift shift, String operator, String reason)
    {
        // Same shift lock as verification/completion; no order lock is taken in the reverse direction.
        verifications.invalidateShift(shift.getShiftId());
        GasShift summary = shiftMapper.selectShiftSummary(shift.getShiftId());
        shift.setEndedBy(operator);
        shift.setEndReason(reason);
        shift.setProxyCount(summary.getProxyCount());
        shift.setRedeemCount(summary.getRedeemCount());
        shift.setCngVolume(summary.getCngVolume());
        shift.setLngVolume(summary.getLngVolume());
        shift.setPayAmount(summary.getPayAmount());
        if (shiftMapper.endShift(shift) == 0)
        {
            throw new ServiceException("班次已变更，请刷新后重试");
        }
        return shiftMapper.selectShiftById(shift.getShiftId());
    }

}
