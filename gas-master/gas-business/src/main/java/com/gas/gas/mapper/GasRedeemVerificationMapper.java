package com.gas.gas.mapper;

import org.apache.ibatis.annotations.*;
import java.math.BigDecimal;
import com.gas.gas.domain.GasRedeemVerification;

public interface GasRedeemVerificationMapper
{
    String COLUMNS="verification_id as verificationId,order_id as orderId,station_id as stationId,staff_id as staffId,h5_member_id as h5MemberId,h5_binding_id as h5BindingId,h5_auth_version as h5AuthVersion,shift_id as shiftId,token_id as tokenId,token_digest as tokenDigest,state_log_id as stateLogId,verification_status as verificationStatus,verified_at as verifiedAt,expires_at as expiresAt,actual_volume as actualVolume,completed_at as completedAt";
    @Select("select "+COLUMNS+" from gas_redeem_verification where verification_id=#{id}")
    GasRedeemVerification find(String id);
    @Select("select "+COLUMNS+" from gas_redeem_verification where verification_id=#{id} for update")
    GasRedeemVerification lock(String id);
    @Select("select "+COLUMNS+" from gas_redeem_verification where token_digest=#{digest}")
    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    GasRedeemVerification byDigest(String digest);
    @Select("select "+COLUMNS+" from gas_redeem_verification where order_id=#{orderId} and staff_id=#{staffId} and shift_id=#{shiftId} and verification_status in ('ACTIVE','COMPLETED','DRILL_DONE') order by verified_at desc,verification_id desc limit 1 for update")
    GasRedeemVerification latest(@Param("orderId") Long orderId,@Param("staffId") Long staffId,@Param("shiftId") Long shiftId);
    @Select("""
        select o.order_no as orderNo,o.gas_type as gasType,o.gun_no as gunNo,
               v.expires_at as expiresAt,v.verification_status as verificationStatus
        from gas_redeem_verification v join gas_order o on o.order_id=v.order_id
        join gas_shift s on s.shift_id=v.shift_id and s.active_flag=1
        where v.station_id=#{stationId} and o.station_id=#{stationId}
          and v.staff_id=#{staffId} and v.shift_id=#{shiftId}
          and ((v.verification_status='ACTIVE' and o.status in ('PAID','DRILL_READY') and v.expires_at>sysdate(6)
                and not exists(select 1 from gas_order_log l where l.order_id=v.order_id
                  and l.log_id>v.state_log_id and l.to_status in ('REFUNDING','REFUNDED','CLOSED','COMPLETED','DRILL_DONE')))
            or (v.verification_status=o.status and o.status in ('COMPLETED','DRILL_DONE')
                and o.redeem_staff_id=v.staff_id and o.completed_shift_id=v.shift_id
                and o.actual_volume=v.actual_volume))
        order by case when v.verification_status='ACTIVE' then 0 else 1 end,
                 v.verified_at desc,v.verification_id desc limit #{offset},51
        """)
    @Results(@Result(column="expiresAt",property="expiresAt",javaType=java.util.Date.class,jdbcType=org.apache.ibatis.type.JdbcType.TIMESTAMP))
    java.util.List<java.util.Map<String,Object>> openForShift(@Param("stationId") Long stationId,@Param("staffId") Long staffId,@Param("shiftId") Long shiftId,@Param("offset") int offset);
    @Select("select "+COLUMNS+" from gas_redeem_verification where order_id=#{orderId} and h5_member_id=#{memberId} and h5_binding_id=#{bindingId} and h5_auth_version=#{version} and shift_id=#{shiftId} and verification_status in ('ACTIVE','COMPLETED','DRILL_DONE') order by verified_at desc,verification_id desc limit 1 for update")
    GasRedeemVerification latestH5(@Param("orderId") Long orderId,@Param("memberId") Long memberId,@Param("shiftId") Long shiftId,@Param("bindingId") Long bindingId,@Param("version") Long version);
    @Select("""
        select o.order_no as orderNo,o.gas_type as gasType,o.gun_no as gunNo,
               v.expires_at as expiresAt,v.verification_status as verificationStatus
        from gas_redeem_verification v join gas_order o on o.order_id=v.order_id
        join gas_shift s on s.shift_id=v.shift_id and s.active_flag=1
        where v.station_id=#{stationId} and o.station_id=#{stationId}
          and v.h5_member_id=#{memberId} and v.h5_binding_id=#{bindingId} and v.h5_auth_version=#{version} and v.shift_id=#{shiftId}
          and ((v.verification_status='ACTIVE' and o.status in ('PAID','DRILL_READY') and v.expires_at>sysdate(6)
                and not exists(select 1 from gas_order_log l where l.order_id=v.order_id
                  and l.log_id>v.state_log_id and l.to_status in ('REFUNDING','REFUNDED','CLOSED','COMPLETED','DRILL_DONE')))
            or (v.verification_status=o.status and o.status in ('COMPLETED','DRILL_DONE')
                and o.redeem_h5_member_id=v.h5_member_id and o.completed_shift_id=v.shift_id
                and o.actual_volume=v.actual_volume))
        order by case when v.verification_status='ACTIVE' then 0 else 1 end,
                 v.verified_at desc,v.verification_id desc limit #{offset},51
        """)
    @Results(@Result(column="expiresAt",property="expiresAt",javaType=java.util.Date.class,jdbcType=org.apache.ibatis.type.JdbcType.TIMESTAMP))
    java.util.List<java.util.Map<String,Object>> openForH5Shift(@Param("stationId") Long stationId,@Param("memberId") Long memberId,@Param("shiftId") Long shiftId,@Param("offset") int offset,@Param("bindingId") Long bindingId,@Param("version") Long version);
    @Select("select coalesce(max(log_id),0) from gas_order_log where order_id=#{orderId}")
    Long logWatermark(Long orderId);
    @Select("select count(*) from gas_order_log where order_id=#{orderId} and log_id>#{watermark} and to_status in ('REFUNDING','REFUNDED','CLOSED','COMPLETED','DRILL_DONE')")
    int invalidatingTransitions(@Param("orderId") Long orderId,@Param("watermark") Long watermark);
    @Insert("insert into gas_redeem_verification(verification_id,order_id,station_id,staff_id,h5_member_id,h5_binding_id,h5_auth_version,shift_id,token_id,token_digest,state_log_id,verification_status,verified_at,expires_at) values(#{verificationId},#{orderId},#{stationId},#{staffId},#{h5MemberId},#{h5BindingId},#{h5AuthVersion},#{shiftId},#{tokenId},#{tokenDigest},#{stateLogId},'ACTIVE',#{verifiedAt},#{expiresAt})")
    int insert(GasRedeemVerification row);
    @Update("update gas_redeem_verification set verification_status='INVALIDATED' where order_id=#{orderId} and verification_status='ACTIVE'")
    int invalidateOrder(Long orderId);
    @Update("update gas_redeem_verification set verification_status='INVALIDATED' where shift_id=#{shiftId} and verification_status='ACTIVE'")
    int invalidateShift(Long shiftId);
    @Update("update gas_redeem_verification set verification_status='COMPLETED',actual_volume=#{qty},completed_at=sysdate(6) where verification_id=#{id} and verification_status='ACTIVE' and expires_at>sysdate(6)")
    int complete(@Param("id") String id,@Param("qty") BigDecimal qty);
    @Update("update gas_redeem_verification set verification_status='DRILL_DONE', actual_volume=0, completed_at=sysdate(6) "
            + "where binary database()=binary 'gas_rehearsal' and verification_id=#{id} and verification_status='ACTIVE' and expires_at>sysdate(6)")
    int completeRehearsal(@Param("id") String id);
}
