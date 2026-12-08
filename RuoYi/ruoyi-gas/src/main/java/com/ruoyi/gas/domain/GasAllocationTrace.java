package com.ruoyi.gas.domain;

import java.math.BigDecimal;
import java.util.Date;
import com.ruoyi.common.annotation.Excel;

/** Each row is one immutable attribution event, not a second consumption. */
public class GasAllocationTrace
{
    @Excel(name="分摊ID") private Long allocationId;
    @Excel(name="订单ID") private Long orderId;
    @Excel(name="到货ID") private Long receiptId;
    @Excel(name="采购批次") private String batchNo;
    @Excel(name="分摊量") private BigDecimal qty;
    @Excel(name="单位") private String unit;
    @Excel(name="分摊类型",readConverterExp="INITIAL=核销分摊,RECEIPT=补货后补,ADJUST=正调整后补,LEGACY=历史映射") private String allocationKind;
    @Excel(name="来源流水ID") private Long sourceLedgerId;
    @Excel(name="原发生时间",dateFormat="yyyy-MM-dd HH:mm:ss",width=24) private Date occurredAt;
    @Excel(name="分摊发生时间",dateFormat="yyyy-MM-dd HH:mm:ss",width=24) private Date allocatedAt;
    @Excel(name="操作人") private String operator;
    public Long getAllocationId(){return allocationId;} public void setAllocationId(Long v){allocationId=v;}
    public Long getOrderId(){return orderId;} public void setOrderId(Long v){orderId=v;}
    public Long getReceiptId(){return receiptId;} public void setReceiptId(Long v){receiptId=v;}
    public String getBatchNo(){return batchNo;} public void setBatchNo(String v){batchNo=v;}
    public BigDecimal getQty(){return qty;} public void setQty(BigDecimal v){qty=v;}
    public String getUnit(){return unit;} public void setUnit(String v){unit=v;}
    public String getAllocationKind(){return allocationKind;} public void setAllocationKind(String v){allocationKind=v;}
    public Long getSourceLedgerId(){return sourceLedgerId;} public void setSourceLedgerId(Long v){sourceLedgerId=v;}
    public Date getOccurredAt(){return occurredAt;} public void setOccurredAt(Date v){occurredAt=v;}
    public Date getAllocatedAt(){return allocatedAt;} public void setAllocatedAt(Date v){allocatedAt=v;}
    public String getOperator(){return operator;} public void setOperator(String v){operator=v;}
}
