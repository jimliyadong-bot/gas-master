package com.gas.gas.service.impl;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.LinkedHashSet;
import java.util.Set;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.mapper.*;
import com.gas.gas.mapper.GasInventoryAccountingMapper.Pending;
import com.gas.gas.mapper.GasInventoryAccountingMapper.Reservation;
import com.gas.gas.mapper.GasInventoryAccountingMapper.Source;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.service.InventoryAccountingFacts;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V2 accounting kernel, not an HTTP redemption endpoint. The authenticated staff/order service
 * must complete the order/token/log in the SAME transaction. All callers require explicit ACTIVE.
 * No automatic migration, activation, old-ledger rewriting or fallback.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
public class InventoryAccountingV2Service
{
    private final InventoryAccountingGate gate;
    private final GasInventoryAccountingMapper accounting;
    private final GasInventoryPoolMapper pools;
    private final GasPurchaseReceiptMapper receipts;
    private final GasInventoryLedgerMapper ledgers;
    private final GasOrderMapper orders;
    private final InventoryAccountingFacts facts;

    public InventoryAccountingV2Service(InventoryAccountingGate gate, GasInventoryAccountingMapper accounting,
            GasInventoryPoolMapper pools, GasPurchaseReceiptMapper receipts, GasInventoryLedgerMapper ledgers, GasOrderMapper orders, InventoryAccountingFacts facts)
    {
        this.gate = gate; this.accounting = accounting; this.pools = pools;
        this.receipts = receipts; this.ledgers = ledgers; this.orders = orders; this.facts = facts;
    }

    public Set<Long> consume(Long orderId, BigDecimal actual, String operator)
    {
        gate.requireActive();
        positive(actual);
        operator(operator);
        GasOrder order = orders.selectOrderByIdForUpdate(orderId);
        require(order != null && GasOrder.STATUS_PAID.equals(order.getStatus()), "仅可对已支付订单记账");
        Reservation reservation = accounting.lockReservation(orderId);
        require(reservation != null, "预占事实缺失，须先完成支付预占恢复");
        GasInventoryPool pool = pools.selectPoolForUpdate(order.getStationId(), order.getGasType());
        require(pool != null && Objects.equals(pool.getBuyerId(), order.getBuyerId()), "订单库存归属不一致");
        require(Objects.equals(reservation.poolId(), pool.getPoolId()) && reservation.endedQty().signum() == 0
                && reservation.reservedQty().compareTo(order.getEstVolume()) == 0, "订单预占生命周期或数量不一致");
        Source original = accounting.source(reservation.reserveLedgerId());
        require(original != null && "RESERVE".equals(original.bizType()) && Objects.equals(original.orderId(), orderId)
                && Objects.equals(original.poolId(), pool.getPoolId()) && original.receiptId() == 0L
                && original.qty().compareTo(reservation.reservedQty()) == 0, "预占来源流水不一致");
        require(pool.getReserved().compareTo(reservation.reservedQty()) >= 0, "库存池预占与订单不一致");
        require(accounting.countConsumption(orderId) == 0 && ledgers.countByOrder(orderId, "CONSUME") == 0
                && ledgers.countByOrder(orderId, "CONSUME_TOTAL") == 0, "订单已记账，请勿重复核销");

        Long totalId = ledger(pool.getPoolId(), orderId, "CONSUME_TOTAL", actual, operator);
        one(accounting.insertConsumption(orderId, pool.getPoolId(), actual, totalId, operator));
        one(pools.addConsumed(pool.getPoolId(), actual));
        // No availability rejection: the entire actual quantity is a fact, unallocated part stays pending.
        Set<Long> touched = allocateLocked(pool, totalId, "INITIAL", operator);
        Long endId = ledger(pool.getPoolId(), orderId, "RESERVE_END", reservation.reservedQty(), operator);
        one(accounting.endReservation(orderId, pool.getPoolId(), endId));
        one(pools.addReserved(pool.getPoolId(), reservation.reservedQty().negate()));
        return touched;
    }

    /** Accounting-only terminal release; does not initiate or complete any external refund. */
    public void release(Long orderId, BigDecimal qty, String operator)
    {
        gate.requireActive(); positive(qty); operator(operator);
        GasOrder order=orders.selectOrderByIdForUpdate(orderId);
        require(order!=null && ("CLOSED".equals(order.getStatus()) || "REFUNDED".equals(order.getStatus())), "仅已核实终态可释放预占");
        Reservation r=accounting.lockReservation(orderId);
        GasInventoryPool pool=pools.selectPoolForUpdate(order.getStationId(),order.getGasType());
        require(r!=null && pool!=null && Objects.equals(pool.getBuyerId(),order.getBuyerId())
                && Objects.equals(r.poolId(),pool.getPoolId()) && r.reservedQty().compareTo(qty)==0, "释放数量或归属不一致");
        Source original=accounting.source(r.reserveLedgerId());
        require(original!=null && "RESERVE".equals(original.bizType()) && Objects.equals(original.orderId(),orderId)
                && Objects.equals(original.poolId(),pool.getPoolId()) && original.qty().compareTo(qty)==0, "预占来源流水不一致");
        if (r.endedQty().signum()>0) {
            facts.endedReservation(r, order, pool);
            require("RELEASE".equals(r.endKind()) || "LEGACY_RELEASE".equals(r.endKind()), "预占已按其他方式结束");
            require(r.endedQty().compareTo(qty)==0 && accounting.released(orderId,pool.getPoolId()).compareTo(qty)==0, "预占已按其他方式结束");
            return;
        }
        require(pool.getReserved().compareTo(qty)>=0, "库存池预占不足");
        Long end=ledger(pool.getPoolId(),orderId,"RELEASE",qty,operator);
        one(accounting.releaseReservation(orderId,pool.getPoolId(),end));
        one(pools.addReserved(pool.getPoolId(),qty.negate()));
    }

