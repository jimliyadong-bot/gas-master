package com.ruoyi.gas.domain;

import java.math.BigDecimal;
import java.util.Date;

/** Server-side authorization, always bound to the original employee and shift. */
public class GasRedeemVerification
{
    private String verificationId, tokenDigest, verificationStatus;
    private Long orderId, stationId, staffId, shiftId, tokenId, stateLogId;
    private Date verifiedAt, expiresAt, completedAt;
    private BigDecimal actualVolume;
    public String getVerificationId(){return verificationId;} public void setVerificationId(String v){verificationId=v;}
    public String getTokenDigest(){return tokenDigest;} public void setTokenDigest(String v){tokenDigest=v;}
    public String getVerificationStatus(){return verificationStatus;} public void setVerificationStatus(String v){verificationStatus=v;}
    public Long getOrderId(){return orderId;} public void setOrderId(Long v){orderId=v;}
    public Long getStationId(){return stationId;} public void setStationId(Long v){stationId=v;}
    public Long getStaffId(){return staffId;} public void setStaffId(Long v){staffId=v;}
    public Long getShiftId(){return shiftId;} public void setShiftId(Long v){shiftId=v;}
    public Long getTokenId(){return tokenId;} public void setTokenId(Long v){tokenId=v;}
    public Long getStateLogId(){return stateLogId;} public void setStateLogId(Long v){stateLogId=v;}
    public Date getVerifiedAt(){return verifiedAt;} public void setVerifiedAt(Date v){verifiedAt=v;}
    public Date getExpiresAt(){return expiresAt;} public void setExpiresAt(Date v){expiresAt=v;}
    public Date getCompletedAt(){return completedAt;} public void setCompletedAt(Date v){completedAt=v;}
    public BigDecimal getActualVolume(){return actualVolume;} public void setActualVolume(BigDecimal v){actualVolume=v;}

    // H5 V1 actor namespace; legacy staff IDs are never reused.
    private Long h5MemberId;
    public Long getH5MemberId() { return h5MemberId; }
    public void setH5MemberId(Long value) { h5MemberId=value; }
    private Long h5BindingId;
    public Long getH5BindingId() { return h5BindingId; }
    public void setH5BindingId(Long value) { h5BindingId=value; }
    private Long h5AuthVersion;
    public Long getH5AuthVersion() { return h5AuthVersion; }
    public void setH5AuthVersion(Long value) { h5AuthVersion=value; }
}
