package com.ruoyi.gas.domain;

import java.math.BigDecimal;
import java.util.Date;
import com.ruoyi.common.annotation.Excel;
import org.springframework.format.annotation.DateTimeFormat;

/** Read-only order-level accounting projection; never recomputes a historical consumption fact. */
public class GasConsumptionTrace
{
    @Excel(name="订单ID") private Long orderId;
    @Excel(name="订单号") private String orderNo;
    private Long stationId;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Long scopeStationId;
    @Excel(name="站点") private String stationName;
    @Excel(name="气种") private String gasType;
    @Excel(name="单位") private String unit;
    @Excel(name="消费记账版本", readConverterExp="1=历史映射,2=完整消耗") private Integer accountingVersion;
    @Excel(name="完整实际消耗") private BigDecimal actualQty;
    @Excel(name="已分摊") private BigDecimal allocatedQty;
    @Excel(name="待分摊") private BigDecimal pendingQty;
    @Excel(name="原发生时间",dateFormat="yyyy-MM-dd HH:mm:ss",width=24) private Date occurredAt;
    @Excel(name="完整消耗流水ID") private Long totalLedgerId;
    private Boolean pendingOnly;
    @DateTimeFormat(pattern="yyyy-MM-dd") private Date beginDate;
    @DateTimeFormat(pattern="yyyy-MM-dd") private Date endDate;
    public Long getOrderId(){return orderId;} public void setOrderId(Long v){orderId=v;}
    public String getOrderNo(){return orderNo;} public void setOrderNo(String v){orderNo=v;}
    public Long getStationId(){return stationId;} public void setStationId(Long v){stationId=v;}
    public Long getScopeStationId(){return scopeStationId;} public void setScopeStationId(Long v){scopeStationId=v;}
    public String getStationName(){return stationName;} public void setStationName(String v){stationName=v;}
    public String getGasType(){return gasType;} public void setGasType(String v){gasType=v;}
    public String getUnit(){return unit;} public void setUnit(String v){unit=v;}
    public Integer getAccountingVersion(){return accountingVersion;} public void setAccountingVersion(Integer v){accountingVersion=v;}
    public BigDecimal getActualQty(){return actualQty;} public void setActualQty(BigDecimal v){actualQty=v;}
    public BigDecimal getAllocatedQty(){return allocatedQty;} public void setAllocatedQty(BigDecimal v){allocatedQty=v;}
    public BigDecimal getPendingQty(){return pendingQty;} public void setPendingQty(BigDecimal v){pendingQty=v;}
    public Date getOccurredAt(){return occurredAt;} public void setOccurredAt(Date v){occurredAt=v;}
    public Long getTotalLedgerId(){return totalLedgerId;} public void setTotalLedgerId(Long v){totalLedgerId=v;}
    public Boolean getPendingOnly(){return pendingOnly;} public void setPendingOnly(Boolean v){pendingOnly=v;}
    public Date getBeginDate(){return beginDate;} public void setBeginDate(Date v){beginDate=v;}
    public Date getEndDate(){return endDate;} public void setEndDate(Date v){endDate=v;}
}
