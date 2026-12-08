package com.ruoyi.gas.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.ruoyi.gas.identity.H5Identity.*;

@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class H5IdentityAdminService {
    private final H5IdentityRepository repo;
    private final H5IdentityAuthorizer auth;
    private final H5IdentityGate gate;
    private final ObjectMapper json=new ObjectMapper();
    public H5IdentityAdminService(H5IdentityRepository repo,H5IdentityAuthorizer auth,H5IdentityGate gate) {
        this.repo=repo;this.auth=auth;this.gate=gate;
    }
    public Authorization pageAccess(){return auth.require("list");}
    public Page list(Map<String,String> filters,int page,int size){
        Authorization a=auth.require("list");gate.active();
        require(page>=1 && page<=100000 && size>=1 && size<=100,"分页参数无效");
        String phone=optional(filters.get("phone")),role=optional(filters.get("role")),status=optional(filters.get("status"));
        require(phone==null || phone.matches("1[0-9]{10}"),"请填写完整11位手机号");
        require(role==null || Set.of("MEMBER","STAFF","STATION_ADMIN").contains(role),"岗位无效");
        require(status==null || Set.of("0","1").contains(status),"用户状态无效");
        Long station=id(optional(filters.get("stationId")));
        if(station!=null)a.check(station);
        return repo.list(a.stationId(),phone,role,status,station,page,size);
    }
    public Detail detail(long id){
        Authorization a=auth.require("list","query");gate.active();
        Member m=visible(id,a,true);visible(id,auth.require("list","query"),true);
        return new Detail(repo.row(m.id()),repo.activeShifts(id),repo.orders(id),repo.coupons(id),repo.openConsumerOrders(id));
    }
    public List<Audit> audits(long id,int page,int size){
        Authorization a=auth.require("list","query","audit");gate.active();visible(id,a,true);visible(id,auth.require("list","query","audit"),true);
        require(page>=1 && page<=100000 && size>=1 && size<=100,"分页参数无效");
        return repo.audits(id,(page-1)*size,size);
    }
    public List<Map<String,String>> stations(){
        Authorization a=auth.require("list","bind");gate.active();return repo.stations(a.stationId());
    }
    public Receipt change(Command c,long expectedAdminId){
        validate(c);
        String operation=switch(c.action()){case "BIND","REBIND"->"bind";case "UNBIND"->"unbind";default->"status";};
        Authorization initial=auth.require("list","query",operation);
        require(initial.adminId()==expectedAdminId,"后台登录身份已变化，请重新打开页面");gate.active();
        // All business writers in U3 must use this same member lock before binding/shift/order locks.
        Member m=repo.member(c.memberId(),true);require(m!=null,"用户不存在或无权访问");
        Authorization a=auth.require("list","query",operation);
        require(a.adminId()==initial.adminId(),"后台登录身份已变化");
        Binding binding=repo.binding(m.id(),true);
        String hash=hash(c);
        SavedRequest saved=repo.request(a.adminId(),c.requestId());
        if(saved!=null){
            require(saved.memberId()==c.memberId() && saved.payloadHash().equals(hash),"请求标识已用于其他操作，禁止重复使用");
            return new Receipt(Long.toString(saved.memberId()),Long.toString(saved.version()),saved.action(),true);
        }
        try {
        a.check(binding==null?null:binding.stationId());
        if(c.stationId()!=null)a.check(c.stationId());
        require(m.version()==c.expectedVersion(),"用户身份已变化，请刷新后重新确认");
        require(m.version()<Long.MAX_VALUE,"身份版本已达上限");
        boolean roleChange=Set.of("BIND","REBIND","UNBIND").contains(c.action());
        if(roleChange)require(repo.activeShifts(m.id())==0,"该用户仍有未结束班次，请先交班；紧急情况可停用账号");
        if(Set.of("BIND","REBIND").contains(c.action())){
            require(repo.openConsumerOrders(m.id())==0,"该用户仍有未结消费订单，请先完成、关闭或处理退款后再分配工作身份");
            require("0".equals(m.status()) && m.verifiedPhone(),"请先由用户登录H5并验证手机号，账号须为正常状态");
            require("BIND".equals(c.action())?binding==null:binding!=null,"工作身份已变化，请刷新");
            Station station=repo.station(c.stationId(),true);
            require(station!=null && station.active(),"目标站点不可用");
            require(binding==null || binding.stationId()!=c.stationId() || !binding.role().equals(c.role()),"岗位和站点未变化");
        }else if("UNBIND".equals(c.action())){
            require(binding!=null,"用户没有工作身份");
        }else {
            require("DISABLE".equals(c.action())?"0".equals(m.status()):"1".equals(m.status()),"账号状态已变化，请刷新");
        }
        long version=m.version()+1;
        String status="DISABLE".equals(c.action())?"1":"ENABLE".equals(c.action())?"0":m.status();
        String before=snapshot(m.status(),m.version(),binding);
        if(roleChange && binding!=null)repo.revoke(binding.id(),a.adminId());
        if(Set.of("BIND","REBIND").contains(c.action()))repo.bind(m.id(),c.stationId(),c.role(),version,a.adminId());
        repo.version(m,status,version);
        repo.invalidate(m.id());
        String after=snapshot(status,version,repo.binding(m.id(),false));
        repo.audit(c,a,hash,before,after,version);
        return new Receipt(Long.toString(m.id()),Long.toString(version),c.action(),false);
        } catch(ServiceException rejected) { throw new Rejected(rejected.getMessage()); }
    }
    private Member visible(long id,Authorization a,boolean lock){
        require(id>0,"用户编号无效");Member m=repo.member(id,lock);require(m!=null,"用户不存在或无权访问");
        Binding binding=repo.binding(id,lock);a.check(binding==null?null:binding.stationId());return m;
    }
    private static void validate(Command c){
        require(c!=null && c.memberId()>0 && c.expectedVersion()>0,"用户或版本无效");
        require(c.action()!=null && Set.of("BIND","REBIND","UNBIND","DISABLE","ENABLE").contains(c.action()),"操作无效");
        boolean bind=Set.of("BIND","REBIND").contains(c.action());
        require(bind ? c.stationId()!=null && c.stationId()>0 && Set.of("STAFF","STATION_ADMIN").contains(Objects.toString(c.role(),""))
            : c.stationId()==null && c.role()==null,"岗位或站点参数无效");
        require(c.reason()!=null && !c.reason().isBlank() && c.reason().length()<=255 && c.reason().chars().noneMatch(Character::isISOControl),"请填写1至255字单行操作原因");
        require(c.requestId()!=null && c.requestId().matches("[a-zA-Z0-9_-]{16,64}"),"请求标识无效");
    }
    private String snapshot(String status,long version,Binding b){
        Map<String,Object> state=new LinkedHashMap<>();state.put("status",status);state.put("version",Long.toString(version));
        state.put("bindingId",b==null?null:Long.toString(b.id()));state.put("stationId",b==null?null:Long.toString(b.stationId()));state.put("role",b==null?"MEMBER":b.role());
        try{return json.writeValueAsString(state);}catch(Exception e){throw new IllegalStateException("身份审计序列化失败");}
    }
    private String hash(Command command){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(command).getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException("身份请求摘要失败");}
    }
    private static String optional(String s){return s==null || s.isBlank()?null:s.trim();}
    private static Long id(String s){if(s==null)return null;try{long n=Long.parseLong(s);require(n>0,"站点编号无效");return n;}catch(NumberFormatException e){throw new com.ruoyi.common.exception.ServiceException("站点编号无效");}}
}
