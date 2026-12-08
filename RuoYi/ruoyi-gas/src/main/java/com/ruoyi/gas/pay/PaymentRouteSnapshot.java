package com.ruoyi.gas.pay;

import java.util.Objects;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.GasBuyerMerchant;
import com.ruoyi.gas.domain.GasPayTxn;

/** Routing evidence captured BEFORE the first payment launch. Never backfill from current configuration.
 * Secret references are deliberately excluded: credentials may rotate, financial identity may not.
 * This guards use of a changed configuration; it does not prohibit administrative configuration edits.
 */
public final class PaymentRouteSnapshot {
    private PaymentRouteSnapshot() { }

    public static void capture(GasPayTxn txn,GasBuyerMerchant merchant,String mode) {
        if(txn==null || txn.getTxnId()!=null || txn.getMerchantNoSnapshot()!=null
                || txn.getMerchantChannelSnapshot()!=null || txn.getCurrencySnapshot()!=null || txn.getGatewayModeSnapshot()!=null)
            throw new ServiceException("已有支付流水不得补造或覆盖原始路由快照");
        requireMerchant(txn,merchant);requireMode(mode);
        txn.setMerchantNoSnapshot(merchant.getMerchantNo());
        txn.setMerchantChannelSnapshot(merchant.getChannel());
        txn.setCurrencySnapshot("CNY");
        txn.setGatewayModeSnapshot(mode);
    }

    public static void requireMatches(GasPayTxn txn,GasBuyerMerchant merchant,String mode) {
        requireMerchant(txn,merchant);requireMode(mode);
        if(!valid(txn.getMerchantNoSnapshot(),64) || !valid(txn.getMerchantChannelSnapshot(),32)
                || !"CNY".equals(txn.getCurrencySnapshot())
                || !("MOCK".equals(txn.getGatewayModeSnapshot()) || "REAL".equals(txn.getGatewayModeSnapshot())))
            throw new ServiceException("支付流水缺少可信原始路由快照，禁止猜测原商户重发或退款");
        if(!Objects.equals(txn.getMerchantNoSnapshot(),merchant.getMerchantNo())
                || !Objects.equals(txn.getMerchantChannelSnapshot(),merchant.getChannel())
                || !Objects.equals(txn.getGatewayModeSnapshot(),mode))
            throw new ServiceException("原支付商户、渠道或模拟模式已变更，禁止转至当前路由");
    }

    /** Caller must first lock/authorize the order and establish exactly one successful original payment. */
    public static RefundRequest refundRequest(GasPayTxn txn,GasBuyerMerchant merchant,String mode,String refundNo,String reason) {
        requireMatches(txn,merchant,mode);
        if(!GasPayTxn.STATUS_SUCCESS.equals(txn.getStatus()) || txn.getTxnId()==null || txn.getOrderId()==null)
            throw new ServiceException("退款必须绑定已持久化的成功原支付流水");
        long paid=RefundRequest.toFen(txn.getAmount());
        return new RefundRequest(refundNo,txn.getOrderId(),txn.getTxnId(),txn.getMerchantId(),
                txn.getMerchantNoSnapshot(),txn.getOutTradeNo(),txn.getChannelTradeNo(),paid,paid,
                txn.getCurrencySnapshot(),reason);
    }

    private static void requireMerchant(GasPayTxn txn,GasBuyerMerchant merchant) {
        if(txn==null || merchant==null || txn.getMerchantId()==null || txn.getMerchantId()<=0
                || !Objects.equals(txn.getMerchantId(),merchant.getMerchantId())
                || !valid(merchant.getMerchantNo(),64) || !valid(merchant.getChannel(),32))
            throw new ServiceException("原支付商户身份不完整或不一致");
    }
    private static void requireMode(String mode) {
        if(!"MOCK".equals(mode) && !"REAL".equals(mode))throw new ServiceException("支付路由模式不合法");
    }
    private static boolean valid(String value,int limit) {
        return value!=null && !value.isBlank() && value.length()<=limit && !value.chars().anyMatch(Character::isISOControl);
    }
}
