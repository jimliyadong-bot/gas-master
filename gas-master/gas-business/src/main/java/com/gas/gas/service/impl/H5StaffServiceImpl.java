package com.gas.gas.service.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import com.gas.common.exception.ServiceException;
import com.gas.common.utils.StringUtils;
import com.gas.common.utils.uuid.IdUtils;
import com.gas.gas.domain.GasDynamicToken;
import com.gas.gas.domain.GasGun;
import com.gas.gas.domain.GasGunPrice;
import com.gas.gas.domain.GasMember;
import com.gas.gas.domain.GasOrder;
import com.gas.gas.domain.GasOrderLog;
import com.gas.gas.domain.GasShift;
import com.gas.gas.domain.GasStation;
import com.gas.gas.h5.H5User;
import com.gas.gas.mapper.GasDynamicTokenMapper;
import com.gas.gas.mapper.GasGunMapper;
import com.gas.gas.mapper.GasGunPriceMapper;
import com.gas.gas.mapper.GasInventoryLedgerMapper;
import com.gas.gas.mapper.GasMemberMapper;
import com.gas.gas.mapper.GasOrderLogMapper;
import com.gas.gas.mapper.GasOrderMapper;
import com.gas.gas.mapper.GasStationMapper;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.IGasShiftService;
import com.gas.gas.service.IH5StaffService;
import com.gas.gas.service.IInventoryService;