    /** Called inside the receipt/positive-adjustment transaction after its ledger and pool increment. */
    public Set<Long> allocateAfterSupply(Long poolId, Long sourceLedgerId, String operator)
    {
        gate.requireActive();
        operator(operator);
        GasInventoryPool pool = pools.selectPoolByIdForUpdate(poolId);
        require(pool != null, "库存池不存在");
        Source source = accounting.source(sourceLedgerId);
        require(source != null && Objects.equals(source.poolId(), poolId) && source.orderId() == 0L
                && source.qty().signum() > 0 && ("IN".equals(source.bizType()) || "ADJUST".equals(source.bizType())), "补分摊触发流水不合法");
        GasPurchaseReceipt receipt = receipts.selectReceiptById(source.receiptId());
        require(receipt != null && Objects.equals(receipt.getStationId(), pool.getStationId())
                && Objects.equals(receipt.getBuyerId(), pool.getBuyerId()) && Objects.equals(receipt.getGasType(), pool.getGasType()), "补分摊来源跨库存池");
        Set<Long> touched = allocateLocked(pool, sourceLedgerId, "IN".equals(source.bizType()) ? "RECEIPT" : "ADJUST", operator);
        touched.add(receipt.getBatchId());
        return touched;
    }

    private Set<Long> allocateLocked(GasInventoryPool pool, Long source, String kind, String operator)
    {
        // Pool -> pending ordered by occurrence -> receipts ordered by received_at/id. Never lock orders here.
        List<Pending> pending = accounting.lockPending(pool.getPoolId());
        Set<Long> touched = new LinkedHashSet<>();
        if (pending.isEmpty()) return touched;
        List<GasPurchaseReceipt> fifo = receipts.selectFifoForUpdate(pool.getStationId(), pool.getGasType());
        int index = 0;
        BigDecimal left = fifo.isEmpty() ? BigDecimal.ZERO : fifo.get(0).getRemain();
        for (Pending fact : pending) {
            facts.consumption(fact, pool, "INITIAL".equals(kind) ? accounting.source(source).orderId() : null);
            BigDecimal need = fact.pendingQty();
            while (need.signum() > 0 && index < fifo.size()) {
                GasPurchaseReceipt receipt = fifo.get(index);
                require(Objects.equals(receipt.getBuyerId(), pool.getBuyerId())
                        && Objects.equals(receipt.getStationId(), pool.getStationId())
                        && Objects.equals(receipt.getGasType(), pool.getGasType()) && left.signum() >= 0, "到货批次归属或剩余量异常");
                if (left.signum() == 0) {
                    index++;
                    left = index < fifo.size() ? fifo.get(index).getRemain() : BigDecimal.ZERO;
                    continue;
                }
                BigDecimal take = left.min(need);
                one(accounting.insertAllocation(fact.orderId(), pool.getPoolId(), receipt.getReceiptId(), take, kind, source, operator));
                one(receipts.addConsumed(receipt.getReceiptId(), take));
                one(accounting.decreasePending(fact.orderId(), pool.getPoolId(), take));
                touched.add(receipt.getBatchId());
                left = left.subtract(take);
                need = need.subtract(take);
            }
        }
        return touched;
    }

    private Long ledger(Long poolId, Long orderId, String kind, BigDecimal qty, String operator)
    {
        GasInventoryLedger entry = new GasInventoryLedger();
        entry.setPoolId(poolId); entry.setOrderId(orderId); entry.setReceiptId(0L);
        entry.setBizType(kind); entry.setQty(qty); entry.setOperator(operator);
        one(ledgers.insertLedger(entry));
        require(entry.getLedgerId() != null, "库存流水缺少主键");
        return entry.getLedgerId();
    }
    private static void operator(String value) { require(value != null && !value.isBlank() && value.length() <= 64, "操作人不合法"); }
    private static void positive(BigDecimal qty) { require(qty != null && qty.signum() > 0 && qty.stripTrailingZeros().scale() <= 2, "实际量必须为正且最多两位小数"); }
    private static void one(int changed) { require(changed == 1, "库存记账并发冲突或数据不一致"); }
    private static void require(boolean condition, String message) { if (!condition) throw new ServiceException(message); }
}
