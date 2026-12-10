package com.gas.gas.service.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import com.gas.gas.domain.GasInventoryLedger;
import com.gas.gas.domain.GasInventoryPool;
import com.gas.gas.domain.GasOrder;
import com.gas.gas.mapper.*;
import com.gas.gas.mapper.GasInventoryAccountingMapper.*;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.service.InventoryAccountingFacts;
import com.gas.common.exception.ServiceException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable reservation kernel. Notification/scheduler wiring is deliberately separate from activation. */
@Service
public class InventoryReservationV2Service
{
    private final InventoryAccountingGate gate;
    private final GasInventoryAccountingMapper accounting;
    private final GasOrderMapper orders;
    private final GasInventoryPoolMapper pools;
    private final GasInventoryLedgerMapper ledgers;
    private final TransactionTemplate attemptTransaction;
    private final InventoryAccountingFacts facts;

    public InventoryReservationV2Service(InventoryAccountingGate gate, GasInventoryAccountingMapper accounting,
            GasOrderMapper orders, GasInventoryPoolMapper pools, GasInventoryLedgerMapper ledgers, PlatformTransactionManager manager, InventoryAccountingFacts facts)
    {
        this.gate=gate; this.accounting=accounting; this.orders=orders; this.pools=pools; this.ledgers=ledgers;
        this.facts=facts;
        this.attemptTransaction=new TransactionTemplate(manager);
        this.attemptTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.attemptTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** MUST be invoked in the SAME transaction that records SUCCESS and marks the order PAID. */
    @Transactional(propagation=Propagation.MANDATORY, rollbackFor=Exception.class)
    public void recordPaidIntent(Long orderId, Long paymentId)
    {
        gate.requireActive();
        GasOrder order=orders.selectOrderByIdForUpdate(orderId);
        check(order!=null && "PAID".equals(order.getStatus()));
        expected(order);
        Payment payment=payment(order);
        check(Objects.equals(payment.txnId(),paymentId));
        GasInventoryPool query=new GasInventoryPool(); query.setStationId(order.getStationId()); query.setGasType(order.getGasType());
        List<GasInventoryPool> matches=pools.selectPoolList(query);
        check(matches.size()==1 && Objects.equals(matches.get(0).getBuyerId(),order.getBuyerId()));
        Long poolId=matches.get(0).getPoolId();
        // Insert first: no missing-task gap lock followed by a pool lock. Same-order writers hold order lock.
        try { one(accounting.insertTask(orderId,poolId,paymentId,order.getEstVolume())); }
        catch (DuplicateKeyException duplicate) {
            Task existing=accounting.lockTask(orderId);
            check(existing!=null && Objects.equals(existing.poolId(),poolId) && Objects.equals(existing.payTxnId(),paymentId)
                    && existing.expectedQty().compareTo(order.getEstVolume())==0);
        }
    }

    /** Redemption uses the caller's order transaction; technical errors propagate and roll everything back. */
    @Transactional(propagation=Propagation.MANDATORY, rollbackFor=Exception.class)
    public void recoverInTransaction(Long orderId) {
        Integer isolation=TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation==null || isolation!=TransactionDefinition.ISOLATION_READ_COMMITTED)
            throw new IllegalStateException("Reservation recovery requires a READ_COMMITTED caller transaction");
        recoverLocked(orderId);
    }

    /** Notify-after-commit / retry scanner: a failed attempt cannot roll back committed payment. */
    public boolean tryRecover(Long orderId)
    {
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Reservation recovery must run after payment commit");
        try {
            return Boolean.TRUE.equals(attemptTransaction.execute(status -> recoverLocked(orderId)));
        } catch (RuntimeException failure) {
            // No exception text or payload is stored. Failure recording is a separate order-locked transaction.
            attemptTransaction.executeWithoutResult(status -> {
                gate.requireActive();
                GasOrder order=orders.selectOrderByIdForUpdate(orderId);
                if (order==null) return;
                Task task=accounting.lockTask(orderId);
                if (task==null) return;
                if (!"PENDING".equals(task.taskStatus())) {
                    if (failure instanceof Conflict || failure instanceof ServiceException) {
                        // A concurrent successful recovery must not be overwritten by stale failure reporting.
                        try { recoverLocked(orderId); }
                        catch (Conflict | ServiceException stillInconsistent) { one(accounting.pauseCorruptTask(orderId)); }
                    }
                    return;
                }
                boolean pause=failure instanceof Conflict || failure instanceof ServiceException || !"PAID".equals(order.getStatus());
                int delay=(int)Math.min(300L,30L << Math.min(task.failureCount(),4));
                one(accounting.failTask(orderId,pause?"PAUSED":"PENDING",pause?"INCONSISTENT_FACT":"RETRYABLE_DB",delay));
            });
            return false;
        }
    }

    /** Candidate IDs are read without locking tasks; each attempt acquires its own order lock first. */
    public int recoverDue(int limit)
    {
        if (limit<1 || limit>100) throw new IllegalArgumentException("limit must be 1..100");
        int done=0;
        for (Long orderId:accounting.dueTasks(limit)) if (tryRecover(orderId)) done++;
        return done;
    }

