package com.ruoyi.gas.mapper;

import java.math.BigDecimal;
import java.util.List;
import org.apache.ibatis.annotations.*;

/** V2 projections. Every mutator is used only with order/pool locks and the ACTIVE gate. */
public interface GasInventoryAccountingMapper
{
    record Pending(Long orderId, Long poolId, Integer accountingVersion, BigDecimal actualQty, BigDecimal pendingQty, Long totalLedgerId) {}
    record Reservation(Long orderId, Long poolId, BigDecimal reservedQty, BigDecimal endedQty, Long reserveLedgerId,
            Integer accountingVersion, String endKind, Long endLedgerId) {}
    record Source(Long ledgerId, Long poolId, Long orderId, Long receiptId, String bizType, BigDecimal qty) {}
    record Task(Long orderId, Long poolId, Long payTxnId, BigDecimal expectedQty, String taskStatus, Integer failureCount) {}
    record Payment(Long txnId, Long orderId, Long merchantId, BigDecimal amount) {}

    @Insert("insert into gas_inventory_reserve_task(order_id,pool_id,pay_txn_id,expected_qty,task_status,create_time,update_time) values(#{orderId},#{poolId},#{paymentId},#{qty},'PENDING',sysdate(6),sysdate(6))")
    int insertTask(@Param("orderId") Long orderId, @Param("poolId") Long poolId, @Param("paymentId") Long paymentId, @Param("qty") BigDecimal qty);

    @Select("select order_id,pool_id,pay_txn_id,expected_qty,task_status,failure_count from gas_inventory_reserve_task where order_id=#{orderId} for update")
    @ConstructorArgs({@Arg(column="order_id",javaType=Long.class),@Arg(column="pool_id",javaType=Long.class),@Arg(column="pay_txn_id",javaType=Long.class),
            @Arg(column="expected_qty",javaType=BigDecimal.class),@Arg(column="task_status",javaType=String.class),@Arg(column="failure_count",javaType=Integer.class)})
    Task lockTask(Long orderId);

    @Select("select txn_id,order_id,merchant_id,amount from gas_pay_txn where order_id=#{orderId} and status='SUCCESS' for update")
    @ConstructorArgs({@Arg(column="txn_id",javaType=Long.class),@Arg(column="order_id",javaType=Long.class),@Arg(column="merchant_id",javaType=Long.class),@Arg(column="amount",javaType=BigDecimal.class)})
    List<Payment> lockSuccessfulPayments(Long orderId);

    @Update("update gas_inventory_reserve_task set task_status=#{state},next_retry_at=null,last_error_code=null,last_attempt_at=sysdate(6),completed_at=case when #{state} in ('DONE','CANCELLED') then sysdate(6) else null end,update_time=sysdate(6) where order_id=#{orderId}")
    int taskState(@Param("orderId") Long orderId,@Param("state") String state);

    @Update("update gas_inventory_reserve_task set task_status=#{state},failure_count=failure_count+1,last_error_code=#{code},last_attempt_at=sysdate(6),completed_at=null,next_retry_at=case when #{state}='PENDING' then timestampadd(second,#{delay},sysdate(6)) else null end,update_time=sysdate(6) where order_id=#{orderId} and task_status='PENDING'")
    int failTask(@Param("orderId") Long orderId,@Param("state") String state,@Param("code") String code,@Param("delay") int delay);

    @Update("update gas_inventory_reserve_task set task_status='PAUSED',last_error_code='INCONSISTENT_FACT',last_attempt_at=sysdate(6),completed_at=null,next_retry_at=null,update_time=sysdate(6) where order_id=#{orderId}")
    int pauseCorruptTask(Long orderId);

    /** Caller holds the order and task locks; do not erase unrelated PAUSED provenance. */
    @Update("update gas_inventory_reserve_task set task_status='PAUSED',last_error_code='REFUND_HOLD',next_retry_at=null,completed_at=null,last_attempt_at=sysdate(6),update_time=sysdate(6) where order_id=#{orderId} and task_status='PENDING'")
    int pauseTaskForRefund(Long orderId);

