package com.gas.gas.domain;

import java.math.BigDecimal;
import java.util.Date;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.gas.common.annotation.Excel;

/** Explicit read/export projection: no commands, gateway credentials or authorization tokens. */
public class GasOrderReadRow {
    @JsonFormat(shape=JsonFormat.Shape.STRING) public Long orderId;
    @Excel(name="订单号") public String orderNo;
    @Excel(name="订单状态",readConverterExp="WAIT_CONFIRM=待司机确认,WAIT_PAY=待付款,DRILL_READY=演练待核销,DRILL_DONE=演练已完成,PAID=已付款待核销,COMPLETED=已核销完成,CLOSED=已关闭,REFUNDING=退款处理中,REFUNDED=已退款") public String status;
    @Excel(name="来源",readConverterExp="SELF=自主下单,PROXY=员工代下单") public String source;
    @JsonFormat(shape=JsonFormat.Shape.STRING) public Long buyerId;
    @Excel(name="采购商") public String buyerName;
    @JsonFormat(shape=JsonFormat.Shape.STRING) public Long stationId;
    @Excel(name="站点") public String stationName;
    @Excel(name="枪号") public Integer gunNo;
    @Excel(name="会员手机号(脱敏)") public String memberPhone;
    @Excel(name="气种") public String gasType;
    @Excel(name="单位") public String unit;
    @Excel(name="枪价快照") public BigDecimal unitPrice;
    @Excel(name="原价金额") public BigDecimal orderAmount;
    @Excel(name="优惠金额") public BigDecimal discountAmount;
    @Excel(name="应付/原实付(非到账)") public BigDecimal payAmount;
    @Excel(name="累计已退金额") public BigDecimal refundedAmount;
    @Excel(name="预计气量(仅供参考)") public BigDecimal estVolume;
    @Excel(name="加气员确认量") public BigDecimal actualVolume;
    @Excel(name="当前预占量") public BigDecimal reservedQty;
    @Excel(name="实际消耗记账量") public BigDecimal consumedQty;
    @Excel(name="已分摊量") public BigDecimal allocatedQty;
    @Excel(name="待分摊量") public BigDecimal pendingQty;
    @Excel(name="记账版本") public Integer accountingVersion;
    @JsonFormat(shape=JsonFormat.Shape.STRING) public Long completedShiftId;
    @Excel(name="核销员工") public String redeemStaffName;
    @Excel(name="创建时间",dateFormat="yyyy-MM-dd HH:mm:ss",width=24) @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") public Date createTime;
    @Excel(name="支付时间",dateFormat="yyyy-MM-dd HH:mm:ss",width=24) @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") public Date paidAt;
    @Excel(name="完成时间",dateFormat="yyyy-MM-dd HH:mm:ss",width=24) @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") public Date completedAt;
    @JsonFormat(pattern="yyyy-MM-dd HH:mm:ss") public Date closedAt;
    public String closeReason;
}
