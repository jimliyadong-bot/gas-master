package com.gas.gas.identity;

import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.gas.gas.identity.H5Identity.*;

/** Parameterized, bounded identity queries. No legacy staff ID is interpreted as a member ID. */
@Repository
public class H5IdentityRepository {
    private final JdbcTemplate jdbc;
    public H5IdentityRepository(DataSource source){jdbc=new JdbcTemplate(source);}
    private static LocalDateTime time(ResultSet r,String column)throws SQLException {
        Timestamp t=r.getTimestamp(column);return t==null?null:t.toLocalDateTime();
    }
    private Member member(ResultSet r,int n)throws SQLException {
        return new Member(r.getLong("member_id"),r.getString("openid"),r.getString("nickname"),r.getString("phone"),
            time(r,"phone_bound_at"),r.getString("status"),r.getLong("auth_version"));
    }
    private static <T> T one(List<T> rows){return rows.isEmpty()?null:rows.get(0);}
    public boolean activeMigration(){
        return jdbc.query("select stage,target_version,activated_at from gas_h5_identity_migration where migration_key='H5_IDENTITY_V1' for share",
            (r,n)->"ACTIVE".equals(r.getString(1)) && r.getInt(2)==1 && r.getTimestamp(3)!=null).equals(List.of(true));
    }
    public Member member(long id,boolean lock){
        return one(jdbc.query("select member_id,openid,nickname,phone,phone_bound_at,status,auth_version from gas_member where member_id=?"+(lock?" for update":""),this::member,id));
    }
    public Member byOpenid(String openid){
        return one(jdbc.query("select member_id,openid,nickname,phone,phone_bound_at,status,auth_version from gas_member where openid=?",this::member,openid));
    }
    public void register(String openid){
        jdbc.update("insert into gas_member(openid,status,create_time,auth_version) values(?,'0',sysdate(),1)",openid);
    }
    public void bindPhone(long id,String phone,long version){
        require(jdbc.update("update gas_member set phone=?,phone_bound_at=sysdate(),auth_version=auth_version+1,update_time=sysdate() where member_id=? and auth_version=?",phone,id,version)==1,"身份已变化，请重新授权");
    }
    public Binding binding(long memberId,boolean lock){
        return one(jdbc.query("select binding_id,member_id,station_id,role_code,auth_version from gas_h5_identity_binding where active_member_id=?"+(lock?" for update":""),
            (r,n)->new Binding(r.getLong(1),r.getLong(2),r.getLong(3),r.getString(4),r.getLong(5)),memberId));
    }
    public Station station(long id,boolean lock){
        return one(jdbc.query("select station_id,station_name,status,del_flag from gas_station where station_id=?"+(lock?" for update":""),
            (r,n)->new Station(r.getLong(1),r.getString(2),"0".equals(r.getString(3)) && "0".equals(r.getString(4))),id));
    }
    public List<Map<String,String>> stations(Long scope){
        return jdbc.query("select station_id,station_name from gas_station where status='0' and del_flag='0'"+(scope==null?"":" and station_id=?")+" order by station_id limit 500",
            (r,n)->Map.of("stationId",r.getString(1),"stationName",r.getString(2)),scope==null?new Object[]{}:new Object[]{scope});
    }
    public long activeShifts(long memberId){
        // Legacy linked shifts also block change until U4 has reconciled them; they never grant authority.
        return jdbc.queryForObject("select count(*) from gas_shift s where active_flag=1 and (h5_member_id=? or exists(select 1 from gas_h5_legacy_staff_map m where m.member_id=? and m.mapping_status='VERIFIED' and m.legacy_user_id=s.user_id))",Long.class,memberId,memberId);
    }
    public long openConsumerOrders(long memberId){
        return jdbc.queryForObject("select count(*) from gas_order where member_id=? and status in ('WAIT_CONFIRM','WAIT_PAY','PAID','DRILL_READY','REFUNDING')",Long.class,memberId);
    }
    public void revoke(long bindingId,long adminId){
        require(jdbc.update("update gas_h5_identity_binding set binding_status='REVOKED',revoked_by=?,revoked_at=sysdate(6) where binding_id=? and binding_status='ACTIVE'",adminId,bindingId)==1,"身份已变化，请刷新");
    }
    public void bind(long memberId,long stationId,String role,long version,long adminId){
        jdbc.update("insert into gas_h5_identity_binding(member_id,station_id,role_code,binding_status,auth_version,bound_by,bound_at) values(?,?,?,'ACTIVE',?,?,sysdate(6))",memberId,stationId,role,version,adminId);
    }
    public void version(Member member,String status,long version){
        require(jdbc.update("update gas_member set status=?,auth_version=?,update_time=sysdate() where member_id=? and auth_version=?",status,version,member.id(),member.version())==1,"身份版本已变化，请刷新");
        jdbc.update("update gas_h5_identity_binding set auth_version=? where active_member_id=?",version,member.id());
    }
    public void invalidate(long memberId){
        // The member lock serializes issuance/consumption and identity changes. Old codes never revive after re-enable/unbind.
        jdbc.update("update gas_dynamic_token set used_at=sysdate() where token_type='MEMBER' and ref_id=? and used_at is null",memberId);
        jdbc.update("update gas_redeem_verification set verification_status='INVALIDATED' where verification_status='ACTIVE' and (h5_member_id=? or exists(select 1 from gas_h5_legacy_staff_map m where m.member_id=? and m.mapping_status='VERIFIED' and m.legacy_user_id=gas_redeem_verification.staff_id))",memberId,memberId);
    }
    public SavedRequest request(long adminId,String requestId){
        return one(jdbc.query("select member_id,payload_hash,version_after,action from gas_h5_identity_audit where admin_user_id=? and request_id=?",
            (r,n)->new SavedRequest(r.getLong(1),r.getString(2),r.getLong(3),r.getString(4)),adminId,requestId));
    }
    public void audit(Command c,Authorization a,String hash,String before,String after,long version){
        jdbc.update("insert into gas_h5_identity_audit(member_id,admin_user_id,admin_name,action,request_id,payload_hash,before_state,after_state,version_before,version_after,reason,occurred_at) values(?,?,?,?,?,?,?,?,?,?,?,sysdate(6))",
            c.memberId(),a.adminId(),a.adminName(),c.action(),c.requestId(),hash,before,after,c.expectedVersion(),version,c.reason());
    }
    private static final String FROM=" from gas_member m left join gas_h5_identity_binding b on b.active_member_id=m.member_id left join gas_station st on st.station_id=b.station_id ";
    private static final String COLUMNS="m.member_id,m.nickname,case when m.phone regexp '^1[0-9]{10}$' then concat(left(m.phone,3),'****',right(m.phone,4)) else null end as masked_phone,(m.phone regexp '^1[0-9]{10}$' and m.phone_bound_at is not null) as verified,m.status,m.auth_version,b.binding_id,b.station_id,st.station_name,b.role_code,m.create_time";
    private Row mapRow(ResultSet r,int n)throws SQLException {
        return new Row(r.getString("member_id"),r.getString("nickname"),r.getString("masked_phone"),r.getBoolean("verified"),
            r.getString("status"),r.getString("auth_version"),r.getString("binding_id"),r.getString("station_id"),r.getString("station_name"),
            r.getString("role_code")==null?"MEMBER":r.getString("role_code"),r.getString("create_time"));
    }
    public Page list(Long scope,String phone,String role,String status,Long station,int page,int size){
        StringBuilder where=new StringBuilder(" where 1=1");List<Object> args=new ArrayList<>();
        if(scope!=null){where.append(" and b.station_id=?");args.add(scope);}
        if(phone!=null){where.append(" and m.phone=?");args.add(phone);}
        if(role!=null){where.append("MEMBER".equals(role)?" and b.binding_id is null":" and b.role_code=?");if(!"MEMBER".equals(role))args.add(role);}
        if(status!=null){where.append(" and m.status=?");args.add(status);}
        if(station!=null){where.append(" and b.station_id=?");args.add(station);}
        long count=jdbc.queryForObject("select count(*)"+FROM+where,Long.class,args.toArray());
        args.add(size);args.add((page-1)*size);
        return new Page(jdbc.query("select "+COLUMNS+FROM+where+" order by m.member_id desc limit ? offset ?",this::mapRow,args.toArray()),count);
    }
    public Row row(long id){return one(jdbc.query("select "+COLUMNS+FROM+" where m.member_id=?",this::mapRow,id));}
    public long orders(long id){return jdbc.queryForObject("select count(*) from gas_order where member_id=?",Long.class,id);}
    public long coupons(long id){return jdbc.queryForObject("select count(*) from gas_coupon where member_id=?",Long.class,id);}
    public List<Audit> audits(long id,int offset,int size){
        return jdbc.query("select audit_id,member_id,admin_name,action,before_state,after_state,reason,occurred_at from gas_h5_identity_audit where member_id=? order by audit_id desc limit ? offset ?",
            (r,n)->new Audit(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getString(6),r.getString(7),r.getString(8)),id,size,offset);
    }
}
