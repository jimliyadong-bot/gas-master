package com.ruoyi.gas.mapper;

import java.util.List;
import org.apache.ibatis.annotations.*;
import com.ruoyi.gas.domain.GasRefund;

/** M4 candidate persistence API; no scheduler/controller invokes it yet.
 * Every write/locking read requires an outer transaction holding the ORDER lock first.
 * Read-only scans are hints, never authorization or a claim. Channel I/O is outside that transaction.
 */
public interface GasRefundMapper {
    String COLUMNS="refund_id as refundId,refund_no as refundNo,order_id as orderId,txn_id as txnId,"
        +"request_key as requestKey,source,actor_id as actorId,member_id as memberId,buyer_id as buyerId,station_id as stationId,"
        +"merchant_id as merchantId,merchant_no as merchantNo,out_trade_no as outTradeNo,channel_trade_no as channelTradeNo,"
        +"amount,paid_amount as paidAmount,currency,reason,operator,status,channel_status as channelStatus,"
        +"channel_refund_no as channelRefundNo,review_required as reviewRequired,last_error_code as lastErrorCode,"
        +"lease_token as leaseToken,lease_until as leaseUntil,next_attempt_at as nextAttemptAt,dispatch_count as dispatchCount,"
        +"revision,finalized_at as finalizedAt,refunded_at as refundedAt,create_time as createTime,update_time as updateTime";

    @Select("select "+COLUMNS+" from gas_refund where refund_id=#{id}")
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    GasRefund find(long id);

    @Select("select "+COLUMNS+" from gas_refund where refund_id=#{id} for update")
    GasRefund lock(long id);

    @Select("select "+COLUMNS+" from gas_refund where source=#{source} and actor_id=#{actorId} and request_key=#{key} for update")
    GasRefund lockRequest(@Param("source") String source,@Param("actorId") long actorId,@Param("key") String key);

    @Select("select "+COLUMNS+" from gas_refund where order_id=#{orderId} order by refund_id for update")
    List<GasRefund> lockOrderHistory(long orderId);

    @Select("select "+COLUMNS+" from gas_refund where order_id=#{orderId} order by refund_id desc limit 1")
    GasRefund latestForOrder(long orderId);

    @Select("select "+COLUMNS+" from gas_refund where source=#{source} and actor_id=#{actorId} and request_key=#{key}")
    GasRefund findRequest(@Param("source") String source,@Param("actorId") long actorId,@Param("key") String key);

    @Select("select count(*) from gas_refund where order_id=#{orderId} and (status in ('PROCESSING','SUCCESS') or review_required=1)")
    int blockingForOrder(long orderId);

    /** Caller validates GasRefund.validateNewIntent and payment/order ownership before insert. */
    @Insert("""
        insert into gas_refund(refund_no,order_id,txn_id,request_key,source,actor_id,member_id,buyer_id,station_id,
          merchant_id,merchant_no,out_trade_no,channel_trade_no,amount,paid_amount,currency,reason,operator,
          status,channel_status,review_required,revision,dispatch_count,next_attempt_at,create_time)
        values(#{refundNo},#{orderId},#{txnId},#{requestKey},#{source},#{actorId},#{memberId},#{buyerId},#{stationId},
          #{merchantId},#{merchantNo},#{outTradeNo},#{channelTradeNo},#{amount},#{paidAmount},#{currency},#{reason},#{operator},
          'PROCESSING','UNKNOWN',0,0,0,sysdate(6),sysdate(6))
        """)
    @Options(useGeneratedKeys=true,keyProperty="refundId")
    int insertIntent(GasRefund row);

    @Select("""
        select refund_id from gas_refund where status='PROCESSING' and review_required=0
          and next_attempt_at<=sysdate(6) and (lease_until is null or lease_until<=sysdate(6))
        order by next_attempt_at,refund_id limit 100
        """)
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    List<Long> dueIds();

    /** Bounded 60s dispatch lease. Lease expiry NEVER authorizes a new refund number. */
    @Update("""
        update gas_refund set lease_token=#{token},lease_until=date_add(sysdate(6),interval 60 second),
          dispatch_count=dispatch_count+1,revision=revision+1,update_time=sysdate(6)
        where refund_id=#{id} and revision=#{revision} and status='PROCESSING' and review_required=0
          and next_attempt_at<=sysdate(6) and (lease_until is null or lease_until<=sysdate(6))
        """)
    int claim(@Param("id") long id,@Param("revision") long revision,@Param("token") String token);

