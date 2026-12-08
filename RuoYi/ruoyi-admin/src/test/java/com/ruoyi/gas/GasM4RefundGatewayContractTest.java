package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.pay.*;
import com.ruoyi.gas.pay.RefundResult.Status;

/** Pure Java fake-provider contracts: no database, network, real refunds or Spring context. */
class GasM4RefundGatewayContractTest {
    static RefundRequest request(String number){return new RefundRequest(number,1,2,3,"MERCHANT-3","PAY-1","CHANNEL-PAY-1",8800,8800,"CNY","用户申请退款");}
    static GasBuyerMerchant merchant(){var m=new GasBuyerMerchant();m.setMerchantId(3L);m.setMerchantNo("MERCHANT-3");return m;}
    @Test void amountIsExactFenWithoutRounding(){assertEquals(8800,RefundRequest.toFen(new BigDecimal("88.00")));assertEquals(1,RefundRequest.toFen(new BigDecimal("0.01")));}
    @Test void fractionalFenIsRejected(){assertThrows(IllegalArgumentException.class,()->RefundRequest.toFen(new BigDecimal("88.001")));}
    @Test void amountBoundsAreEnforced(){for(String value:List.of("0","-1","10000000000","1E100"))assertThrows(IllegalArgumentException.class,()->RefundRequest.toFen(new BigDecimal(value)));assertEquals(999999999999L,RefundRequest.toFen(new BigDecimal("9999999999.99")));}
    @Test void partialRefundCannotBeRepresented(){assertThrows(IllegalArgumentException.class,()->new RefundRequest("RF-1",1,2,3,"M","P",null,8800,8700,"CNY","退款"));}
    @Test void refundDoesNotAddDiscountToActualPayment(){assertEquals(8800,request("RF-1").refundAmountFen());assertThrows(IllegalArgumentException.class,()->new RefundRequest("RF-1",1,2,3,"M","P",null,8800,10000,"CNY","退款"));}
    @Test void wrongCurrencyAndMissingIdentityAreRejected(){assertThrows(IllegalArgumentException.class,()->new RefundRequest("RF-1",1,2,3,"M","P",null,8800,8800,"USD","退款"));assertThrows(IllegalArgumentException.class,()->new RefundRequest("RF-1",0,2,3,"M","P",null,8800,8800,"CNY","退款"));}
    @Test void reasonAndIdentifiersAreBounded(){assertThrows(IllegalArgumentException.class,()->new RefundRequest("RF-1",1,2,3,"M","P",null,1,1,"CNY"," "));assertThrows(IllegalArgumentException.class,()->request("RF\n1"));assertThrows(IllegalArgumentException.class,()->new RefundRequest("RF-1",1,2,3,"M","P",null,1,1,"CNY","x".repeat(256)));}
    @Test void defaultMockIsProcessingNotMoneySuccess(){var g=new MockPayGateway();assertEquals(Status.PROCESSING,g.refund(merchant(),request("RF-1")).status());}
    @Test void merchantIdMismatchIsRejectedBeforeAcceptance(){var g=new MockPayGateway();var m=merchant();m.setMerchantId(4L);assertThrows(IllegalArgumentException.class,()->g.refund(m,request("RF-1")));assertEquals(Status.UNKNOWN,g.queryRefund(merchant(),request("RF-1")).status());}
    @Test void changedMerchantNumberCannotRedirectRefund(){var m=merchant();m.setMerchantNo("REPLACEMENT");assertThrows(IllegalArgumentException.class,()->new MockPayGateway().refund(m,request("RF-1")));}
    @Test void successHasProviderReceiptAndReplaysIdentically(){var l=new MockRefundLedger(MockRefundLedger.Mode.SUCCESS);var a=l.submit(request("RF-1"));assertEquals(Status.SUCCESS,a.status());assertNotNull(a.channelRefundNo());assertEquals(a,l.submit(request("RF-1")));assertEquals(1,l.acceptedCount());assertEquals(1,l.successfulCount());}
    @Test void sameRefundNumberCannotChangeRequest(){var l=new MockRefundLedger(MockRefundLedger.Mode.PROCESSING);l.submit(request("RF-1"));var changed=new RefundRequest("RF-1",1,2,3,"MERCHANT-3","PAY-1","CHANNEL-PAY-1",8800,8800,"CNY","不同原因");assertThrows(IllegalArgumentException.class,()->l.submit(changed));assertThrows(IllegalArgumentException.class,()->l.query(changed));assertEquals(1,l.acceptedCount());}
    @Test void anotherRefundNumberCannotBypassLivePaymentProtection(){var l=new MockRefundLedger(MockRefundLedger.Mode.PROCESSING);l.submit(request("RF-1"));assertThrows(IllegalStateException.class,()->l.submit(request("RF-2")));assertEquals(1,l.acceptedCount());}
    @Test void successfulPaymentCannotBeRefundedTwice(){var l=new MockRefundLedger(MockRefundLedger.Mode.SUCCESS);l.submit(request("RF-1"));assertThrows(IllegalStateException.class,()->l.submit(request("RF-2")));assertEquals(1,l.successfulCount());}
    @Test void finalFailureAllowsNewAttemptButOldAttemptCannotChange(){var l=new MockRefundLedger(MockRefundLedger.Mode.PROCESSING);l.submit(request("RF-1"));l.resolve(request("RF-1"),Status.FAILED_FINAL);assertEquals(Status.PROCESSING,l.submit(request("RF-2")).status());assertThrows(IllegalStateException.class,()->l.resolve(request("RF-1"),Status.SUCCESS));assertEquals(Status.FAILED_FINAL,l.query(request("RF-1")).status());}
    @Test void originalPaymentFactsCannotChangeAfterFailedAttempt(){var l=new MockRefundLedger(MockRefundLedger.Mode.FINAL_FAILURE);l.submit(request("RF-1"));var changed=new RefundRequest("RF-2",1,2,3,"MERCHANT-3","PAY-1","CHANNEL-PAY-1",8900,8900,"CNY","退款");assertThrows(IllegalArgumentException.class,()->l.submit(changed));}
    @Test void timeoutBeforeAcceptanceIsUnknownNotFinalFailure(){var l=new MockRefundLedger(MockRefundLedger.Mode.TIMEOUT_BEFORE_ACCEPT);assertThrows(MockRefundLedger.TransportUncertain.class,()->l.submit(request("RF-1")));assertEquals(Status.UNKNOWN,l.query(request("RF-1")).status());assertEquals(0,l.acceptedCount());}
    @Test void lostResponseAfterSuccessIsRecoveredBySameNumber(){var l=new MockRefundLedger(MockRefundLedger.Mode.TIMEOUT_AFTER_SUCCESS);assertThrows(MockRefundLedger.TransportUncertain.class,()->l.submit(request("RF-1")));assertEquals(Status.SUCCESS,l.query(request("RF-1")).status());assertEquals(Status.SUCCESS,l.submit(request("RF-1")).status());assertEquals(1,l.acceptedCount());assertEquals(1,l.successfulCount());}
    @Test void newMockProcessDoesNotFabricateEvidence(){var first=new MockRefundLedger(MockRefundLedger.Mode.SUCCESS);first.submit(request("RF-1"));var restarted=new MockRefundLedger(MockRefundLedger.Mode.PROCESSING);assertEquals(Status.UNKNOWN,restarted.query(request("RF-1")).status());}
    @Test void fixtureCannotResolveNeverAcceptedRequest(){assertThrows(IllegalStateException.class,()->new MockRefundLedger(MockRefundLedger.Mode.PROCESSING).resolve(request("RF-1"),Status.SUCCESS));}
    @Test void concurrentSameNumberOnlyCreatesOneFakeRefund() throws Exception {
        var l=new MockRefundLedger(MockRefundLedger.Mode.SUCCESS);ExecutorService pool=Executors.newFixedThreadPool(6);
        try {List<Callable<RefundResult>> calls=new ArrayList<>();for(int i=0;i<24;i++)calls.add(()->l.submit(request("RF-1")));var results=pool.invokeAll(calls);RefundResult first=results.get(0).get();for(var result:results)assertEquals(first,result.get());assertEquals(1,l.acceptedCount());assertEquals(1,l.successfulCount());}
        finally{pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    @Test void terminalSuccessCannotBeDowngraded(){var success=new RefundResult(request("RF-1"),Status.SUCCESS,"CHAN-RF");for(Status s:List.of(Status.UNKNOWN,Status.PROCESSING))assertSame(success,RefundResult.reconcile(success,new RefundResult(request("RF-1"),s,null)));}
    @Test void conflictingTerminalResultsStopReconciliation(){var success=new RefundResult(request("RF-1"),Status.SUCCESS,"CHAN-RF");assertThrows(IllegalStateException.class,()->RefundResult.reconcile(success,new RefundResult(request("RF-1"),Status.FAILED_FINAL,null)));}
    @Test void conflictingProviderReceiptStopsReconciliation(){var a=new RefundResult(request("RF-1"),Status.SUCCESS,"CHAN-A");assertThrows(IllegalStateException.class,()->RefundResult.reconcile(a,new RefundResult(request("RF-1"),Status.SUCCESS,"CHAN-B")));}
    @Test void unrelatedRefundResponseIsRejected(){var expected=request("RF-1");assertThrows(IllegalArgumentException.class,()->new RefundResult(request("RF-2"),Status.PROCESSING,null).requireMatches(expected));}
    @Test void unknownDoesNotEraseProcessing(){var p=new RefundResult(request("RF-1"),Status.PROCESSING,null);assertSame(p,RefundResult.reconcile(p,new RefundResult(request("RF-1"),Status.UNKNOWN,null)));}
    @Test void processingReceiptCannotBeErasedByAnIncompleteObservation(){var p=new RefundResult(request("RF-1"),Status.PROCESSING,"ACCEPTED-ID");assertEquals("ACCEPTED-ID",RefundResult.reconcile(p,new RefundResult(request("RF-1"),Status.PROCESSING,null)).channelRefundNo());}
    @Test void terminalFailureDoesNotReopenOnStaleProcessing(){var failed=new RefundResult(request("RF-1"),Status.FAILED_FINAL,null);assertSame(failed,RefundResult.reconcile(failed,new RefundResult(request("RF-1"),Status.PROCESSING,null)));}
    @Test void failedFinalLearnsReceiptAndRejectsLaterDifferentReceipt(){
        var initial=new RefundResult(request("RF-1"),Status.FAILED_FINAL,null);
        var learned=RefundResult.reconcile(initial,new RefundResult(request("RF-1"),Status.FAILED_FINAL,"RECEIPT-A"));
        assertEquals(Status.FAILED_FINAL,learned.status());assertEquals("RECEIPT-A",learned.channelRefundNo());
        assertThrows(IllegalStateException.class,()->RefundResult.reconcile(learned,new RefundResult(request("RF-1"),Status.FAILED_FINAL,"RECEIPT-B")));
    }
    @Test void processingLearnsReceiptFromUnknownAndRejectsConflictingSuccess(){
        var initial=new RefundResult(request("RF-1"),Status.PROCESSING,null);
        var learned=RefundResult.reconcile(initial,new RefundResult(request("RF-1"),Status.UNKNOWN,"RECEIPT-A"));
        assertEquals(Status.PROCESSING,learned.status());assertEquals("RECEIPT-A",learned.channelRefundNo());
        assertThrows(IllegalStateException.class,()->RefundResult.reconcile(learned,new RefundResult(request("RF-1"),Status.SUCCESS,"RECEIPT-B")));
        assertEquals(Status.SUCCESS,RefundResult.reconcile(learned,new RefundResult(request("RF-1"),Status.SUCCESS,"RECEIPT-A")).status());
    }
    @Test void failedFinalCanLearnReceiptWithoutReopeningOnProcessing(){
        var initial=new RefundResult(request("RF-1"),Status.FAILED_FINAL,null);
        var learned=RefundResult.reconcile(initial,new RefundResult(request("RF-1"),Status.PROCESSING,"RECEIPT-A"));
        assertEquals(Status.FAILED_FINAL,learned.status());assertEquals("RECEIPT-A",learned.channelRefundNo());
        assertThrows(IllegalStateException.class,()->RefundResult.reconcile(learned,new RefundResult(request("RF-1"),Status.UNKNOWN,"RECEIPT-B")));
    }
    @Test void successWithoutChannelReceiptIsNotAccepted(){assertThrows(IllegalArgumentException.class,()->new RefundResult(request("RF-1"),Status.SUCCESS,null));}
    @Test void unsupportedGatewayIsNotFakeRefundFailure(){IPayGateway g=new IPayGateway(){public PayLaunch launch(GasPayTxn t,GasBuyerMerchant m,GasOrder o){return null;}public PayQueryResult query(GasBuyerMerchant m,String n){return null;}};assertThrows(UnsupportedOperationException.class,()->g.refund(merchant(),request("RF-1")));assertThrows(UnsupportedOperationException.class,()->g.queryRefund(merchant(),request("RF-1")));}
    @Test void productionRouterNeverFallsBackToMock(){var r=new PayGatewayRouter();var mock=new MockPayGateway();ReflectionTestUtils.setField(r,"mockMode",false);ReflectionTestUtils.setField(r,"mockPayGateway",mock);ReflectionTestUtils.setField(r,"lakalaPayGateway",mock);assertThrows(ServiceException.class,()->r.route(merchant()));}
    @Test void springCanStillConstructTheDefaultMockWithoutExtraDependencies(){try(var c=new org.springframework.context.annotation.AnnotationConfigApplicationContext(MockPayGateway.class)){assertEquals(Status.PROCESSING,c.getBean(MockPayGateway.class).refund(merchant(),request("RF-1")).status());}}
    @Test void mockRoutingAndExistingPaymentLaunchRemainAvailable(){var r=new PayGatewayRouter();var g=new MockPayGateway();ReflectionTestUtils.setField(r,"mockMode",true);ReflectionTestUtils.setField(r,"mockPayGateway",g);assertSame(g,r.route(merchant()));var t=new GasPayTxn();t.setOutTradeNo("PAY-1");assertEquals("/api/pay/mock/cashier?outTradeNo=PAY-1",g.launch(t,merchant(),new GasOrder()).getPayUrl());}
}
