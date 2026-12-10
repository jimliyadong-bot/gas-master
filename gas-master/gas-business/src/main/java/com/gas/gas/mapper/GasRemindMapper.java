package com.gas.gas.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.gas.gas.domain.GasRemind;

/**
 * 提醒记录 数据层
 *
 * @author gas
 */
public interface GasRemindMapper
{
    public List<GasRemind> selectRemindList(GasRemind remind);

    /** 已发送/待发送的同类提醒次数（防重复） */
    public int countByType(@Param("remindType") String remindType, @Param("batchId") Long batchId, @Param("poolId") Long poolId);

    public int insertRemind(GasRemind remind);

    /** 待发送列表（到点未发） */
    public List<GasRemind> selectPendingList();

    List<GasRemind> selectPendingPage(long after);

    record BatchBalance(Long batchId, String batchNo, Long stationId, Long buyerId, java.math.BigDecimal quantity,
            java.math.BigDecimal remaining, java.math.BigDecimal ratio, boolean emptyRecorded, boolean nearRecorded) {}
    List<BatchBalance> selectBatchBalances(@Param("stationId") Long stationId, @Param("gasType") String gasType,
            @Param("batchIds") List<Long> batchIds);

    record InvoiceCandidate(Long batchId, String batchNo, Long stationId, Long buyerId,
            java.util.Date emptyAt, java.math.BigDecimal remaining, Integer days, Integer maxCount, Integer nextSeq,
            java.math.BigDecimal quantity, java.math.BigDecimal ratio, boolean hasReceipts, boolean nearRecorded) {}
    List<InvoiceCandidate> selectInvoicePage(long after);

    public int updateStatus(@Param("remindId") Long remindId, @Param("status") String status);
}
