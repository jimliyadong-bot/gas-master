package com.ruoyi.gas.service;

import java.math.BigDecimal;
import java.util.Objects;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.GasInventoryPool;
import com.ruoyi.gas.domain.GasOrder;
import com.ruoyi.gas.mapper.GasInventoryAccountingMapper;
import com.ruoyi.gas.mapper.GasInventoryAccountingMapper.Pending;
import com.ruoyi.gas.mapper.GasInventoryAccountingMapper.Reservation;
import com.ruoyi.gas.mapper.GasInventoryAccountingMapper.Source;
import com.ruoyi.gas.mapper.GasOrderMapper;
import org.springframework.stereotype.Component;

/** Cross-table invariants, checked under the pool lock. Never acquire an order lock from this class. */
@Component
public class InventoryAccountingFacts
{
    private final GasInventoryAccountingMapper mapper;
    private final GasOrderMapper orders;
    public InventoryAccountingFacts(GasInventoryAccountingMapper mapper,GasOrderMapper orders) { this.mapper=mapper; this.orders=orders; }

    public void consumption(Pending fact,GasInventoryPool pool,Long inFlightOrder)
    {
        check(fact!=null && Objects.equals(fact.poolId(),pool.getPoolId()));
        // Ordinary read of immutable ownership, NOT FOR UPDATE: supply must not reverse-lock an order.
        GasOrder order=orders.selectOrderById(fact.orderId());
        check(order!=null && Objects.equals(order.getStationId(),pool.getStationId()) && Objects.equals(order.getGasType(),pool.getGasType())
                && Objects.equals(order.getBuyerId(),pool.getBuyerId()));
        boolean ownInFlight=Objects.equals(inFlightOrder,fact.orderId()) && "PAID".equals(order.getStatus());
        check(ownInFlight || ("COMPLETED".equals(order.getStatus()) && order.getActualVolume()!=null && order.getActualVolume().compareTo(fact.actualQty())==0));
        check(fact.actualQty().signum()>0 && fact.pendingQty().signum()>=0 && fact.pendingQty().compareTo(fact.actualQty())<=0);
        if (fact.accountingVersion()==2) {
            Source total=mapper.source(fact.totalLedgerId());
            source(total,fact.orderId(),pool.getPoolId(),"CONSUME_TOTAL",fact.actualQty());
            check(mapper.sumType(fact.orderId(),pool.getPoolId(),"CONSUME").signum()==0);
        } else {
            check(fact.accountingVersion()==1 && fact.totalLedgerId()==null && fact.pendingQty().signum()==0 && !ownInFlight);
            check(mapper.sumType(fact.orderId(),pool.getPoolId(),"CONSUME").compareTo(fact.actualQty())==0
                    && mapper.sumType(fact.orderId(),pool.getPoolId(),"CONSUME_TOTAL").signum()==0);
        }
        check(mapper.allocated(fact.orderId()).add(fact.pendingQty()).compareTo(fact.actualQty())==0);
        check(mapper.invalidAllocations(fact.orderId(),pool.getPoolId(),pool.getStationId(),pool.getGasType(),pool.getBuyerId())==0);
    }

    public void endedReservation(Reservation r,GasOrder order,GasInventoryPool pool)
    {
        check(r.endedQty().compareTo(r.reservedQty())==0);
        if ("CONSUME".equals(r.endKind()) || "RELEASE".equals(r.endKind())) {
            source(mapper.source(r.endLedgerId()),order.getOrderId(),pool.getPoolId(),"CONSUME".equals(r.endKind())?"RESERVE_END":"RELEASE",r.reservedQty());
        } else if ("LEGACY_CONSUME".equals(r.endKind())) {
            check(r.accountingVersion()==1 && r.endLedgerId()==null && "COMPLETED".equals(order.getStatus()) && order.getActualVolume()!=null);
            check(mapper.sumType(order.getOrderId(),pool.getPoolId(),"CONSUME").compareTo(order.getActualVolume())==0);
            BigDecimal rest=r.reservedQty().subtract(order.getActualVolume()).max(BigDecimal.ZERO);
            check(mapper.sumType(order.getOrderId(),pool.getPoolId(),"RELEASE").compareTo(rest)==0);
        } else {
            check("LEGACY_RELEASE".equals(r.endKind()) && r.accountingVersion()==1 && r.endLedgerId()==null);
            check(mapper.sumType(order.getOrderId(),pool.getPoolId(),"RELEASE").compareTo(r.reservedQty())==0
                    && mapper.sumType(order.getOrderId(),pool.getPoolId(),"CONSUME").signum()==0);
        }
    }

    private static void source(Source s,Long orderId,Long poolId,String kind,BigDecimal qty)
    {
        check(s!=null && Objects.equals(s.orderId(),orderId) && Objects.equals(s.poolId(),poolId)
                && kind.equals(s.bizType()) && s.receiptId()==0L && s.qty().compareTo(qty)==0);
    }
    private static void check(boolean ok) { if(!ok) throw new ServiceException("M2跨表账务不一致，已停止记账，请核查"); }
}
