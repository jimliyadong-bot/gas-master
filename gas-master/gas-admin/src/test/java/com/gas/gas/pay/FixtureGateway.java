package com.gas.gas.pay;

import java.util.Collections;
import com.gas.gas.domain.GasBuyerMerchant;
import com.gas.gas.domain.GasOrder;
import com.gas.gas.domain.GasPayTxn;

/** Deterministic external provider for refund contract tests. */
public class FixtureGateway implements IPayGateway
{
    private final FixtureRefundLedger refunds;

    /** Default refund acceptance is processing, never automatic success. */
    public FixtureGateway()
    {
        this(FixtureRefundLedger.Mode.PROCESSING);
    }

    /** In-process fixture control only; no HTTP parameter selects the scenario. */
    public FixtureGateway(FixtureRefundLedger.Mode mode)
    {
        this.refunds = new FixtureRefundLedger(mode);
    }

    @Override
    public RefundResult refund(GasBuyerMerchant merchant, RefundRequest request)
    {
        request.requireMerchant(merchant);
        return refunds.submit(request);
    }

    @Override
    public RefundResult queryRefund(GasBuyerMerchant merchant, RefundRequest request)
    {
        request.requireMerchant(merchant);
        return refunds.query(request);
    }

    /** Test/local-fixture hook; never expose as an unauthenticated production callback. */
    public RefundResult resolveRefund(GasBuyerMerchant merchant, RefundRequest request, RefundResult.Status status)
    {
        request.requireMerchant(merchant);
        return refunds.resolve(request, status);
    }

    @Override
    public PayLaunch launch(GasPayTxn txn, GasBuyerMerchant merchant, GasOrder order)
    {
        return new PayLaunch("https://provider.invalid/checkout?outTradeNo=" + txn.getOutTradeNo(), Collections.emptyMap());
    }

    @Override
    public PayQueryResult query(GasBuyerMerchant merchant, String outTradeNo)
    {
        return new PayQueryResult(PayQueryResult.TRADE_PAYING, null, null);
    }
}
