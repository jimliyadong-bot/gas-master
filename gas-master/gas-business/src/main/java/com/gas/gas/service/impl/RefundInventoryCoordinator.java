package com.gas.gas.service.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.mapper.*;
import com.gas.gas.mapper.GasInventoryAccountingMapper.*;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.service.InventoryAccountingFacts;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Internal M4/M2 bridge, never an HTTP or channel entry point.
 * Caller commits order state, refund evidence, M3 invalidation/log and coupon effects in the SAME transaction.
 * No new reservation is manufactured during refund processing or failure recovery.
 */
@Service
@Transactional(propagation=Propagation.MANDATORY,rollbackFor=Exception.class)
public class RefundInventoryCoordinator {
    private final InventoryAccountingGate gate;
    private final GasOrderMapper orders;
    private final GasInventoryAccountingMapper accounting;
    private final GasInventoryPoolMapper pools;
    private final GasInventoryLedgerMapper ledgers;
    private final InventoryAccountingFacts facts;
    private final InventoryAccountingV2Service inventory;
    private record Locked(GasOrder order,Task task,Reservation reservation,GasInventoryPool pool) { }

    public RefundInventoryCoordinator(InventoryAccountingGate gate,GasOrderMapper orders,
            GasInventoryAccountingMapper accounting,GasInventoryPoolMapper pools,GasInventoryLedgerMapper ledgers,
            InventoryAccountingFacts facts,InventoryAccountingV2Service inventory) {
        this.gate=gate;this.orders=orders;this.accounting=accounting;this.pools=pools;this.ledgers=ledgers;
        this.facts=facts;this.inventory=inventory;
    }

    /** Order already changed to REFUNDING in this transaction; existing stock remains reserved. */
    public void hold(Long orderId,Long paymentId) {
        Locked state=lock(orderId,paymentId,"REFUNDING");
        if(state.reservation()==null && "PENDING".equals(state.task().taskStatus()))
            one(accounting.pauseTaskForRefund(orderId));
        // Already PAUSED (including unrelated corruption) is preserved, never re-labelled as refund-owned.
    }

    /** Trusted final failure only; caller already changed REFUNDING -> PAID and invalidated old contexts. */
    public void resumeAfterFailure(Long orderId,Long paymentId) {
        Locked state=lock(orderId,paymentId,"PAID");
        if("PAUSED".equals(state.task().taskStatus()) && "REFUND_HOLD".equals(accounting.taskErrorCode(orderId))) {
            if(state.reservation()==null) one(accounting.resumeTaskAfterRefund(orderId));
            else one(accounting.taskState(orderId,"DONE"));
        }
        // PENDING is already eligible for M2 recovery. Other PAUSED causes remain paused.
    }

