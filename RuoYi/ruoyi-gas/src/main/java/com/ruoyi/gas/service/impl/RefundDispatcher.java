package com.ruoyi.gas.service.impl;

import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.ruoyi.gas.pay.RefundResult;
import com.ruoyi.gas.service.impl.RefundDispatchTransactions.*;
import com.ruoyi.gas.service.impl.RefundSettlementService.Outcome;

/** No transaction annotation: reject an outer transaction rather than suspend locks held by its caller.
 * Requires managed transaction/settlement collaborators. No HTTP or scheduler wiring yet.
 * Leases coordinate work; they do NOT cancel in-flight calls or replace provider refund-number idempotence.
 */
@Service
public class RefundDispatcher {
    public record Result(boolean claimed,Outcome outcome,Failure failure) { }
    private final RefundDispatchTransactions transactions;
    private final RefundSettlementService settlement;
    public RefundDispatcher(RefundDispatchTransactions transactions,RefundSettlementService settlement) {
        this.transactions=transactions;this.settlement=settlement;
    }
    public Result dispatch(long refundId) {
        outsideTransaction();
        Claim claim=transactions.claim(refundId); // Commit must succeed before any network operation.
        if(claim==null)return new Result(false,null,null);
        Failure failure=null;
        Failure phase=Failure.LOCAL_SETTLEMENT_RETRY;
        try {
            if(claim.localOnly())return new Result(true,settlement.settle(refundId),null);
            phase=Failure.ROUTE_UNAVAILABLE;
            NetworkPlan plan=transactions.network(claim,false);
            if(plan==null)return new Result(true,null,null);
            phase=Failure.TRANSPORT_UNCERTAIN;
            outsideTransaction();
            RefundResult result=claim.firstDispatch()?plan.gateway().refund(plan.merchant(),plan.request())
                    :plan.gateway().queryRefund(plan.merchant(),plan.request());
            phase=Failure.INVALID_CHANNEL_RESULT;validate(plan,result);
            phase=Failure.LOCAL_SETTLEMENT_RETRY;
            Outcome outcome=observeAndSettle(refundId,result);
            // Only an actually UNKNOWN retry query may authorize replay of the SAME immutable refund number.
            // Re-check lease, hold, channel evidence and current original route before the second RPC.
            if(!claim.firstDispatch() && result.status()==RefundResult.Status.UNKNOWN && outcome==Outcome.PROCESSING) {
                phase=Failure.ROUTE_UNAVAILABLE;
                NetworkPlan retry=transactions.network(claim,true);
                if(retry!=null) {
                    phase=Failure.TRANSPORT_UNCERTAIN;outsideTransaction();
                    RefundResult retried=retry.gateway().refund(retry.merchant(),retry.request());
                    phase=Failure.INVALID_CHANNEL_RESULT;validate(retry,retried);
                    phase=Failure.LOCAL_SETTLEMENT_RETRY;outcome=observeAndSettle(refundId,retried);
                }
            }
            return new Result(true,outcome,null);
        } catch(RuntimeException uncertain) {
            failure=phase==Failure.TRANSPORT_UNCERTAIN && uncertain instanceof UnsupportedOperationException
                    ?Failure.UNSUPPORTED_CHANNEL:phase;
            // No exception text/payload is persisted and no exception is translated into FAILED_FINAL.
            return new Result(true,null,failure);
        } finally {
            transactions.finish(claim,failure); // Separate transaction; recording failure itself may fail/propagate.
        }
    }
    private Outcome observeAndSettle(long id,RefundResult result) {
        Outcome observed=settlement.observe(id,result); // Independent commit completes before settle is entered.
        return observed==Outcome.READY?settlement.settle(id):observed;
    }
    private static void validate(NetworkPlan plan,RefundResult result) {
        Objects.requireNonNull(result,"Missing channel refund result").requireMatches(plan.request());
    }
    private static void outsideTransaction() {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Refund network dispatcher cannot run in a database transaction");
    }
}
