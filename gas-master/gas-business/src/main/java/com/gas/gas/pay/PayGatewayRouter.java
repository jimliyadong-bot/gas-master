package com.gas.gas.pay;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.GasBuyerMerchant;

/**
 * 支付网关路由
 *
 * @author gas
 */
@Component
public class PayGatewayRouter
{
    /** 真实拉卡拉实现（收银台或 JSAPI，二选一装配；阶段8接入后存在） */
    @Autowired(required = false)
    private IPayGateway lakalaPayGateway;

    public boolean available() { return lakalaPayGateway != null; }

    /** Stable configuration of this application instance, captured with each new payment. */
    public String mode() { return "REAL"; }

    /** Payment retries and future refund dispatch must use the original transaction's route evidence. */
    public IPayGateway routeForPayment(com.gas.gas.domain.GasPayTxn txn, GasBuyerMerchant merchant)
    {
        PaymentRouteSnapshot.requireMatches(txn, merchant, mode());
        return route(merchant);
    }

    public IPayGateway route(GasBuyerMerchant merchant)
    {
        if (lakalaPayGateway == null)
        {
            throw new ServiceException("支付通道尚未接入");
        }
        return lakalaPayGateway;
    }
}