    /** Result must already be authenticated, identity matched and reconciled against the locked snapshot.
     * Lease is deliberately not a condition: stale workers may bring valid terminal evidence.
     * Settled rows can learn a missing receipt, but existing channel finals cannot change and local status is untouched.
     */
    @Update("""
        update gas_refund set channel_status=#{channelStatus},channel_refund_no=coalesce(channel_refund_no,#{receipt}),
          revision=revision+1,update_time=sysdate(6)
        where refund_id=#{id} and revision=#{revision} and status in ('PROCESSING','SUCCESS','FAILED') and review_required=0
          and (channel_status not in ('SUCCESS','FAILED_FINAL') or channel_status=#{channelStatus})
          and not (channel_status='PROCESSING' and #{channelStatus}='UNKNOWN')
          and (channel_refund_no is null or #{receipt} is null or channel_refund_no=#{receipt})
        """)
    int recordObservation(@Param("id") long id,@Param("revision") long revision,
            @Param("channelStatus") String channelStatus,@Param("receipt") String receipt);

    @Select("select count(*) from gas_refund where refund_id=#{id} and lease_token=#{token} and lease_until>sysdate(6) and status='PROCESSING' and review_required=0")
    int liveLease(@Param("id") long id,@Param("token") String token);

    /** An old worker cannot release a newer worker's lease. Error code must be a fixed sanitized category. */
    @Update("""
        update gas_refund set lease_token=null,lease_until=null,next_attempt_at=date_add(sysdate(6),interval 30 second),
          last_error_code=#{errorCode},revision=revision+1,update_time=sysdate(6)
        where refund_id=#{id} and lease_token=#{token} and status='PROCESSING' and review_required=0
        """)
    int releaseLease(@Param("id") long id,@Param("token") String token,@Param("errorCode") String errorCode);

    /** Must be in the SAME transaction as order REFUNDED, reservation release/task cancel and coupon release. */
    @Update("""
        update gas_refund set status='SUCCESS',refunded_at=sysdate(6),finalized_at=sysdate(6),
          lease_token=null,lease_until=null,last_error_code=null,revision=revision+1,update_time=sysdate(6)
        where refund_id=#{id} and revision=#{revision} and status='PROCESSING' and channel_status='SUCCESS' and review_required=0
        """)
    int finalizeSuccess(@Param("id") long id,@Param("revision") long revision);

    /** SAME transaction as order PAID/log/context invalidation and necessary reservation-task resumption. */
    @Update("""
        update gas_refund set status='FAILED',finalized_at=sysdate(6),lease_token=null,lease_until=null,
          revision=revision+1,update_time=sysdate(6)
        where refund_id=#{id} and revision=#{revision} and status='PROCESSING' and channel_status='FAILED_FINAL' and review_required=0
        """)
    int finalizeFailure(@Param("id") long id,@Param("revision") long revision);

    /** Preserve original finals; hold ALL attempts on this order, including a newer attempt.
     * Caller also freezes PAID to REFUNDING with log/context invalidation; never rewinds COMPLETED.
     */
    @Update("""
        update gas_refund set review_required=1,last_error_code='EVIDENCE_CONFLICT',lease_token=null,lease_until=null,
          revision=revision+1,update_time=sysdate(6) where order_id=#{orderId} and review_required=0
        """)
    int holdOrder(long orderId);

    /** Append-only, no raw provider body/credentials. Returns zero if refund/order association is wrong. */
    @Insert("""
        insert into gas_refund_event(event_key,refund_id,order_id,event_type,observed_status,channel_refund_no,error_code)
        select #{key},refund_id,order_id,#{type},#{observedStatus},#{receipt},#{errorCode}
        from gas_refund where refund_id=#{id} and order_id=#{orderId}
        """)
    int appendEvent(@Param("key") String key,@Param("id") long id,@Param("orderId") long orderId,
            @Param("type") String type,@Param("observedStatus") String observedStatus,
            @Param("receipt") String receipt,@Param("errorCode") String errorCode);
}