    @Select("select last_error_code from gas_inventory_reserve_task where order_id=#{orderId} for update")
    String taskErrorCode(Long orderId);

    @Update("update gas_inventory_reserve_task set task_status='PENDING',last_error_code=null,next_retry_at=null,completed_at=null,update_time=sysdate(6) where order_id=#{orderId} and task_status='PAUSED' and last_error_code='REFUND_HOLD'")
    int resumeTaskAfterRefund(Long orderId);

    @Select("select order_id from gas_inventory_reserve_task where task_status='PENDING' and (next_retry_at is null or next_retry_at<=sysdate(6)) order by coalesce(next_retry_at,create_time),order_id limit #{limit}")
    List<Long> dueTasks(int limit);

    @Insert("insert into gas_inventory_reservation(order_id,pool_id,accounting_version,reserved_qty,ended_qty,reserve_ledger_id,reserved_at,create_time,update_time) values(#{orderId},#{poolId},2,#{qty},0,#{ledgerId},sysdate(6),sysdate(6),sysdate(6))")
    int insertReservation(@Param("orderId") Long orderId,@Param("poolId") Long poolId,@Param("qty") BigDecimal qty,@Param("ledgerId") Long ledgerId);

    @Select("select stage from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2' and target_version=2 for share")
    String lockStage();

    @Select("select order_id,pool_id,reserved_qty,ended_qty,reserve_ledger_id,accounting_version,end_kind,end_ledger_id from gas_inventory_reservation where order_id=#{orderId} for update")
    @ConstructorArgs({@Arg(column="order_id",javaType=Long.class), @Arg(column="pool_id",javaType=Long.class),
            @Arg(column="reserved_qty",javaType=BigDecimal.class), @Arg(column="ended_qty",javaType=BigDecimal.class),
            @Arg(column="reserve_ledger_id",javaType=Long.class), @Arg(column="accounting_version",javaType=Integer.class),
            @Arg(column="end_kind",javaType=String.class), @Arg(column="end_ledger_id",javaType=Long.class)})
    Reservation lockReservation(Long orderId);

    @Select("select ledger_id,pool_id,order_id,receipt_id,biz_type,qty from gas_inventory_ledger where ledger_id=#{ledgerId}")
    @ConstructorArgs({@Arg(column="ledger_id",javaType=Long.class), @Arg(column="pool_id",javaType=Long.class),
            @Arg(column="order_id",javaType=Long.class), @Arg(column="receipt_id",javaType=Long.class),
            @Arg(column="biz_type",javaType=String.class), @Arg(column="qty",javaType=BigDecimal.class)})
    Source source(Long ledgerId);

    @Select("select count(*) from gas_inventory_consumption where order_id=#{orderId} for update")
    int countConsumption(Long orderId);

    @Insert("insert into gas_inventory_consumption(order_id,pool_id,accounting_version,actual_qty,pending_qty,total_ledger_id,occurred_at,operator,create_time,update_time) "
            + "values(#{orderId},#{poolId},2,#{qty},#{qty},#{ledgerId},sysdate(6),#{operator},sysdate(6),sysdate(6))")
    int insertConsumption(@Param("orderId") Long orderId, @Param("poolId") Long poolId,
            @Param("qty") BigDecimal qty, @Param("ledgerId") Long ledgerId, @Param("operator") String operator);

    @Select("select order_id,pool_id,accounting_version,actual_qty,pending_qty,total_ledger_id from gas_inventory_consumption where pool_id=#{poolId} and pending_qty>0 order by occurred_at,order_id for update")
    @ConstructorArgs({@Arg(column="order_id",javaType=Long.class), @Arg(column="pool_id",javaType=Long.class), @Arg(column="accounting_version",javaType=Integer.class),
            @Arg(column="actual_qty",javaType=BigDecimal.class), @Arg(column="pending_qty",javaType=BigDecimal.class), @Arg(column="total_ledger_id",javaType=Long.class)})
    List<Pending> lockPending(Long poolId);

