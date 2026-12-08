package com.ruoyi.gas.service.impl;

import java.util.Objects;
import com.ruoyi.gas.service.RefundAdminAuthorizer;
import org.springframework.beans.factory.annotation.Autowired;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.h5.H5User;
import com.ruoyi.gas.mapper.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Read-only UI projection, not authorization to send money or proof of an absent in-flight request. */
@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class RefundQueryService {
    public record Summary(String orderNo,String orderStatus,RefundApplicationService.Receipt latest,
            RefundApplicationService.Receipt requested,boolean canApply) { }
    /** Order amount for the admin confirmation UI; application still verifies the original successful payment. */
    public record AdminSummary(String orderNo,String orderStatus,java.math.BigDecimal payAmount,
            RefundApplicationService.Receipt latest,RefundApplicationService.Receipt requested,boolean canApply) { }
    @Autowired(required=false)
    private RefundAdminAuthorizer adminAuthorizer;
    private final GasMemberMapper members;
    private final GasOrderMapper orders;
    private final GasRefundMapper refunds;
    public RefundQueryService(GasMemberMapper members,GasOrderMapper orders,GasRefundMapper refunds) {
        this.members=members;this.orders=orders;this.refunds=refunds;
    }
    @Autowired private com.ruoyi.gas.identity.H5IdentitySessions identities;
    public Summary customer(H5User user,String orderNo,String requestKey) {
        identities.consumer(user);
        require(user!=null && user.isMember() && user.getMemberId()!=null && user.getMemberId()>0,"仅限会员本人查看退款");
        require(orderNo!=null && !orderNo.isBlank() && orderNo.length()<=64,"订单号不合法");
        require(requestKey==null || requestKey.matches("[0-9a-f]{32}"),"退款请求标识不合法");
        GasMember member=members.selectMemberById(user.getMemberId());
        require(member!=null && Objects.equals(member.getMemberId(),user.getMemberId()) && "0".equals(member.getStatus())
                && member.getPhone()!=null && !member.getPhone().isBlank(),"会员不可用或未绑定手机号");
        GasOrder order=orders.selectOrderByNo(orderNo);
        require(order!=null && Objects.equals(order.getMemberId(),user.getMemberId()),"订单不存在");
        return project(order,"CUSTOMER",user.getMemberId(),requestKey);
    }
    @Transactional(readOnly=true,propagation=Propagation.REQUIRES_NEW,isolation=Isolation.REPEATABLE_READ)
    public AdminSummary admin(String orderNo,String requestKey) {
        require(orderNo!=null && !orderNo.isBlank() && orderNo.length()<=64,"订单号不合法");
        require(requestKey==null || requestKey.matches("[0-9a-f]{32}"),"退款请求标识不合法");
        require(adminAuthorizer!=null,"后台退款授权不可用");
        var authorization=adminAuthorizer.requireCurrent();
        require(authorization!=null,"后台退款授权不可用");
        GasOrder order=orders.selectOrderByNo(orderNo);
        require(order!=null,"订单不存在");
        authorization.requireStation(order.getStationId());
        Summary result=project(order,"ADMIN",authorization.userId(),requestKey);
        return new AdminSummary(result.orderNo(),result.orderStatus(),order.getPayAmount(),result.latest(),result.requested(),result.canApply());
    }
    private Summary project(GasOrder order,String source,long actorId,String requestKey) {
        GasRefund latest=refunds.latestForOrder(order.getOrderId());
        GasRefund requested=requestKey==null?null:refunds.findRequest(source,actorId,requestKey);
        if(requested!=null)require(source.equals(requested.getSource()) && Objects.equals(requested.getActorId(),actorId)
                && Objects.equals(requested.getRequestKey(),requestKey),"退款请求归属不一致");
        boolean canApply="PAID".equals(order.getStatus()) && order.getRefundedAmount()!=null && order.getRefundedAmount().signum()==0
                && refunds.blockingForOrder(order.getOrderId())==0;
        return new Summary(order.getOrderNo(),order.getStatus(),receipt(latest,order),receipt(requested,order),canApply);
    }
    private static RefundApplicationService.Receipt receipt(GasRefund row,GasOrder order) {
        if(row==null)return null;
        require(Objects.equals(row.getOrderId(),order.getOrderId()) && Objects.equals(row.getMemberId(),order.getMemberId())
                && Objects.equals(row.getBuyerId(),order.getBuyerId()) && Objects.equals(row.getStationId(),order.getStationId()),"退款记录归属不一致");
        row.toRequest();
        return new RefundApplicationService.Receipt(row.getRefundNo(),row.getStatus(),order.getStatus(),Integer.valueOf(1).equals(row.getReviewRequired()),row.getAmount());
    }
    private static void require(boolean ok,String message){if(!ok)throw new ServiceException(message);}
}
