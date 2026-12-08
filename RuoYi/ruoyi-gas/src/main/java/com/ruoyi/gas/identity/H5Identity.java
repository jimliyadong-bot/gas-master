package com.ruoyi.gas.identity;

import java.time.LocalDateTime;
import java.util.List;
import com.ruoyi.common.exception.ServiceException;

/** Separate H5 and backend subjects. Internal records are never serialized as admin list rows. */
public final class H5Identity {
    private H5Identity() {}
    public static final String PREFIX="gas:h5User:";
    public static void require(boolean ok,String message) { if(!ok)throw new ServiceException(message); }
    /** Only after the member lock and absence of a committed matching request have been checked. */
    public static class Rejected extends RuntimeException { public Rejected(String message){super(message);} }
    public record Member(long id,String openid,String nickname,String phone,LocalDateTime phoneBoundAt,String status,long version) {
        public boolean verifiedPhone(){return phone!=null && phone.matches("1[0-9]{10}") && phoneBoundAt!=null;}
    }
    public record Binding(long id,long memberId,long stationId,String role,long version) {}
    public record Station(long id,String name,boolean active) {}
    public record Principal(long memberId,long version,Long bindingId,Long stationId,String role,boolean phoneBound,String nickname) {}
    public record Command(long memberId,long expectedVersion,String action,Long stationId,String role,String reason,String requestId) {}
    public record Receipt(String memberId,String version,String action,boolean replayed) {}
    public record Row(String memberId,String nickname,String phone,boolean phoneVerified,String status,String version,
                      String bindingId,String stationId,String stationName,String role,String registeredAt) {}
    public record Page(List<Row> rows,long total) {}
    public record Detail(Row user,long activeShifts,long orderCount,long couponCount,long openConsumerOrders) {}
    public record Audit(String auditId,String memberId,String adminName,String action,String beforeState,String afterState,String reason,String occurredAt) {}
    public record SavedRequest(long memberId,String payloadHash,long version,String action) {}
    public record Authorization(long adminId,String adminName,Long stationId) {
        public void check(Long target) {
            require(stationId==null || stationId.equals(target),"用户不存在或无权管理该站点");
        }
    }
}