    @Select("select order_id,pool_id,accounting_version,actual_qty,pending_qty,total_ledger_id from gas_inventory_consumption where order_id=#{orderId}")
    @ConstructorArgs({@Arg(column="order_id",javaType=Long.class), @Arg(column="pool_id",javaType=Long.class), @Arg(column="accounting_version",javaType=Integer.class),
            @Arg(column="actual_qty",javaType=BigDecimal.class), @Arg(column="pending_qty",javaType=BigDecimal.class), @Arg(column="total_ledger_id",javaType=Long.class)})
    Pending consumption(Long orderId);

    @Select("select coalesce(sum(qty),0) from gas_inventory_allocation where order_id=#{orderId}")
    BigDecimal allocated(Long orderId);

    @Select("select coalesce(sum(qty),0) from gas_inventory_ledger where order_id=#{orderId} and pool_id=#{poolId} and biz_type=#{kind}")
    BigDecimal sumType(@Param("orderId") Long orderId,@Param("poolId") Long poolId,@Param("kind") String kind);

    @Select("select count(*) from gas_inventory_allocation a left join gas_purchase_receipt r on r.receipt_id=a.receipt_id left join gas_inventory_ledger s on s.ledger_id=a.source_ledger_id "
            + "where a.order_id=#{orderId} and (a.pool_id<>#{poolId} or r.receipt_id is null or r.station_id<>#{stationId} or r.gas_type<>#{gasType} or r.buyer_id<>#{buyerId} "
            + "or s.ledger_id is null or s.pool_id<>#{poolId} or s.qty<=0 "
            + "or (a.allocation_kind='INITIAL' and s.biz_type<>'CONSUME_TOTAL') or (a.allocation_kind='RECEIPT' and s.biz_type<>'IN') "
            + "or (a.allocation_kind='ADJUST' and s.biz_type<>'ADJUST') "
            + "or (a.allocation_kind='LEGACY' and (s.biz_type<>'CONSUME' or s.order_id<>a.order_id or s.receipt_id<>a.receipt_id or s.qty<>a.qty)))")
    int invalidAllocations(@Param("orderId") Long orderId,@Param("poolId") Long poolId,@Param("stationId") Long stationId,@Param("gasType") String gasType,@Param("buyerId") Long buyerId);

    @Update("update gas_inventory_consumption set pending_qty=pending_qty-#{qty},update_time=sysdate(6) where order_id=#{orderId} and pool_id=#{poolId} and pending_qty>=#{qty}")
    int decreasePending(@Param("orderId") Long orderId, @Param("poolId") Long poolId, @Param("qty") BigDecimal qty);

    @Insert("insert into gas_inventory_allocation(order_id,pool_id,receipt_id,qty,allocation_kind,source_ledger_id,allocated_at,operator,create_time) "
            + "values(#{orderId},#{poolId},#{receiptId},#{qty},#{kind},#{source},sysdate(6),#{operator},sysdate(6))")
    int insertAllocation(@Param("orderId") Long orderId, @Param("poolId") Long poolId, @Param("receiptId") Long receiptId,
            @Param("qty") BigDecimal qty, @Param("kind") String kind, @Param("source") Long source, @Param("operator") String operator);

    @Select("select coalesce(sum(qty),0) from gas_inventory_ledger where order_id=#{orderId} and pool_id=#{poolId} and biz_type='RELEASE'")
    BigDecimal released(@Param("orderId") Long orderId,@Param("poolId") Long poolId);

    @Update("update gas_inventory_reservation set ended_qty=reserved_qty,end_kind='RELEASE',end_ledger_id=#{ledgerId},ended_at=sysdate(6),update_time=sysdate(6) where order_id=#{orderId} and pool_id=#{poolId} and ended_qty=0")
    int releaseReservation(@Param("orderId") Long orderId,@Param("poolId") Long poolId,@Param("ledgerId") Long ledgerId);

    @Update("update gas_inventory_reservation set ended_qty=reserved_qty,end_kind='CONSUME',end_ledger_id=#{ledgerId},ended_at=sysdate(6),update_time=sysdate(6) "
            + "where order_id=#{orderId} and pool_id=#{poolId} and ended_qty=0")
    int endReservation(@Param("orderId") Long orderId, @Param("poolId") Long poolId, @Param("ledgerId") Long ledgerId);
}
