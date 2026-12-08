package com.ruoyi.gas.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Objects;
import com.ruoyi.gas.pay.RefundRequest;
import com.ruoyi.gas.pay.RefundResult;

/** Internal persistence snapshot, NOT an HTTP request/response or authorization decision.
 * Construct from locked order/payment facts. No mutable current-merchant lookup on retries.
 * Channel terminal evidence is separate from atomic local settlement (status).
 */
public class GasRefund {
    private Long refundId,orderId,txnId,actorId,memberId,buyerId,stationId,merchantId;
    private String refundNo,requestKey,source,operator,merchantNo,outTradeNo,channelTradeNo;
    private String currency,reason,status,channelStatus,channelRefundNo,lastErrorCode,leaseToken;
    private BigDecimal amount,paidAmount;
    private Integer reviewRequired;
    private Long revision,dispatchCount;
    private LocalDateTime leaseUntil,nextAttemptAt,finalizedAt,refundedAt,createTime,updateTime;

    public static GasRefund intent(RefundRequest request,String key,String source,long actorId,
            long memberId,long buyerId,long stationId,String operator) {
        Objects.requireNonNull(request);
        GasRefund row=new GasRefund();
        row.refundNo=request.refundNo();row.orderId=request.orderId();row.txnId=request.txnId();
        row.merchantId=request.merchantId();row.merchantNo=request.merchantNo();
        row.outTradeNo=request.outTradeNo();row.channelTradeNo=request.channelTradeNo();
        row.amount=BigDecimal.valueOf(request.refundAmountFen(),2);row.paidAmount=BigDecimal.valueOf(request.paidAmountFen(),2);
        row.currency=request.currency();row.reason=request.reason();row.requestKey=key;row.source=source;
        row.actorId=actorId;row.memberId=memberId;row.buyerId=buyerId;row.stationId=stationId;row.operator=operator;
        row.status="PROCESSING";row.channelStatus="UNKNOWN";row.reviewRequired=0;row.revision=0L;row.dispatchCount=0L;
        row.validateNewIntent();return row;
    }
    public void validateNewIntent() {
        toRequest();
        if(refundId!=null || requestKey==null || !requestKey.matches("[0-9a-f]{32}")
                || actorId==null || actorId<=0 || memberId==null || memberId<=0
                || buyerId==null || buyerId<=0 || stationId==null || stationId<=0
                || !("CUSTOMER".equals(source) || "ADMIN".equals(source))
                || ("CUSTOMER".equals(source) && !actorId.equals(memberId))
                || operator==null || operator.isBlank() || operator.length()>64
                || operator.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid refund intent identity");
        if(!"PROCESSING".equals(status) || !"UNKNOWN".equals(channelStatus) || !Integer.valueOf(0).equals(reviewRequired)
                || !Long.valueOf(0).equals(revision) || !Long.valueOf(0).equals(dispatchCount)
                || channelRefundNo!=null || leaseToken!=null || leaseUntil!=null || finalizedAt!=null || refundedAt!=null)
            throw new IllegalArgumentException("A new refund intent cannot contain channel or settlement facts");
    }
    public RefundRequest toRequest() {
        return new RefundRequest(refundNo,Objects.requireNonNull(orderId),Objects.requireNonNull(txnId),
                Objects.requireNonNull(merchantId),merchantNo,outTradeNo,channelTradeNo,
                RefundRequest.toFen(paidAmount),RefundRequest.toFen(amount),currency,reason);
    }
    public RefundResult toObservation() {
        return new RefundResult(toRequest(),RefundResult.Status.valueOf(channelStatus),channelRefundNo);
    }
    /** Call only after authenticating the principal and locking the requested order. */
    public void requireReplay(String source,long actorId,long orderId,String reason) {
        if(!Objects.equals(this.source,source) || !Objects.equals(this.actorId,actorId)
                || !Objects.equals(this.orderId,orderId) || !Objects.equals(this.reason,reason))
            throw new IllegalArgumentException("Idempotency key is bound to a different refund command");
    }
    public Long getRefundId(){return refundId;} public void setRefundId(Long v){refundId=v;}
    public Long getOrderId(){return orderId;} public void setOrderId(Long v){orderId=v;}
    public Long getTxnId(){return txnId;} public void setTxnId(Long v){txnId=v;}
    public Long getActorId(){return actorId;} public void setActorId(Long v){actorId=v;}
    public Long getMemberId(){return memberId;} public void setMemberId(Long v){memberId=v;}
    public Long getBuyerId(){return buyerId;} public void setBuyerId(Long v){buyerId=v;}
    public Long getStationId(){return stationId;} public void setStationId(Long v){stationId=v;}
    public Long getMerchantId(){return merchantId;} public void setMerchantId(Long v){merchantId=v;}
    public String getRefundNo(){return refundNo;} public void setRefundNo(String v){refundNo=v;}
    public String getRequestKey(){return requestKey;} public void setRequestKey(String v){requestKey=v;}
    public String getSource(){return source;} public void setSource(String v){source=v;}
    public String getOperator(){return operator;} public void setOperator(String v){operator=v;}
    public String getMerchantNo(){return merchantNo;} public void setMerchantNo(String v){merchantNo=v;}
    public String getOutTradeNo(){return outTradeNo;} public void setOutTradeNo(String v){outTradeNo=v;}
    public String getChannelTradeNo(){return channelTradeNo;} public void setChannelTradeNo(String v){channelTradeNo=v;}
    public String getCurrency(){return currency;} public void setCurrency(String v){currency=v;}
    public String getReason(){return reason;} public void setReason(String v){reason=v;}
    public String getStatus(){return status;} public void setStatus(String v){status=v;}
    public String getChannelStatus(){return channelStatus;} public void setChannelStatus(String v){channelStatus=v;}
    public String getChannelRefundNo(){return channelRefundNo;} public void setChannelRefundNo(String v){channelRefundNo=v;}
    public String getLastErrorCode(){return lastErrorCode;} public void setLastErrorCode(String v){lastErrorCode=v;}
    public String getLeaseToken(){return leaseToken;} public void setLeaseToken(String v){leaseToken=v;}
    public BigDecimal getAmount(){return amount;} public void setAmount(BigDecimal v){amount=v;}
    public BigDecimal getPaidAmount(){return paidAmount;} public void setPaidAmount(BigDecimal v){paidAmount=v;}
    public Integer getReviewRequired(){return reviewRequired;} public void setReviewRequired(Integer v){reviewRequired=v;}
    public Long getRevision(){return revision;} public void setRevision(Long v){revision=v;}
    public Long getDispatchCount(){return dispatchCount;} public void setDispatchCount(Long v){dispatchCount=v;}
    public LocalDateTime getLeaseUntil(){return leaseUntil;} public void setLeaseUntil(LocalDateTime v){leaseUntil=v;}
    public LocalDateTime getNextAttemptAt(){return nextAttemptAt;} public void setNextAttemptAt(LocalDateTime v){nextAttemptAt=v;}
    public LocalDateTime getFinalizedAt(){return finalizedAt;} public void setFinalizedAt(LocalDateTime v){finalizedAt=v;}
    public LocalDateTime getRefundedAt(){return refundedAt;} public void setRefundedAt(LocalDateTime v){refundedAt=v;}
    public LocalDateTime getCreateTime(){return createTime;} public void setCreateTime(LocalDateTime v){createTime=v;}
    public LocalDateTime getUpdateTime(){return updateTime;} public void setUpdateTime(LocalDateTime v){updateTime=v;}
}
