package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.Map;
import java.util.regex.Pattern;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import com.ruoyi.gas.domain.GasRefund;
import com.ruoyi.gas.mapper.GasRefundMapper;
import com.ruoyi.gas.pay.RefundRequest;
import com.ruoyi.gas.pay.RefundResult.Status;

/** Pure snapshot/MyBatis statement construction tests. No database or claim of SQL execution. */
class GasM4RefundPersistenceContractTest {
    private static final String KEY="a".repeat(32);
    private RefundRequest request(){return new RefundRequest("RF-1",1,2,3,"M-3","PAY-1","CHANNEL-1",8800,8800,"CNY","退款原因");}
    private GasRefund intent(){return GasRefund.intent(request(),KEY,"CUSTOMER",30,30,10,20,"member:30");}
    private String sql(String method){var c=new Configuration();c.addMapper(GasRefundMapper.class);return c.getMappedStatement(GasRefundMapper.class.getName()+"."+method).getBoundSql(Map.of()).getSql().replaceAll("\\s+"," ").trim();}

    @Test void immutableRequestRoundTripsWithoutCurrentMerchantOrPriceLookup(){assertEquals(request(),intent().toRequest());}
    @Test void newIntentHasNoInventedChannelEvidence(){var r=intent();assertEquals("PROCESSING",r.getStatus());assertEquals(Status.UNKNOWN,r.toObservation().status());assertNull(r.getChannelRefundNo());assertEquals(0L,r.getRevision());assertEquals(0L,r.getDispatchCount());}
    @Test void customerActorMustBeOriginalMember(){assertThrows(IllegalArgumentException.class,()->GasRefund.intent(request(),KEY,"CUSTOMER",31,30,10,20,"member:31"));}
    @Test void adminUsesSeparateActorNamespaceWithoutPretendingToAuthorize(){var r=GasRefund.intent(request(),KEY,"ADMIN",31,30,10,20,"admin:31");assertEquals(31L,r.getActorId());assertEquals(30L,r.getMemberId());}
    @Test void keysScopeAndSourceCannotBeOmitted(){assertThrows(IllegalArgumentException.class,()->GasRefund.intent(request(),"bad","CUSTOMER",30,30,10,20,"member:30"));assertThrows(IllegalArgumentException.class,()->GasRefund.intent(request(),KEY,"SYSTEM",30,30,10,20,"member:30"));assertThrows(IllegalArgumentException.class,()->GasRefund.intent(request(),KEY,"CUSTOMER",30,30,10,0,"member:30"));}
    @Test void replayMustMatchActorOrderAndExactReason(){var r=intent();r.requireReplay("CUSTOMER",30,1,"退款原因");assertThrows(IllegalArgumentException.class,()->r.requireReplay("ADMIN",30,1,"退款原因"));assertThrows(IllegalArgumentException.class,()->r.requireReplay("CUSTOMER",31,1,"退款原因"));assertThrows(IllegalArgumentException.class,()->r.requireReplay("CUSTOMER",30,2,"退款原因"));assertThrows(IllegalArgumentException.class,()->r.requireReplay("CUSTOMER",30,1,"新原因"));}
    @Test void corruptedStoredAmountsFailBeforeDispatch(){var r=intent();r.setAmount(new BigDecimal("87.00"));assertThrows(IllegalArgumentException.class,r::toRequest);}
    @Test void existingRowCannotBeInsertedAsNewIntent(){var r=intent();r.setRefundId(123L);assertThrows(IllegalArgumentException.class,r::validateNewIntent);}
    @Test void terminalChannelFactCannotBeInjectedIntoNewIntent(){var r=intent();r.setChannelStatus("SUCCESS");r.setChannelRefundNo("CHANNEL-REFUND");assertThrows(IllegalArgumentException.class,r::validateNewIntent);}
    @Test void invalidStoredSuccessWithoutReceiptIsRejected(){var r=intent();r.setChannelStatus("SUCCESS");assertThrows(IllegalArgumentException.class,r::toObservation);}
    @Test void mapperParsesAllStatementsWithoutOpeningADatabase(){var c=new Configuration();c.addMapper(GasRefundMapper.class);long count=c.getMappedStatementNames().stream().filter(n->n.startsWith(GasRefundMapper.class.getName()+".")).peek(n->assertFalse(c.getMappedStatement(n).getBoundSql(Map.of()).getSql().isBlank())).count();assertEquals(17,count);assertNull(c.getEnvironment());}
    @Test void updatesNeverRewriteTheImmutableRequestSnapshot(){
        var immutable=Pattern.compile("\\b(refund_no|order_id|txn_id|request_key|source|actor_id|member_id|buyer_id|station_id|merchant_id|merchant_no|out_trade_no|channel_trade_no|amount|paid_amount|currency|reason|operator)\\s*=");
        int count=0;
        for(var method:GasRefundMapper.class.getMethods()){
            var update=method.getAnnotation(Update.class);if(update==null)continue;count++;
            String s=String.join(" ",update.value()).toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+"," ");
            assertFalse(immutable.matcher(s.substring(s.indexOf(" set ")+5,s.indexOf(" where "))).find(),method.getName());
        }
        assertEquals(6,count);
    }
    @Test void claimIsBoundedVersionedAndExcludesHeldOrFinalizedRows(){var s=sql("claim");assertTrue(s.contains("interval 60 second"));assertTrue(s.contains("revision=?"));assertTrue(s.contains("status='PROCESSING' and review_required=0"));assertTrue(s.contains("lease_until<=sysdate(6)"));}
    @Test void staleWorkerCannotReleaseAnotherLease(){assertTrue(sql("releaseLease").contains("lease_token=? and status='PROCESSING' and review_required=0"));}
    @Test void settlementRequiresMatchingTerminalChannelEvidence(){assertTrue(sql("finalizeSuccess").contains("channel_status='SUCCESS' and review_required=0"));assertTrue(sql("finalizeFailure").contains("channel_status='FAILED_FINAL' and review_required=0"));}
    @Test void eventInsertBindsRefundToTheLockedOrder(){assertTrue(sql("appendEvent").endsWith("from gas_refund where refund_id=? and order_id=?"));}
    @Test void actorScopedRequestLookupIsCurrentRead(){assertTrue(sql("lockRequest").endsWith("source=? and actor_id=? and request_key=? for update"));}
    @Test void observationsCannotBlindlyOverwriteTerminalOrReceiptFacts(){var s=sql("recordObservation");assertTrue(s.contains("status in ('PROCESSING','SUCCESS','FAILED')"));assertTrue(s.contains("channel_status not in ('SUCCESS','FAILED_FINAL') or channel_status=?"));assertTrue(s.contains("channel_refund_no=coalesce(channel_refund_no,?)"));assertTrue(s.contains("channel_refund_no=?"));}
}
