package com.ruoyi.gas.pay;

import java.math.BigDecimal;
import java.util.Objects;
import com.ruoyi.gas.domain.GasBuyerMerchant;

/** Immutable platform/channel identity. Build from locked persisted payment facts, never client amounts.
 * Monetary amounts are integer CNY fen. Only full refunds of the actual payment are supported.
 * This value object does not itself prove payment authenticity or authorize an operator.
 */
public record RefundRequest(String refundNo, long orderId, long txnId, long merchantId,
        String merchantNo, String outTradeNo, String channelTradeNo, long paidAmountFen,
        long refundAmountFen, String currency, String reason)
{
    public static final long MAX_AMOUNT_FEN=999999999999L; // existing payment DECIMAL(12,2)
    public RefundRequest {
        identifier(refundNo,"refundNo");identifier(outTradeNo,"outTradeNo");
        if(orderId<=0 || txnId<=0 || merchantId<=0)throw new IllegalArgumentException("Missing persisted refund identity");
        text(merchantNo,64,"merchantNo");
        if(channelTradeNo!=null)text(channelTradeNo,64,"channelTradeNo");
        if(paidAmountFen<=0 || paidAmountFen>MAX_AMOUNT_FEN || refundAmountFen!=paidAmountFen)
            throw new IllegalArgumentException("Refund must equal the complete original payment in fen");
        if(!"CNY".equals(currency))throw new IllegalArgumentException("Unsupported refund currency");
        text(reason,255,"reason");
    }
    public void requireMerchant(GasBuyerMerchant merchant) {
        if(merchant==null || !Objects.equals(merchant.getMerchantId(),merchantId)
                || !Objects.equals(merchant.getMerchantNo(),merchantNo))
            throw new IllegalArgumentException("Refund merchant differs from original request");
    }
    public static long toFen(BigDecimal amount) {
        if(amount==null)throw new IllegalArgumentException("Payment amount required");
        final long fen;
        try {fen=amount.movePointRight(2).longValueExact();}
        catch(ArithmeticException invalid){throw new IllegalArgumentException("Payment must be exact integer fen");}
        if(fen<=0 || fen>MAX_AMOUNT_FEN)throw new IllegalArgumentException("Payment amount outside supported range");
        return fen;
    }
    private static void identifier(String value,String field) {
        if(value==null || !value.matches("[A-Za-z0-9_-]{1,64}"))throw new IllegalArgumentException("Invalid "+field);
    }
    private static void text(String value,int maximum,String field) {
        if(value==null || value.isBlank() || value.length()>maximum || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid "+field);
    }
}
