package com.ruoyi.gas.service.impl;

import java.math.BigDecimal;
import java.util.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.h5.H5User;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.pay.*;
import com.ruoyi.gas.service.InventoryAccountingGate;
import com.ruoyi.gas.service.RefundAdminAuthorizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Intent transactions only; never invoke channels or dispatch from inside this transaction.
 * Caller enters via Spring without holding an outer order lock; dispatch only AFTER this call commits.
 * The member principal comes from authenticated H5 context, never a request-body memberId.
 */
@Service
@Transactional(propagation=Propagation.REQUIRES_NEW,isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
public class RefundApplicationService {
    public record Receipt(String refundNo,String status,String orderStatus,boolean reviewRequired,BigDecimal amount) { }
    private final InventoryAccountingGate gate;
    private final GasMemberMapper members;
    private final GasOrderMapper orders;
    private final GasPayTxnMapper payments;
    private final GasBuyerMerchantMapper merchants;
    private final PayGatewayRouter router;
    private final GasRefundMapper refunds;
    private final GasOrderLogMapper logs;
    private final GasRedeemVerificationMapper verifications;
    private final GasDynamicTokenMapper tokens;
    private final RefundInventoryCoordinator inventory;
    @Autowired(required=false) private RefundAdminAuthorizer adminAuthorizer;

    public RefundApplicationService(InventoryAccountingGate gate,GasMemberMapper members,GasOrderMapper orders,
            GasPayTxnMapper payments,GasBuyerMerchantMapper merchants,PayGatewayRouter router,GasRefundMapper refunds,
            GasOrderLogMapper logs,GasRedeemVerificationMapper verifications,GasDynamicTokenMapper tokens,RefundInventoryCoordinator inventory) {
        this.gate=gate;this.members=members;this.orders=orders;this.payments=payments;this.merchants=merchants;
        this.router=router;this.refunds=refunds;this.logs=logs;this.verifications=verifications;this.tokens=tokens;this.inventory=inventory;
    }

    @Autowired private com.ruoyi.gas.identity.H5IdentitySessions identities;
    public Receipt applyCustomer(H5User user,String orderNo,String requestKey,String reason) {
        identities.consumer(user);
        validateCommand(orderNo,requestKey,reason);
        require(user!=null && user.isMember() && user.getMemberId()!=null && user.getMemberId()>0,"仅限会员本人申请退款");
        gate.requireActive();
        GasMember member=members.selectMemberById(user.getMemberId());
        require(member!=null && Objects.equals(member.getMemberId(),user.getMemberId()) && "0".equals(member.getStatus())
                && member.getPhone()!=null && !member.getPhone().isBlank(),"会员不可用或未绑定手机号");
        GasOrder order=orders.selectOrderByNoForUpdate(orderNo);
        require(order!=null && Objects.equals(order.getMemberId(),user.getMemberId()),"订单不存在");
        return applyLocked(order,"CUSTOMER",user.getMemberId(),"MEMBER","member:"+user.getMemberId(),requestKey,reason);
    }

    /** No client-supplied actor/member/amount. Authorization is resolved from the live backend session. */
    public Receipt applyAdmin(String orderNo,String requestKey,String reason) {
        validateCommand(orderNo,requestKey,reason);
        require(adminAuthorizer!=null,"后台退款授权组件不可用");
        RefundAdminAuthorizer.Authorization authorization=adminAuthorizer.requireCurrent();
        require(authorization!=null,"后台退款授权不可用");
        gate.requireActive();
        GasOrder order=orders.selectOrderByNoForUpdate(orderNo);
        require(order!=null,"订单不存在");
        authorization.requireStation(order.getStationId()); // Also checked on replay, before reading refund history.
        return applyLocked(order,"ADMIN",authorization.userId(),"ADMIN",authorization.operator(),requestKey,reason);
    }

    private Receipt applyLocked(GasOrder order,String source,long actorId,String operatorType,String operator,String requestKey,String reason) {
        // Actor/key lookup FIRST, before history locks. Cross-order key reuse must not lock both histories.
        GasRefund existing=refunds.lockRequest(source,actorId,requestKey);
        if(existing!=null) {
            existing.requireReplay(source,actorId,order.getOrderId(),reason);
            require(Objects.equals(existing.getRequestKey(),requestKey) && Objects.equals(existing.getMemberId(),order.getMemberId())
                    && Objects.equals(existing.getBuyerId(),order.getBuyerId()) && Objects.equals(existing.getStationId(),order.getStationId()),"退款记录归属不一致");
            existing.toRequest();
            return receipt(existing,order.getStatus()); // Replays do not restore states, resume tasks or call channels.
        }
        require("PAID".equals(order.getStatus()) && order.getRefundedAmount()!=null && order.getRefundedAmount().signum()==0,"仅待核销且未退款的已付款订单可申请退款");
        for(GasRefund previous:refunds.lockOrderHistory(order.getOrderId())) {
            require(Integer.valueOf(0).equals(previous.getReviewRequired()) && "FAILED".equals(previous.getStatus())
                    && "FAILED_FINAL".equals(previous.getChannelStatus()) && previous.getFinalizedAt()!=null,"订单存在退款处理中、已退款或待核查记录");
        }
        // Payment writers use the same order lock; do not lock a payment first and then reverse-lock its order.
        List<GasPayTxn> successful=payments.selectTxnsByOrderId(order.getOrderId()).stream()
                .filter(p->GasPayTxn.STATUS_SUCCESS.equals(p.getStatus())).toList();
        require(successful.size()==1,"原成功支付事实不唯一，暂不能自动退款");
        GasPayTxn payment=successful.get(0);
        require(Objects.equals(payment.getOrderId(),order.getOrderId()) && Objects.equals(payment.getMerchantId(),order.getMerchantId())
                && payment.getAmount()!=null && order.getPayAmount()!=null && payment.getAmount().compareTo(order.getPayAmount())==0,"原成功支付归属或金额不一致");
        GasBuyerMerchant merchant=merchants.selectMerchantById(payment.getMerchantId());
        require(merchant!=null && Objects.equals(merchant.getBuyerId(),order.getBuyerId()),"原收款商户归属不一致");
        router.routeForPayment(payment,merchant); // Configuration-only preflight; NEVER launch/refund/query here.
        RefundRequest request=PaymentRouteSnapshot.refundRequest(payment,merchant,router.mode(),
                "RF"+UUID.randomUUID().toString().replace("-",""),reason);
        GasRefund row=GasRefund.intent(request,requestKey,source,actorId,order.getMemberId(),
                order.getBuyerId(),order.getStationId(),operator);
        row.validateNewIntent();
        one(refunds.insertIntent(row));require(row.getRefundId()!=null && row.getRefundId()>0,"退款意图主键缺失");
        one(orders.beginRefund(order.getOrderId()));
        GasOrderLog log=new GasOrderLog();log.setOrderId(order.getOrderId());log.setFromStatus("PAID");log.setToStatus("REFUNDING");
        log.setAction("REFUND_REQUEST");log.setOperatorType(operatorType);log.setOperator(row.getOperator());log.setReason(reason);
        one(logs.insertLog(log));
        verifications.invalidateOrder(order.getOrderId());tokens.invalidateUnused(GasDynamicToken.TYPE_REDEEM,order.getOrderId());
        inventory.hold(order.getOrderId(),payment.getTxnId());
        return receipt(row,"REFUNDING");
    }
    private static void validateCommand(String orderNo,String requestKey,String reason) {
        if(!TransactionSynchronizationManager.isActualTransactionActive()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED).equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()))
            throw new IllegalStateException("Refund application requires an active READ_COMMITTED transaction");
        require(orderNo!=null && !orderNo.isBlank() && orderNo.length()<=64,"订单号不合法");
        require(requestKey!=null && requestKey.matches("[0-9a-f]{32}"),"退款请求标识不合法");
        require(reason!=null && !reason.isBlank() && reason.length()<=255 && !reason.chars().anyMatch(Character::isISOControl),"退款原因不合法");
    }
    private static Receipt receipt(GasRefund row,String orderStatus) {
        return new Receipt(row.getRefundNo(),row.getStatus(),orderStatus,Integer.valueOf(1).equals(row.getReviewRequired()),row.getAmount());
    }
    private static void one(int changed){require(changed==1,"退款申请写入冲突，请使用原请求标识重试");}
    private static void require(boolean ok,String message){if(!ok)throw new ServiceException(message);}
}
