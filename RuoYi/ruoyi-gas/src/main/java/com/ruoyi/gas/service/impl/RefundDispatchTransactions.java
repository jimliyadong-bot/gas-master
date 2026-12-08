package com.ruoyi.gas.service.impl;

import java.util.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.pay.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Short independent transactions only. Called by the nontransactional dispatcher through Spring. */
@Service
@Transactional(propagation=Propagation.REQUIRES_NEW,isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
public class RefundDispatchTransactions {
    public record Claim(long refundId,String token,boolean firstDispatch,boolean localOnly) { }
    /** Internal handoff, never serialize/log this merchant configuration or accept it from HTTP. */
    public record NetworkPlan(RefundRequest request,GasBuyerMerchant merchant,IPayGateway gateway) { }
    public enum Failure {
        ROUTE_UNAVAILABLE("LOCAL_RETRY"),TRANSPORT_UNCERTAIN("TRANSPORT"),UNSUPPORTED_CHANNEL("UNSUPPORTED"),
        INVALID_CHANNEL_RESULT("LOCAL_RETRY"),LOCAL_SETTLEMENT_RETRY("LOCAL_RETRY");
        final String eventType;Failure(String eventType){this.eventType=eventType;}
    }
    private record Locked(GasRefund refund,GasOrder order) { }
    private final GasRefundMapper refunds;
    private final GasOrderMapper orders;
    private final GasPayTxnMapper payments;
    private final GasBuyerMerchantMapper merchants;
    private final PayGatewayRouter router;
    public RefundDispatchTransactions(GasRefundMapper refunds,GasOrderMapper orders,GasPayTxnMapper payments,
            GasBuyerMerchantMapper merchants,PayGatewayRouter router) {
        this.refunds=refunds;this.orders=orders;this.payments=payments;this.merchants=merchants;this.router=router;
    }
    public Claim claim(long id) {
        Locked state=lock(id);if(state==null)return null;
        GasRefund row=state.refund();
        if(!"PROCESSING".equals(row.getStatus()) || !Integer.valueOf(0).equals(row.getReviewRequired()))return null;
        row.toObservation();check(row.getRevision()!=null && row.getRevision()>=0 && row.getDispatchCount()!=null && row.getDispatchCount()>=0);
        String token=UUID.randomUUID().toString().replace("-","");
        int changed=refunds.claim(id,row.getRevision(),token);
        if(changed==0)return null; // Not due/another live lease: no acquisition, no channel or local effects.
        check(changed==1);
        return new Claim(id,token,row.getDispatchCount()==0,
                row.toObservation().status().terminal() || !"REFUNDING".equals(state.order().getStatus()));
    }
    /** Re-read immediately before EACH RPC, including resubmission after a query. */
    public NetworkPlan network(Claim claim,boolean resubmitAfterUnknown) {
        Locked state=lock(claim.refundId());if(state==null)return null;
        GasRefund row=state.refund();GasOrder order=state.order();
        if(!"PROCESSING".equals(row.getStatus()) || !Integer.valueOf(0).equals(row.getReviewRequired())
                || !Objects.equals(row.getLeaseToken(),claim.token()) || refunds.liveLease(claim.refundId(),claim.token())!=1)return null;
        if(row.toObservation().status().terminal())return null;
        if(resubmitAfterUnknown && !"UNKNOWN".equals(row.getChannelStatus()))return null;
        check("REFUNDING".equals(order.getStatus()) && Objects.equals(row.getMemberId(),order.getMemberId())
                && Objects.equals(row.getBuyerId(),order.getBuyerId()) && Objects.equals(row.getStationId(),order.getStationId())
                && Objects.equals(row.getMerchantId(),order.getMerchantId()) && order.getPayAmount()!=null
                && row.getAmount().compareTo(order.getPayAmount())==0 && order.getRefundedAmount()!=null && order.getRefundedAmount().signum()==0);
        List<GasPayTxn> successful=payments.selectTxnsByOrderId(order.getOrderId()).stream().filter(t->GasPayTxn.STATUS_SUCCESS.equals(t.getStatus())).toList();
        check(successful.size()==1);
        GasPayTxn txn=successful.get(0);
        check(Objects.equals(txn.getTxnId(),row.getTxnId()) && Objects.equals(txn.getOrderId(),order.getOrderId()));
        GasBuyerMerchant merchant=merchants.selectMerchantById(txn.getMerchantId());
        check(merchant!=null && Objects.equals(merchant.getBuyerId(),order.getBuyerId()));
        IPayGateway gateway=router.routeForPayment(txn,merchant);
        RefundRequest original=PaymentRouteSnapshot.refundRequest(txn,merchant,router.mode(),row.getRefundNo(),row.getReason());
        check(original.equals(row.toRequest()));
        return new NetworkPlan(original,merchant,gateway);
    }
    /** A stale worker may not overwrite another lease's error/backoff or a settled/held row. */
    public void finish(Claim claim,Failure failure) {
        Locked state=lock(claim.refundId());if(state==null)return;
        GasRefund row=state.refund();
        if(!"PROCESSING".equals(row.getStatus()) || !Integer.valueOf(0).equals(row.getReviewRequired())
                || !Objects.equals(row.getLeaseToken(),claim.token()))return;
        if(failure!=null)check(refunds.appendEvent(UUID.randomUUID().toString().replace("-",""),row.getRefundId(),row.getOrderId(),
                failure.eventType,null,null,failure.name())==1);
        check(refunds.releaseLease(claim.refundId(),claim.token(),failure==null?null:failure.name())==1);
    }
    private Locked lock(long id) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Refund dispatch metadata requires an active READ_COMMITTED transaction");
        GasRefund hint=refunds.find(id);if(hint==null)return null;
        GasOrder order=orders.selectOrderByIdForUpdate(hint.getOrderId());GasRefund row=refunds.lock(id);
        check(order!=null && row!=null && Objects.equals(row.getRefundId(),id) && Objects.equals(row.getOrderId(),order.getOrderId()));
        return new Locked(row,order);
    }
    private static void check(boolean ok){if(!ok)throw new ServiceException("退款派发原事实或租约不一致，停止本次派发");}
}
