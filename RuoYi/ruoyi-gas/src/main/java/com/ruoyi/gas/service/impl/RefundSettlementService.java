package com.ruoyi.gas.service.impl;

import java.util.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.pay.*;
import com.ruoyi.gas.service.IGasCouponService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Internal trusted-adapter boundary, NOT an HTTP callback or operator authorization API.
 * Invoke observe through Spring and let it COMMIT before separately invoking settle through Spring.
 * No channel I/O here. Local resource failure must not lose committed channel evidence.
 */
@Service
@Transactional(propagation=Propagation.REQUIRES_NEW,isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
public class RefundSettlementService {
    public enum Outcome { PROCESSING, READY, SUCCESS, FAILED, HELD }
    private final GasRefundMapper refunds;
    private final GasOrderMapper orders;
    private final GasPayTxnMapper payments;
    private final GasOrderLogMapper logs;
    private final GasRedeemVerificationMapper verifications;
    private final GasDynamicTokenMapper tokens;
    private final GasCouponMapper coupons;
    private final IGasCouponService couponService;
    private final RefundInventoryCoordinator inventory;
    private record Locked(GasRefund refund,GasOrder order) { }

    public RefundSettlementService(GasRefundMapper refunds,GasOrderMapper orders,GasPayTxnMapper payments,
            GasOrderLogMapper logs,GasRedeemVerificationMapper verifications,GasDynamicTokenMapper tokens,
            GasCouponMapper coupons,IGasCouponService couponService,RefundInventoryCoordinator inventory) {
        this.refunds=refunds;this.orders=orders;this.payments=payments;this.logs=logs;this.verifications=verifications;
        this.tokens=tokens;this.coupons=coupons;this.couponService=couponService;this.inventory=inventory;
    }

    /** Adapter must already authenticate/correlate provider identity and original route. Never bind client JSON here. */
    public Outcome observe(long refundId,RefundResult observation) {
        Locked state=lock(refundId);GasRefund row=state.refund();
        Objects.requireNonNull(observation).requireMatches(row.toRequest());
        RefundResult merged;
        try {merged=RefundResult.reconcile(row.toObservation(),observation);}
        catch(IllegalStateException conflict) {
            event(row,"CONFLICT",observation,"EVIDENCE_CONFLICT");
            hold(state);return Outcome.HELD; // Do not throw and roll back the conflict evidence/freeze.
        }
        event(row,"OBSERVATION",observation,null);
        if(Integer.valueOf(1).equals(row.getReviewRequired())){hold(state);return Outcome.HELD;}
        if(!merged.equals(row.toObservation())) {
            one(refunds.recordObservation(refundId,row.getRevision(),merged.status().name(),merged.channelRefundNo()));
            row.setChannelStatus(merged.status().name());row.setChannelRefundNo(merged.channelRefundNo());row.setRevision(row.getRevision()+1);
        }
        if("SUCCESS".equals(row.getStatus()) && !successfulOrder(state))return stateConflict(state);
        if("PROCESSING".equals(row.getStatus()) && !"REFUNDING".equals(state.order().getStatus()))return stateConflict(state);
        return outcome(row);
    }

    /** Separately committed channel terminal required; all local effects below share this new RC transaction. */
    public Outcome settle(long refundId) {
        Locked state=lock(refundId);GasRefund row=state.refund();GasOrder order=state.order();
        if(Integer.valueOf(1).equals(row.getReviewRequired())){hold(state);return Outcome.HELD;}
        // Old failed attempts may be revisited after a new attempt or redemption. Never restore PAID again.
        if("FAILED".equals(row.getStatus()))return Outcome.FAILED;
        if("SUCCESS".equals(row.getStatus())) {
            if(!successfulOrder(state))return stateConflict(state);
            return Outcome.SUCCESS;
        }
        check("PROCESSING".equals(row.getStatus()));
        if(!"REFUNDING".equals(order.getStatus()))return stateConflict(state);
        RefundResult stored=row.toObservation();
        if(!stored.status().terminal())return Outcome.PROCESSING;
        requireOriginalPayment(state);
        check(order.getRefundedAmount()!=null && order.getRefundedAmount().signum()==0);
        String operator="refund:"+row.getRefundId();
        if(stored.status()==RefundResult.Status.SUCCESS) {
            one(orders.finishRefund(order.getOrderId(),row.getAmount()));
            inventory.finishSuccess(order.getOrderId(),row.getTxnId(),operator);
            releaseCoupon(order);
            transition(order,"REFUNDING","REFUNDED","REFUND_SUCCESS",operator);
            one(refunds.finalizeSuccess(refundId,row.getRevision()));
            return Outcome.SUCCESS;
        }
        one(orders.restoreAfterRefundFailure(order.getOrderId()));
        inventory.resumeAfterFailure(order.getOrderId(),row.getTxnId());
        transition(order,"REFUNDING","PAID","REFUND_FAILED",operator);
        one(refunds.finalizeFailure(refundId,row.getRevision()));
        return Outcome.FAILED;
    }

    private Locked lock(long id) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Refund settlement requires an active READ_COMMITTED transaction");
        GasRefund hint=refunds.find(id);check(hint!=null);
        GasOrder order=orders.selectOrderByIdForUpdate(hint.getOrderId());
        GasRefund row=refunds.lock(id);
        check(order!=null && row!=null && Objects.equals(row.getRefundId(),id) && Objects.equals(row.getOrderId(),order.getOrderId())
                && Objects.equals(row.getMemberId(),order.getMemberId()) && Objects.equals(row.getBuyerId(),order.getBuyerId())
                && Objects.equals(row.getStationId(),order.getStationId()) && Objects.equals(row.getMerchantId(),order.getMerchantId())
                && row.getAmount()!=null && order.getPayAmount()!=null && row.getAmount().compareTo(order.getPayAmount())==0
                && row.getRevision()!=null && row.getRevision()>=0
                && (Integer.valueOf(0).equals(row.getReviewRequired()) || Integer.valueOf(1).equals(row.getReviewRequired())));
        row.toObservation(); // Reject malformed stored request/evidence, never reconstruct from current prices.
        check(("PROCESSING".equals(row.getStatus()) && row.getFinalizedAt()==null && row.getRefundedAt()==null)
                || ("SUCCESS".equals(row.getStatus()) && "SUCCESS".equals(row.getChannelStatus()) && row.getFinalizedAt()!=null && row.getRefundedAt()!=null)
                || ("FAILED".equals(row.getStatus()) && "FAILED_FINAL".equals(row.getChannelStatus()) && row.getFinalizedAt()!=null && row.getRefundedAt()==null));
        return new Locked(row,order);
    }

    private void requireOriginalPayment(Locked state) {
        GasRefund row=state.refund();
        // All payment writers hold this order lock first. RC read is stable for this order until commit.
        List<GasPayTxn> successful=payments.selectTxnsByOrderId(row.getOrderId()).stream()
                .filter(p->GasPayTxn.STATUS_SUCCESS.equals(p.getStatus())).toList();
        check(successful.size()==1);
        GasPayTxn txn=successful.get(0);
        check(Objects.equals(txn.getTxnId(),row.getTxnId()) && Objects.equals(txn.getOrderId(),row.getOrderId())
                && Objects.equals(txn.getMerchantId(),row.getMerchantId()) && Objects.equals(txn.getMerchantNoSnapshot(),row.getMerchantNo())
                && Objects.equals(txn.getOutTradeNo(),row.getOutTradeNo()) && Objects.equals(txn.getChannelTradeNo(),row.getChannelTradeNo())
                && Objects.equals(txn.getCurrencySnapshot(),row.getCurrency()) && txn.getAmount()!=null && txn.getAmount().compareTo(row.getPaidAmount())==0
                && txn.getMerchantChannelSnapshot()!=null && !txn.getMerchantChannelSnapshot().isBlank()
                && ("MOCK".equals(txn.getGatewayModeSnapshot()) || "REAL".equals(txn.getGatewayModeSnapshot())));
        // No current-merchant lookup: a configuration change cannot erase an already verified channel result.
    }
    private void releaseCoupon(GasOrder order) {
        if(order.getCouponId()==null)return;
        GasCoupon coupon=coupons.selectCouponByIdForUpdate(order.getCouponId());
        check(coupon!=null && Objects.equals(coupon.getMemberId(),order.getMemberId()) && Objects.equals(coupon.getBuyerId(),order.getBuyerId())
                && Objects.equals(coupon.getUsedOrderId(),order.getOrderId()) && "USED".equals(coupon.getStatus()) && coupon.getExpireAt()!=null);
        one(couponService.release(order.getCouponId(),order.getOrderId()));
    }
    private Outcome stateConflict(Locked state) {
        event(state.refund(),"CONFLICT",state.refund().toObservation(),"ORDER_STATE_CONFLICT");hold(state);return Outcome.HELD;
    }
    private void hold(Locked state) {
        int changed=refunds.holdOrder(state.order().getOrderId());
        if(!Integer.valueOf(1).equals(state.refund().getReviewRequired()))check(changed>=1);
        GasOrder order=state.order();
        if("PAID".equals(order.getStatus())) {
            one(orders.holdPaidForRefundConflict(order.getOrderId()));
            transition(order,"PAID","REFUNDING","REFUND_CONFLICT","refund:"+state.refund().getRefundId());
        } else if("REFUNDING".equals(order.getStatus())) {
            // Keep the existing invalidating watermark; revoke any stray unused authorizations too.
            invalidate(order.getOrderId());
        }
        // COMPLETED/REFUNDED/CLOSED never rewind, release inventory or restore coupons on conflicting evidence.
    }
    private void transition(GasOrder order,String from,String to,String action,String operator) {
        GasOrderLog log=new GasOrderLog();log.setOrderId(order.getOrderId());log.setFromStatus(from);log.setToStatus(to);
        log.setAction(action);log.setOperatorType("SYSTEM");log.setOperator(operator);log.setReason(action);
        one(logs.insertLog(log));invalidate(order.getOrderId());
    }
    private void invalidate(Long orderId) {
        verifications.invalidateOrder(orderId);tokens.invalidateUnused(GasDynamicToken.TYPE_REDEEM,orderId);
    }
    private void event(GasRefund row,String type,RefundResult result,String error) {
        one(refunds.appendEvent(UUID.randomUUID().toString().replace("-",""),row.getRefundId(),row.getOrderId(),
                type,result.status().name(),result.channelRefundNo(),error));
    }
    private static boolean successfulOrder(Locked state) {
        return "REFUNDED".equals(state.order().getStatus()) && state.order().getRefundedAmount()!=null
                && state.order().getRefundedAmount().compareTo(state.refund().getAmount())==0;
    }
    private static Outcome outcome(GasRefund row) {
        if("SUCCESS".equals(row.getStatus()))return Outcome.SUCCESS;
        if("FAILED".equals(row.getStatus()))return Outcome.FAILED;
        return RefundResult.Status.valueOf(row.getChannelStatus()).terminal()?Outcome.READY:Outcome.PROCESSING;
    }
    private static void one(int changed){check(changed==1);}
    private static void check(boolean ok){if(!ok)throw new ServiceException("退款结算状态或原付款事实不一致，停止自动处理");}
}
