package com.gas.gas.pay;

import java.nio.charset.StandardCharsets;
import java.util.*;
import com.gas.gas.pay.RefundResult.Status;

/** In-process fake provider, NOT durable platform state and NOT evidence of real money movement.
 * A new process has no provider evidence: query returns UNKNOWN, never fabricated failure/success.
 * Controls are Java test hooks only; do not expose them as public production HTTP callbacks.
 */
public final class FixtureRefundLedger {
    public enum Mode {PROCESSING, SUCCESS, FINAL_FAILURE, TIMEOUT_BEFORE_ACCEPT, TIMEOUT_AFTER_SUCCESS}
    public static final class TransportUncertain extends RuntimeException {
        private static final long serialVersionUID=1L;
        private TransportUncertain(){super("Mock refund transport outcome unknown; query the same refund number");}
    }
    private record PaymentKey(long merchantId,String outTradeNo) { }
    private record PaymentIdentity(long orderId,long txnId,String merchantNo,String channelTradeNo,long amount,String currency) {
        static PaymentIdentity from(RefundRequest r){return new PaymentIdentity(r.orderId(),r.txnId(),r.merchantNo(),r.channelTradeNo(),r.paidAmountFen(),r.currency());}
    }
    private final Mode mode;
    private final Map<String,RefundResult> refunds=new HashMap<>();
    private final Map<PaymentKey,PaymentIdentity> payments=new HashMap<>();
    private final Map<PaymentKey,String> latest=new HashMap<>();
    public FixtureRefundLedger(Mode mode){this.mode=Objects.requireNonNull(mode);}

    public synchronized RefundResult submit(RefundRequest request) {
        Objects.requireNonNull(request);
        RefundResult existing=refunds.get(request.refundNo());
        if(existing!=null){existing.requireMatches(request);return existing;}
        PaymentKey key=new PaymentKey(request.merchantId(),request.outTradeNo());
        PaymentIdentity payment=PaymentIdentity.from(request);
        if(payments.containsKey(key) && !payments.get(key).equals(payment))
            throw new IllegalArgumentException("Original mock payment identity changed");
        String preceding=latest.get(key);
        if(preceding!=null && refunds.get(preceding).status()!=Status.FAILED_FINAL)
            throw new IllegalStateException("Original payment already has a live or successful refund");
        if(mode==Mode.TIMEOUT_BEFORE_ACCEPT)throw new TransportUncertain();
        Status status=switch(mode) {
            case SUCCESS,TIMEOUT_AFTER_SUCCESS -> Status.SUCCESS;
            case FINAL_FAILURE -> Status.FAILED_FINAL;
            default -> Status.PROCESSING;
        };
        RefundResult result=result(request,status);
        payments.put(key,payment);latest.put(key,request.refundNo());refunds.put(request.refundNo(),result);
        if(mode==Mode.TIMEOUT_AFTER_SUCCESS)throw new TransportUncertain();
        return result;
    }
    public synchronized RefundResult query(RefundRequest request) {
        Objects.requireNonNull(request);RefundResult result=refunds.get(request.refundNo());
        if(result==null)return new RefundResult(request,Status.UNKNOWN,null);
        result.requireMatches(request);return result;
    }
    /** Explicit fixture-driven channel completion, no automatic timer and no network endpoint. */
    public synchronized RefundResult resolve(RefundRequest request,Status status) {
        RefundResult previous=refunds.get(request.refundNo());
        if(previous==null)throw new IllegalStateException("Cannot resolve a refund the mock provider never accepted");
        previous.requireMatches(request);
        RefundResult result=RefundResult.reconcile(previous,result(request,status));
        refunds.put(request.refundNo(),result);return result;
    }
    public synchronized int acceptedCount(){return refunds.size();}
    public synchronized long successfulCount(){return refunds.values().stream().filter(r->r.status()==Status.SUCCESS).count();}
    private static RefundResult result(RefundRequest request,Status status) {
        String receipt=status==Status.SUCCESS?"MOCK-RF-"+UUID.nameUUIDFromBytes((request.merchantId()+":"+request.refundNo()).getBytes(StandardCharsets.UTF_8)):null;
        return new RefundResult(request,status,receipt);
    }
}
