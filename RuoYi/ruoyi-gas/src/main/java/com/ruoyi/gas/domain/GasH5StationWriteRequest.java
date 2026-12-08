package com.ruoyi.gas.domain;

/** 站管请求幂等记录，与业务写入同事务提交；失败不留半完成记录。 */
public class GasH5StationWriteRequest
{
    private Long stationId;
    private Long memberId;
    private String operation;
    private String requestId;
    private String payloadHash;
    private Long resultId;

    public Long getStationId() { return stationId; }
    public void setStationId(Long stationId) { this.stationId = stationId; }
    public Long getMemberId() { return memberId; }
    public void setMemberId(Long memberId) { this.memberId = memberId; }
    public String getOperation() { return operation; }
    public void setOperation(String operation) { this.operation = operation; }
    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public String getPayloadHash() { return payloadHash; }
    public void setPayloadHash(String payloadHash) { this.payloadHash = payloadHash; }
    public Long getResultId() { return resultId; }
    public void setResultId(Long resultId) { this.resultId = resultId; }
    private Long bindingId;
    private Long authVersion;
    public Long getBindingId(){return bindingId;}
    public void setBindingId(Long v){bindingId=v;}
    public Long getAuthVersion(){return authVersion;}
    public void setAuthVersion(Long v){authVersion=v;}
}
