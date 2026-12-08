package com.ruoyi.gas.pay;

import java.util.Objects;

/** A verified adapter observation, not an HTTP status and not a database transition.
 * A real adapter must authenticate/correlate the provider response before constructing this result.
 * Transport errors, missing records and unsupported operations are NEVER FAILED_FINAL.
 */
public record RefundResult(RefundRequest request, Status status, String channelRefundNo)
{
    public enum Status {
        PROCESSING, UNKNOWN, SUCCESS,
        /** Provider guarantees no refund occurred and this attempt cannot subsequently succeed. */
        FAILED_FINAL;
        public boolean terminal(){return this==SUCCESS || this==FAILED_FINAL;}
    }
    public RefundResult {
        Objects.requireNonNull(request,"Refund identity required");Objects.requireNonNull(status,"Refund status required");
        if(channelRefundNo!=null && (channelRefundNo.isBlank() || channelRefundNo.length()>64
                || channelRefundNo.chars().anyMatch(Character::isISOControl)))
            throw new IllegalArgumentException("Invalid channel refund identifier");
        if(status==Status.SUCCESS && channelRefundNo==null)
            throw new IllegalArgumentException("Successful refund requires a channel receipt identifier");
    }
    public void requireMatches(RefundRequest expected) {
        if(!request.equals(expected))throw new IllegalArgumentException("Refund observation does not match persisted request");
    }
    /** Terminal facts cannot be downgraded. Contradictory finals need reconciliation, not reopening PAID. */
    public static RefundResult reconcile(RefundResult previous,RefundResult incoming) {
        Objects.requireNonNull(incoming,"Observation required");
        if(previous==null)return incoming;
        incoming.requireMatches(previous.request());
        if(previous.channelRefundNo()!=null && incoming.channelRefundNo()!=null
                && !previous.channelRefundNo().equals(incoming.channelRefundNo()))
            throw new IllegalStateException("Conflicting channel refund receipt; reconciliation required");
        Status status=incoming.status();
        if(previous.status().terminal()) {
            if(incoming.status().terminal() && incoming.status()!=previous.status())
                throw new IllegalStateException("Conflicting terminal refund facts; reconciliation required");
            status=previous.status();
        } else if(previous.status()==Status.PROCESSING && incoming.status()==Status.UNKNOWN) {
            // Preserve knowledge of acceptance, but still merge newly learned receipt evidence.
            status=previous.status();
        }
        String receipt=previous.channelRefundNo()!=null?previous.channelRefundNo():incoming.channelRefundNo();
        if(status==previous.status() && Objects.equals(receipt,previous.channelRefundNo()))return previous;
        if(status==incoming.status() && Objects.equals(receipt,incoming.channelRefundNo()))return incoming;
        return new RefundResult(previous.request(),status,receipt);
    }
}
