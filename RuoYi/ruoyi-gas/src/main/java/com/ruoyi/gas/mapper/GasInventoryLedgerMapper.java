package com.ruoyi.gas.mapper;

import java.math.BigDecimal;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.ruoyi.gas.domain.GasInventoryLedger;

/**
 * 库存流水 数据层（只追加）
 *
 * @author gas
 */
public interface GasInventoryLedgerMapper
{
    public List<GasInventoryLedger> selectLedgerList(GasInventoryLedger ledger);

    public int insertLedger(GasInventoryLedger ledger);

    /** 订单某类型流水计数（核销幂等检查） */
    public int countByOrder(@Param("orderId") Long orderId, @Param("bizType") String bizType);

    /** Versioned read-only reconciliation; malformed legacy/mixed facts are errors, not zero balances. */
    default BigDecimal sumOrderReserved(Long orderId, Long poolId)
    {
        BigDecimal result = readOrderReservationBalance(orderId, poolId);
        if (result == null || result.signum() < 0)
            throw new com.ruoyi.common.exception.ServiceException("订单预占流水版本或数量异常，请核查");
        return result;
    }

    BigDecimal readOrderReservationBalance(@Param("orderId") Long orderId, @Param("poolId") Long poolId);

    /** 按池重算余额：sum(各类型数量) —— IN/RESERVE/RELEASE/CONSUME/ADJUST 符号由 SQL 处理 */
    public BigDecimal sumByPool(Long poolId);
}