    /** Verified channel SUCCESS only; REFUNDED is an in-transaction state until all effects commit. */
    public void finishSuccess(Long orderId,Long paymentId,String operator) {
        if(operator==null || operator.isBlank() || operator.length()>64 || operator.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid refund accounting operator");
        Locked state=lock(orderId,paymentId,"REFUNDED");
        if(state.reservation()!=null)inventory.release(orderId,state.order().getEstVolume(),operator);
        // A paid fact can exist before the reserve worker ran. In that case, cancel only: no RELEASE ledger or pool decrement.
        if(!"CANCELLED".equals(state.task().taskStatus()))one(accounting.taskState(orderId,"CANCELLED"));
    }

    private Locked lock(Long orderId,Long paymentId,String requiredStatus) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Refund inventory effects require an active READ_COMMITTED transaction");
        gate.requireActive();
        GasOrder order=orders.selectOrderByIdForUpdate(orderId);
        check(order!=null && Objects.equals(order.getOrderId(),orderId) && requiredStatus.equals(order.getStatus()));
        check(order.getUnitPrice()!=null && order.getUnitPrice().signum()>0 && order.getOrderAmount()!=null && order.getOrderAmount().signum()>0);
        BigDecimal expected=order.getOrderAmount().divide(order.getUnitPrice(),2,RoundingMode.HALF_UP);
        check(expected.signum()>0 && order.getEstVolume()!=null && expected.compareTo(order.getEstVolume())==0);
        List<Payment> payments=accounting.lockSuccessfulPayments(orderId);
        check(payments!=null && payments.size()==1);
        check(orders.hasVerifiedPayment(orderId));
        Payment payment=payments.get(0);
        check(payment!=null && Objects.equals(payment.txnId(),paymentId) && Objects.equals(payment.orderId(),orderId)
                && Objects.equals(payment.merchantId(),order.getMerchantId()) && payment.amount()!=null
                && order.getPayAmount()!=null && payment.amount().signum()>0 && payment.amount().compareTo(order.getPayAmount())==0);
        Task task=accounting.lockTask(orderId);
        check(task!=null && Objects.equals(task.orderId(),orderId) && Objects.equals(task.payTxnId(),paymentId)
                && task.expectedQty()!=null && task.expectedQty().compareTo(expected)==0);
        Reservation reservation=accounting.lockReservation(orderId);
        GasInventoryPool pool=pools.selectPoolForUpdate(order.getStationId(),order.getGasType());
        check(pool!=null && Objects.equals(pool.getPoolId(),task.poolId()) && Objects.equals(pool.getBuyerId(),order.getBuyerId())
                && Objects.equals(pool.getStationId(),order.getStationId()) && Objects.equals(pool.getGasType(),order.getGasType()));
        check(accounting.countConsumption(orderId)==0 && ledgers.countByOrder(orderId,"CONSUME")==0
                && ledgers.countByOrder(orderId,"CONSUME_TOTAL")==0 && ledgers.countByOrder(orderId,"RESERVE_END")==0);
        boolean terminal="REFUNDED".equals(requiredStatus);
        if(reservation==null) {
            check(ledgers.countByOrder(orderId,"RESERVE")==0 && ledgers.countByOrder(orderId,"RELEASE")==0);
            check("PENDING".equals(task.taskStatus()) || "PAUSED".equals(task.taskStatus()) || (terminal && "CANCELLED".equals(task.taskStatus())));
        } else {
            check(Objects.equals(reservation.orderId(),orderId) && Objects.equals(reservation.poolId(),pool.getPoolId())
                    && reservation.reservedQty()!=null && reservation.reservedQty().compareTo(expected)==0
                    && reservation.endedQty()!=null && reservation.endedQty().signum()>=0
                    && (Integer.valueOf(1).equals(reservation.accountingVersion()) || Integer.valueOf(2).equals(reservation.accountingVersion())));
            Source source=accounting.source(reservation.reserveLedgerId());
            check(source!=null && "RESERVE".equals(source.bizType()) && Objects.equals(source.orderId(),orderId)
                    && Objects.equals(source.poolId(),pool.getPoolId()) && Long.valueOf(0).equals(source.receiptId())
                    && source.qty()!=null && source.qty().compareTo(expected)==0 && ledgers.countByOrder(orderId,"RESERVE")==1);
            if(reservation.endedQty().signum()==0) {
                check(reservation.endKind()==null && reservation.endLedgerId()==null && pool.getReserved()!=null
                        && pool.getReserved().compareTo(expected)>=0 && ledgers.countByOrder(orderId,"RELEASE")==0);
                check("PENDING".equals(task.taskStatus()) || "PAUSED".equals(task.taskStatus()) || "DONE".equals(task.taskStatus()));
            } else {
                check(terminal && ("RELEASE".equals(reservation.endKind()) || "LEGACY_RELEASE".equals(reservation.endKind())));
                facts.endedReservation(reservation,order,pool);
                check("DONE".equals(task.taskStatus()) || "CANCELLED".equals(task.taskStatus()));
            }
        }
        return new Locked(order,task,reservation,pool);
    }
    private static void one(int changed){check(changed==1);}
    private static void check(boolean ok){if(!ok)throw new ServiceException("退款与M2预占事实不一致，停止自动处理");}
}