    private boolean recoverLocked(Long orderId)
    {
        gate.requireActive();
        GasOrder order=orders.selectOrderByIdForUpdate(orderId);
        check(order!=null);
        Task task=accounting.lockTask(orderId);
        check(task!=null);
        if ("PAID".equals(order.getStatus())) {
            expected(order);
            check(task.expectedQty().compareTo(order.getEstVolume())==0 && Objects.equals(payment(order).txnId(),task.payTxnId()));
        }
        Reservation reservation=accounting.lockReservation(orderId);
        GasInventoryPool pool=pools.selectPoolForUpdate(order.getStationId(),order.getGasType());
        check(pool!=null && Objects.equals(pool.getBuyerId(),order.getBuyerId()) && Objects.equals(task.poolId(),pool.getPoolId()));
        if (reservation!=null) validateReservation(reservation,order,pool);
        if ("REFUNDING".equals(order.getStatus())) {
            if (reservation==null) {
                // M4: a delayed payment-recovery invocation must not erase refund-pause provenance.
                if ("PENDING".equals(task.taskStatus())) one(accounting.pauseTaskForRefund(orderId));
                else check("PAUSED".equals(task.taskStatus()));
            } else one(accounting.taskState(orderId,"DONE"));
            return false;
        }
        if ("CLOSED".equals(order.getStatus()) || "REFUNDED".equals(order.getStatus())) {
            check(reservation==null || (reservation.endedQty().compareTo(reservation.reservedQty())==0
                    && ("RELEASE".equals(reservation.endKind()) || "LEGACY_RELEASE".equals(reservation.endKind()))));
            one(accounting.taskState(orderId,"CANCELLED"));
            return false;
        }
        if ("COMPLETED".equals(order.getStatus())) {
            check(reservation!=null && reservation.endedQty().compareTo(reservation.reservedQty())==0);
            Pending consumed=accounting.consumption(orderId);
            facts.consumption(consumed,pool,null);
            check(consumed.accountingVersion()==1 ? "LEGACY_CONSUME".equals(reservation.endKind()) : "CONSUME".equals(reservation.endKind()));
            one(accounting.taskState(orderId,"DONE"));
            return false;
        }
        check("PAID".equals(order.getStatus()));
        if (reservation!=null) {
            check(reservation.endedQty().signum()==0 && !"CANCELLED".equals(task.taskStatus()));
            one(accounting.taskState(orderId,"DONE"));
            return true;
        }
        check("PENDING".equals(task.taskStatus()) && ledgers.countByOrder(orderId,"RESERVE")==0
                && ledgers.countByOrder(orderId,"CONSUME")==0 && ledgers.countByOrder(orderId,"CONSUME_TOTAL")==0);
        GasInventoryLedger entry=new GasInventoryLedger();
        entry.setPoolId(pool.getPoolId()); entry.setOrderId(orderId); entry.setReceiptId(0L);
        entry.setBizType("RESERVE"); entry.setQty(task.expectedQty()); entry.setOperator("m2-reserve");
        one(ledgers.insertLedger(entry));
        check(entry.getLedgerId()!=null);
        one(accounting.insertReservation(orderId,pool.getPoolId(),task.expectedQty(),entry.getLedgerId()));
        one(pools.addReserved(pool.getPoolId(),task.expectedQty()));
        one(accounting.taskState(orderId,"DONE"));
        return true;
    }

    private void validateReservation(Reservation r,GasOrder order,GasInventoryPool pool)
    {
        check(Objects.equals(r.poolId(),pool.getPoolId()) && r.reservedQty().compareTo(order.getEstVolume())==0);
        Source source=accounting.source(r.reserveLedgerId());
        check(source!=null && "RESERVE".equals(source.bizType()) && Objects.equals(source.orderId(),order.getOrderId())
                && Objects.equals(source.poolId(),pool.getPoolId()) && source.receiptId()==0L && source.qty().compareTo(r.reservedQty())==0);
        check(pool.getReserved().compareTo(r.reservedQty().subtract(r.endedQty()))>=0);
        if(r.endedQty().signum()>0) facts.endedReservation(r,order,pool);
    }
    private Payment payment(GasOrder order)
    {
        List<Payment> payments=accounting.lockSuccessfulPayments(order.getOrderId());
        check(payments.size()==1);
        Payment p=payments.get(0);
        check(Objects.equals(p.orderId(),order.getOrderId()) && Objects.equals(p.merchantId(),order.getMerchantId()) && p.amount().compareTo(order.getPayAmount())==0);
        check(orders.hasVerifiedPayment(order.getOrderId()));
        return p;
    }
    private void expected(GasOrder order)
    {
        check(order.getUnitPrice()!=null && order.getUnitPrice().signum()>0 && order.getOrderAmount()!=null && order.getOrderAmount().signum()>0);
        BigDecimal qty=order.getOrderAmount().divide(order.getUnitPrice(),2,RoundingMode.HALF_UP);
        check(qty.signum()>0 && order.getEstVolume()!=null && qty.compareTo(order.getEstVolume())==0);
    }
    private static void one(int changed) { check(changed==1); }
    private static void check(boolean ok) { if (!ok) throw new Conflict(); }
    private static final class Conflict extends RuntimeException
    {
        private static final long serialVersionUID=1L;
        Conflict() { super("M2 reservation facts are inconsistent; manual verification required"); }
    }
}