/** 加气员业务实现：订单行锁 + 班次行锁 + 动态码单次消费 + 库存事务 */
@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class H5StaffServiceImpl implements IH5StaffService
{
    @Autowired
    private IGasShiftService shiftService;
    @Autowired
    private IInventoryService inventoryService;
    @Autowired
    private IGasConfigService configService;
    @Autowired
    private GasDynamicTokenMapper tokenMapper;
    @Autowired
    private GasOrderMapper orderMapper;
    @Autowired
    private GasOrderLogMapper orderLogMapper;
    @Autowired
    private GasInventoryLedgerMapper ledgerMapper;
    @Autowired
    private GasMemberMapper memberMapper;
    @Autowired private com.gas.gas.identity.H5IdentitySessions identities;
    @Autowired
    private GasStationMapper stationMapper;
    @Autowired
    private GasGunMapper gunMapper;
    @Autowired
    private GasGunPriceMapper priceMapper;
    @Autowired
    private com.gas.gas.mapper.GasRedeemVerificationMapper verifications;

    @Override
    public Map<String, Object> workbench(H5User user)
    {
        H5User staff = shiftService.requireWorkUser(user, false);
        GasStation station = stationMapper.selectStationById(user.getStationId());
        GasShift active = shiftService.selectActiveByStation(user.getStationId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("stationId", station.getStationId());
        result.put("stationName", station.getStationName());
        result.put("staffName", staff.displayName());
        result.put("role", user.getRole());
        result.put("activeShift", active);
        result.put("rehearsal", orderMapper.isRehearsalDatabase());
        result.put("myShift", active != null && user.owns(active));
        return result;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> inspectRedeemToken(H5User user, String token)
    {
        GasShift current = requireCurrentOwnShift(user);
        GasShift shift = shiftService.requireOwnActiveShift(user, current.getShiftId());
        String digest = redeemDigest(token);
        var previous = verifications.byDigest(digest);
        if (previous != null)
        {
            GasOrder order = orderMapper.selectOrderByIdForUpdate(previous.getOrderId());
            var locked = verifications.lock(previous.getVerificationId());
            requireVerification(user, shift, order, locked);
            return verificationView(order, locked);
        }
        GasDynamicToken dynamicToken = validToken(token, GasDynamicToken.TYPE_REDEEM);
        GasOrder order = orderMapper.selectOrderByIdForUpdate(dynamicToken.getRefId());
        if (order == null || !order.canPresentRedeemCode() || !orderMapper.hasRedemptionEvidence(order))
            throw new ServiceException("订单状态或原始收款凭据不支持核销");
        requireSameStation(user, order.getStationId());
        // The order lock serializes same-code exchanges and new-code issuance.
        previous = verifications.byDigest(digest);
        if (previous != null)
        {
            requireVerification(user, shift, order, previous);
            return verificationView(order, previous);
        }
        int minutes;
        try { minutes = Integer.parseInt(configService.selectConfigValue("redeem.verification.minutes", "30")); }
        catch (NumberFormatException e) { throw new ServiceException("核验有效期配置错误"); }
        if (minutes < 1 || minutes > 120) throw new ServiceException("核验有效期须为1至120分钟");
        if (tokenMapper.markUsed(dynamicToken.getTokenId()) != 1)
            throw new ServiceException("动态码已失效，请让司机刷新后重扫");
        verifications.invalidateOrder(order.getOrderId());
        var context = new com.gas.gas.domain.GasRedeemVerification();
        context.setVerificationId(IdUtils.fastSimpleUUID());
        context.setOrderId(order.getOrderId()); context.setStationId(order.getStationId());
        context.setH5MemberId(user.getMemberId()); context.setH5BindingId(user.getBindingId()); context.setH5AuthVersion(user.getAuthVersion()); context.setShiftId(shift.getShiftId());
        context.setTokenId(dynamicToken.getTokenId()); context.setTokenDigest(digest);
        context.setStateLogId(verifications.logWatermark(order.getOrderId()));
        context.setVerifiedAt(new Date());
        context.setExpiresAt(new Date(context.getVerifiedAt().getTime() + minutes * 60_000L));
        context.setVerificationStatus("ACTIVE");
        if (verifications.insert(context) != 1) throw new ServiceException("核验记录写入失败");
        insertLog(order.getOrderId(), order.getStatus(), order.getStatus(), "VERIFY", "STAFF",
                user.operator(), "加气前核验；未执行实际消耗");
        return verificationView(order, context);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> recoverRedeemVerification(H5User user, String orderNo)
    {
        GasShift current = requireCurrentOwnShift(user);
        GasShift shift = shiftService.requireOwnActiveShift(user, current.getShiftId());
        if (orderNo == null || orderNo.isBlank() || orderNo.length() > 64)
            throw new ServiceException("缺少有效订单号");
        GasOrder order = orderMapper.selectOrderByNoForUpdate(orderNo);
        if (order == null) throw new ServiceException("订单不存在或无权访问");
        requireSameStation(user, order.getStationId());
        var context = verifications.latestH5(order.getOrderId(), user.getMemberId(), shift.getShiftId(), user.getBindingId(), user.getAuthVersion());
        if (context == null) return null;
        requireVerification(user, shift, order, context);
        return verificationView(order, context);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String,Object> openRedeemVerifications(H5User user, int page)
    {
        GasShift shift = requireCurrentOwnShift(user);
        if (page < 1 || page > 10000) throw new ServiceException("核验记录页码无效");
        var rows = verifications.openForH5Shift(user.getStationId(), user.getMemberId(), shift.getShiftId(), (page - 1) * 50, user.getBindingId(), user.getAuthVersion());
        for (var row : rows) row.put("expiresAtMillis", ((Date)row.get("expiresAt")).getTime());
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("rows", rows.size() > 50 ? rows.subList(0, 50) : rows);
        result.put("hasMore", rows.size() > 50); result.put("page", page);
        return result; // Navigation hints only; recovery reauthorizes under shift/order locks.
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public GasOrder redeem(H5User user, String verificationId, Long shiftId, BigDecimal actualVolume)
    {
        GasShift shift = shiftService.requireOwnActiveShift(user, shiftId);
        if (verificationId == null || !verificationId.matches("[0-9a-f]{32}"))
            throw new ServiceException("请先扫码核验订单");
        var hint = verifications.find(verificationId);
        if (hint == null) throw new ServiceException("核验凭据不存在，请重新扫码");
        GasOrder order = orderMapper.selectOrderByIdForUpdate(hint.getOrderId());
        var context = verifications.lock(verificationId);
        requireVerification(user, shift, order, context);
        if (order.isRehearsal())
        {
            if (actualVolume == null || actualVolume.signum() != 0)
                throw new ServiceException("演练核销仅接受零实际量");
        }
        else
        {
            requireActualVolume(actualVolume);
        }
        if (verificationCompleted(context))
        {
            if (context.getActualVolume().compareTo(actualVolume) != 0)
                throw new ServiceException("该核验已按其他实际量完成，不可重复修改");
            return orderMapper.selectOrderById(order.getOrderId());
        }
        int completed = order.isRehearsal() ? verifications.completeRehearsal(verificationId)
                : verifications.complete(verificationId, actualVolume);
        if (completed != 1)
            throw new ServiceException("核验凭据已过期或失效，请重新扫码");
        String operator = user.operator();
        if (order.isRehearsal())
        {
            if (orderMapper.completeRehearsal(order.getOrderId(), shift.getShiftId(), user.getMemberId(), shift.getStaffName()) != 1)
                throw new ServiceException("演练核销状态已变更");
            insertLog(order.getOrderId(), GasOrder.DRILL_READY, GasOrder.DRILL_DONE,
                    "DRILL_REDEEM", "STAFF", operator, "演练完成，无实际加气");
            return orderMapper.selectOrderById(order.getOrderId());
        }
        inventoryService.consume(order.getOrderId(), order.getStationId(), order.getGasType(),
                actualVolume, order.getEstVolume(), operator);
        if (orderMapper.completeH5Order(order.getOrderId(), actualVolume, shift.getShiftId(), user.getMemberId(), shift.getStaffName()) == 0)
        {
            throw new ServiceException("订单状态已变更，请勿重复核销");
        }
        insertLog(order.getOrderId(), GasOrder.STATUS_PAID, GasOrder.STATUS_COMPLETED,
                "REDEEM", "STAFF", operator, "实际加气量 " + actualVolume + " " + unit(order.getGasType()));
        return orderMapper.selectOrderById(order.getOrderId());
    }

    @Override
    public Map<String, Object> inspectMemberToken(H5User user, String token)
    {
        GasMember member = consumerCode(token).member();
        GasShift shift = requireCurrentOwnShift(user);
        GasStation station = stationMapper.selectStationById(user.getStationId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("memberId", member.getMemberId());
        result.put("memberPhone", maskPhone(member.getPhone()));
        result.put("shiftId", shift.getShiftId());
        result.put("stationId", station.getStationId());
        result.put("stationName", station.getStationName());
        result.put("guns", stationGuns(station.getStationId()));
        return result;
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public GasOrder createProxyOrder(H5User user, String token, Long shiftId, Long gunId, BigDecimal orderAmount)
    {
        // Recipient first: admin binding takes the same member lock before checking unfinished orders.
        ConsumerCode code = consumerCode(token);
        GasShift shift = shiftService.requireOwnActiveShift(user, shiftId);
        GasDynamicToken dynamicToken = code.token();
        GasMember member = code.member();
        validateAmount(orderAmount);

        GasGun gun = gunMapper.selectGunById(gunId);
        if (gun == null || !"0".equals(gun.getStatus()) || !user.getStationId().equals(gun.getStationId()))
        {
            throw new ServiceException("加气枪不存在、已停用或不属于本站");
        }
        GasStation station = stationMapper.selectStationById(gun.getStationId());
        GasGunPrice price = priceMapper.selectCurrentPriceByGunId(gunId);
        if (price == null)
        {
            throw new ServiceException("该枪未设置当前价格，暂不能下单");
        }
        BigDecimal estimatedQty = orderAmount.divide(price.getPrice(), 2, RoundingMode.HALF_UP);
        boolean rehearsal = orderMapper.isRehearsalDatabase();
        if (!rehearsal) inventoryService.checkOrderAvailable(station.getStationId(), gun.getGasType(), estimatedQty);
        if (tokenMapper.markUsed(dynamicToken.getTokenId()) == 0)
        {
            throw new ServiceException("会员码已使用，请让司机刷新");
        }

        GasOrder order = new GasOrder();
        order.setOrderNo(generateOrderNo(rehearsal));
        order.setSource(GasOrder.SOURCE_PROXY);
        order.setStatus(GasOrder.STATUS_WAIT_CONFIRM);
        order.setBuyerId(station.getBuyerId());
        order.setStationId(station.getStationId());
        order.setGunId(gun.getGunId());
        order.setGunNo(gun.getGunNo());
        order.setGasType(gun.getGasType());
        order.setMemberId(member.getMemberId());
        order.setUnitPrice(price.getPrice());
        order.setOrderAmount(orderAmount);
        order.setDiscountAmount(BigDecimal.ZERO);
        order.setPayAmount(rehearsal ? BigDecimal.ZERO : orderAmount);
        order.setEstVolume(estimatedQty);
        order.setExpireAt(plusMinutes(Integer.parseInt(configService.selectConfigValue("order.waitConfirm.minutes", "10"))));
        order.setCreatedShiftId(shift.getShiftId());
        order.setProxyH5MemberId(user.getMemberId());
        order.setProxyH5Name(shift.getStaffName());
        orderMapper.insertOrder(order);
        insertLog(order.getOrderId(), null, GasOrder.STATUS_WAIT_CONFIRM, "CREATE_PROXY",
                "STAFF", user.operator(), "会员码代下单，等待司机确认");
        return order;
    }

    private String redeemDigest(String token)
    {
        if (token == null || !token.matches("[0-9a-f]{32}")) throw new ServiceException("动态码格式不正确");
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(("REDEEM:" + token).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException("SHA256 unavailable", e); }
    }

    private void requireVerification(H5User user, GasShift shift, GasOrder order,
            com.gas.gas.domain.GasRedeemVerification context)
    {
        if (order == null || context == null || !user.getStationId().equals(order.getStationId())
                || !order.getOrderId().equals(context.getOrderId())
                || !user.getStationId().equals(context.getStationId())
                || !user.getMemberId().equals(context.getH5MemberId())
                || !user.getBindingId().equals(context.getH5BindingId()) || !user.getAuthVersion().equals(context.getH5AuthVersion()) || !shift.getShiftId().equals(context.getShiftId()))
            throw new ServiceException("核验凭据不存在或不属于本站本人当班");
        if (!orderMapper.hasRedemptionEvidence(order))
            throw new ServiceException("订单缺少可核对的核销凭据");
        if (verificationCompleted(context) && (order.isRehearsal() ? GasOrder.DRILL_DONE : GasOrder.STATUS_COMPLETED).equals(order.getStatus())
                && user.getMemberId().equals(order.getRedeemH5MemberId()) && shift.getShiftId().equals(order.getCompletedShiftId())
                && context.getActualVolume() != null && order.getActualVolume() != null
                && context.getActualVolume().compareTo(order.getActualVolume()) == 0)
            return; // Read-only receipt retry, never another inventory write.
        if (!"ACTIVE".equals(context.getVerificationStatus()) || !order.canPresentRedeemCode()
                || !context.getExpiresAt().after(new Date())
                || verifications.invalidatingTransitions(order.getOrderId(), context.getStateLogId()) > 0)
            throw new ServiceException("核验凭据已过期或失效，请重新扫码");
    }

    private boolean verificationCompleted(com.gas.gas.domain.GasRedeemVerification context)
    {
        return "COMPLETED".equals(context.getVerificationStatus()) || GasOrder.DRILL_DONE.equals(context.getVerificationStatus());
    }

    private Map<String,Object> verificationView(GasOrder order, com.gas.gas.domain.GasRedeemVerification context)
    {
        // The FOR UPDATE statement intentionally locks only gas_order. Hydrate display fields
        // separately after authorization; do not expand the locking query to station/member rows.
        GasOrder display = orderMapper.selectOrderById(order.getOrderId());
        if (display == null) throw new ServiceException("订单展示信息不可用");
        Map<String,Object> result = orderView(display, context.getShiftId());
        result.put("verificationId", context.getVerificationId());
        result.put("verificationStatus", context.getVerificationStatus());
        result.put("verifiedAt", context.getVerifiedAt()); result.put("expiresAt", context.getExpiresAt());
        result.put("expiresAtMillis", context.getExpiresAt().getTime());
        result.put("actualVolume", context.getActualVolume());
        return result;
    }

    private record ConsumerCode(GasDynamicToken token, GasMember member) { }
    private ConsumerCode consumerCode(String token)
    {
        GasDynamicToken hint = validToken(token, GasDynamicToken.TYPE_MEMBER);
        identities.lockConsumer(hint.getRefId());
        // The code may have been revoked while waiting for the recipient lock.
        GasDynamicToken current = tokenMapper.selectValidByTokenForUpdate(token.trim(), GasDynamicToken.TYPE_MEMBER, new Date());
        if (current == null) throw new ServiceException("会员码已失效，请让用户重新展示");
        GasMember member = memberMapper.selectMemberById(current.getRefId());
        requireActiveMember(member);
        return new ConsumerCode(current, member);
    }

    private GasDynamicToken validToken(String token, String type)
    {
        if (StringUtils.isEmpty(token) || token.trim().length() != 32)
        {
            throw new ServiceException("动态码格式不正确");
        }
        GasDynamicToken dynamicToken = tokenMapper.selectValidByToken(token.trim(), type, new Date());
        if (dynamicToken == null)
        {
            throw new ServiceException("动态码无效、已过期或已使用，请让司机刷新");
        }
        return dynamicToken;
    }

    private GasShift requireCurrentOwnShift(H5User user)
    {
        shiftService.requireWorkUser(user, false);
        GasShift active = shiftService.selectActiveByStation(user.getStationId());
        if (active == null || !user.owns(active))
        {
            throw new ServiceException("请先开始当班；如他人当班需先完成交班");
        }
        return active;
    }

    private void requireSameStation(H5User user, Long stationId)
    {
        if (!user.getStationId().equals(stationId))
        {
            throw new ServiceException("跨站订单不可在本站核销");
        }
    }

    private void requireActiveMember(GasMember member)
    {
        if (member == null || !"0".equals(member.getStatus()) || (StringUtils.isEmpty(member.getPhone()) || member.getPhoneBoundAt()==null))
        {
            throw new ServiceException("会员不存在、未绑手机号或已停用");
        }
    }

    private Map<String, Object> orderView(GasOrder order, Long shiftId)
    {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", order.getOrderNo());
        result.put("source", order.getSource());
        result.put("rehearsal", order.isRehearsal());
        result.put("stationName", order.getStationName());
        result.put("gunNo", order.getGunNo());
        result.put("gasType", order.getGasType());
        result.put("memberPhone", maskPhone(order.getMemberPhone()));
        result.put("orderAmount", order.getOrderAmount());
        result.put("payAmount", order.getPayAmount());
        result.put("estVolume", order.getEstVolume());
        result.put("shiftId", shiftId);
        return result;
    }

    private List<Map<String, Object>> stationGuns(Long stationId)
    {
        GasGun query = new GasGun();
        query.setStationId(stationId);
        List<Map<String, Object>> result = new ArrayList<>();
        for (GasGun gun : gunMapper.selectGunList(query))
        {
            if (!"0".equals(gun.getStatus()))
            {
                continue;
            }
            GasGunPrice price = priceMapper.selectCurrentPriceByGunId(gun.getGunId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("gunId", gun.getGunId());
            item.put("gunNo", gun.getGunNo());
            item.put("gasType", gun.getGasType());
            item.put("unitPrice", price == null ? null : price.getPrice());
            item.put("enabled", price != null);
            result.add(item);
        }
        return result;
    }

    private void validateAmount(BigDecimal amount)
    {
        if (amount == null || amount.compareTo(new BigDecimal("0.01")) < 0)
        {
            throw new ServiceException("下单金额至少 0.01 元");
        }
        if (amount.stripTrailingZeros().scale() > 2)
        {
            throw new ServiceException("下单金额最多保留两位小数");
        }
        BigDecimal max = new BigDecimal(configService.selectConfigValue("order.amount.max", "99999"));
        if (amount.compareTo(max) > 0)
        {
            throw new ServiceException("单笔下单金额不能超过 " + max.stripTrailingZeros().toPlainString() + " 元");
        }
    }

    private void requireActualVolume(BigDecimal actualVolume)
    {
        if (actualVolume == null || actualVolume.compareTo(BigDecimal.ZERO) <= 0)
        {
            throw new ServiceException("实际加气量必须大于0");
        }
        if (actualVolume.stripTrailingZeros().scale() > 2)
        {
            throw new ServiceException("实际加气量最多保留两位小数");
        }
        if (actualVolume.compareTo(new BigDecimal("999999999999.99")) > 0)
        {
            throw new ServiceException("实际加气量超出可记录范围");
        }
    }

    private void insertLog(Long orderId, String from, String to, String action, String type, String operator, String reason)
    {
        GasOrderLog entry = new GasOrderLog();
        entry.setOrderId(orderId);
        entry.setFromStatus(from);
        entry.setToStatus(to);
        entry.setAction(action);
        entry.setOperatorType(type);
        entry.setOperator(operator);
        entry.setReason(reason);
        if (orderLogMapper.insertLog(entry) != 1) throw new ServiceException("订单日志写入失败");
    }

    private static String maskPhone(String phone)
    {
        if (phone == null || phone.length() < 7)
        {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static String unit(String gasType)
    {
        return "CNG".equals(gasType) ? "m³" : "kg";
    }

    private static String generateOrderNo(boolean rehearsal)
    {
        return (rehearsal ? "TRP" : "PO") + com.gas.common.utils.DateUtils.dateTimeNow("yyyyMMddHHmmss")
                + String.format("%04d", new java.security.SecureRandom().nextInt(10000));
    }

    private static Date plusMinutes(int minutes)
    {
        return Date.from(LocalDateTime.now().plusMinutes(minutes).atZone(ZoneId.systemDefault()).toInstant());
    }
}
