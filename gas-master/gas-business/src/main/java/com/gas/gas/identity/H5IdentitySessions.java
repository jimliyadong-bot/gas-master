package com.gas.gas.identity;

import org.springframework.stereotype.Service;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.gas.gas.service.IWxApiService;
import static com.gas.gas.identity.H5Identity.*;

/** Unified H5 entry and current authorization. Gate remains closed until U5 coordinated activation. */
@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class H5IdentitySessions {
    private final H5IdentityRepository repo;private final H5IdentityGate gate;private final IWxApiService wx;
    private final org.springframework.transaction.support.TransactionTemplate loginTransaction;

    public H5IdentitySessions(H5IdentityRepository repo, H5IdentityGate gate, IWxApiService wx,
                              org.springframework.transaction.PlatformTransactionManager manager) {
        this.repo = repo;
        this.gate = gate;
        this.wx = wx;
        loginTransaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        loginTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    @Transactional(propagation=Propagation.NEVER)
    public Principal loginByCode(String code){
        gate.active();String openid=wx.getOpenidByCode(code);
        require(openid!=null && !openid.isBlank() && openid.length()<=64,"微信身份无效");
        return loginTransaction.execute(status -> loginVerified(openid));
    }

    private Principal loginVerified(String openid) {
        gate.active();
        Member member=repo.byOpenid(openid);
        if(member==null){
            try{repo.register(openid);}catch(DuplicateKeyException concurrent){/* Unique openid; current read below. */}
            member=repo.byOpenid(openid);
        }
        require(member!=null,"登录失败，请重新授权");
        return current(member.id(),member.version(),true);
    }
    public Principal refresh(long memberId,long version){gate.active();return current(memberId,version,true);}
    /** SMS proof is consumed by the controller before this transaction; no self-service phone transfer. */
    public Principal bindPhone(com.gas.gas.h5.H5User user,String phone){
        gate.active();require(user!=null && user.isIdentityV1(),"请重新授权");
        current(user.getMemberId(),user.getAuthVersion(),true);
        require(phone!=null && phone.matches("1[3-9][0-9]{9}"),"手机号格式无效");
        Member m=repo.member(user.getMemberId(),true);
        if(m.verifiedPhone()){
            require(phone.equals(m.phone()),"已绑定手机号，换绑请联系管理员核对");
            return current(m.id(),m.version(),true);
        }
        require(repo.binding(m.id(),true)==null,"工作身份异常，请联系管理员核对");
        require(m.version()<Long.MAX_VALUE,"身份版本不可更新");
        try{repo.bindPhone(m.id(),phone,m.version());}
        catch(DuplicateKeyException conflict){throw new com.gas.common.exception.ServiceException("该手机号已绑定其他微信，不可自动合并用户");}
        return current(m.id(),m.version()+1,true);
    }
    public Principal consumer(com.gas.gas.h5.H5User user){
        gate.active();require(user!=null && user.isIdentityV1(),"请重新授权");
        Principal p=current(user.getMemberId(),user.getAuthVersion(),true);
        require("MEMBER".equals(p.role()) && p.phoneBound(),"该操作仅限已验证手机号的普通用户");return p;
    }
    /** Recipient authorization: must precede operator/station/shift locks in assisted-order transactions. */
    @Transactional(propagation=Propagation.MANDATORY,isolation=Isolation.READ_COMMITTED)
    public Principal lockConsumer(long memberId){
        require(TransactionSynchronizationManager.isActualTransactionActive(),"会员码身份校验必须在业务事务中执行");
        gate.active();require(memberId>0,"会员身份无效");
        Member m=repo.member(memberId,true);
        require(m!=null && "0".equals(m.status()) && m.verifiedPhone(),"会员不存在、已停用或未验证手机号");
        require(repo.binding(memberId,true)==null,"会员码所属用户已不是有效普通用户，请重新确认身份");
        return new Principal(m.id(),m.version(),null,null,"MEMBER",true,m.nickname());
    }
    public java.util.Map<String,Object> profile(com.gas.gas.h5.H5User user){
        gate.active();require(user!=null && user.isIdentityV1(),"请重新授权");
        Principal p=current(user.getMemberId(),user.getAuthVersion(),true);Member m=repo.member(p.memberId(),false);
        var result=new java.util.LinkedHashMap<String,Object>();
        result.put("memberId",Long.toString(p.memberId()));result.put("authVersion",Long.toString(p.version()));
        result.put("bindingId",p.bindingId()==null?null:Long.toString(p.bindingId()));result.put("stationId",p.stationId()==null?null:Long.toString(p.stationId()));
        result.put("role",p.role());result.put("phoneBound",p.phoneBound());result.put("nickname",p.nickname());result.put("status","0");
        result.put("phone",m.verifiedPhone()?m.phone().substring(0,3)+"****"+m.phone().substring(7):null);
        result.put("stationName",p.stationId()==null?null:repo.station(p.stationId(),false).name());return result;
    }
    /** Must join an existing business transaction, holding the member lock through commit. */
    @Transactional(propagation=Propagation.MANDATORY,isolation=Isolation.READ_COMMITTED)
    public Principal lockWork(long memberId,long version,String requiredRole,Long expectedStation){
        require(TransactionSynchronizationManager.isActualTransactionActive(),"工作授权必须在业务事务中验证");
        gate.active();Principal p=current(memberId,version,true);
        require(p.bindingId()!=null && p.phoneBound() && p.role().equals(requiredRole)
            && p.stationId().equals(expectedStation),"工作身份或站点已变化，请重新进入工作台");
        return p;
    }
    private Principal current(long memberId,long version,boolean lock){
        require(memberId>0 && version>0,"H5会话无效");
        Member m=repo.member(memberId,lock);
        require(m!=null && "0".equals(m.status()) && m.version()==version,"H5登录已失效，请重新授权");
        Binding b=repo.binding(memberId,lock);
        if(b==null)return new Principal(m.id(),m.version(),null,null,"MEMBER",m.verifiedPhone(),m.nickname());
        require(m.verifiedPhone() && b.memberId()==m.id() && b.version()==m.version()
            && ("STAFF".equals(b.role()) || "STATION_ADMIN".equals(b.role())),"H5工作身份已失效，请联系管理员");
        Station station=repo.station(b.stationId(),lock);
        require(station!=null && station.active(),"所属站点不可用");
        return new Principal(m.id(),m.version(),b.id(),b.stationId(),b.role(),true,m.nickname());
    }
}
