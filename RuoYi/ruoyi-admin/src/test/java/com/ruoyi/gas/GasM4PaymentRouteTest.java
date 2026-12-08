package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.h5.H5User;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.pay.*;
import com.ruoyi.gas.service.impl.H5OrderServiceImpl;

/** Pure route/launch orchestration and XML parsing, no database or real channel. */
class GasM4PaymentRouteTest {
    GasBuyerMerchant merchant(){var m=new GasBuyerMerchant();m.setMerchantId(3L);m.setMerchantNo("M-3");m.setChannel("LAKALA");m.setStatus("0");return m;}
    GasPayTxn txn(){var t=new GasPayTxn();t.setMerchantId(3L);t.setOrderId(1L);t.setOutTradeNo("PAY-1");t.setAmount(new BigDecimal("88.00"));return t;}
    GasPayTxn captured(){var t=txn();PaymentRouteSnapshot.capture(t,merchant(),"MOCK");return t;}
    PayGatewayRouter router(MockPayGateway mock){var r=new PayGatewayRouter();ReflectionTestUtils.setField(r,"mockMode",true);ReflectionTestUtils.setField(r,"mockPayGateway",mock);return r;}
    @Test void firstLaunchCapturesIdentityCurrencyAndMode(){var t=captured();assertEquals("M-3",t.getMerchantNoSnapshot());assertEquals("LAKALA",t.getMerchantChannelSnapshot());assertEquals("CNY",t.getCurrencySnapshot());assertEquals("MOCK",t.getGatewayModeSnapshot());}
    @Test void snapshotIsAValueNotALiveMerchantReference(){var m=merchant();var t=txn();PaymentRouteSnapshot.capture(t,m,"MOCK");m.setMerchantNo("CHANGED");assertEquals("M-3",t.getMerchantNoSnapshot());assertThrows(ServiceException.class,()->PaymentRouteSnapshot.requireMatches(t,m,"MOCK"));}
    @Test void historicalRowCannotBeBackfilled(){var t=txn();t.setTxnId(9L);assertThrows(ServiceException.class,()->PaymentRouteSnapshot.capture(t,merchant(),"MOCK"));assertNull(t.getMerchantNoSnapshot());}
    @Test void existingSnapshotCannotBeOverwritten(){var t=captured();assertThrows(ServiceException.class,()->PaymentRouteSnapshot.capture(t,merchant(),"REAL"));assertEquals("MOCK",t.getGatewayModeSnapshot());}
    @Test void partialSnapshotsCannotBeCompletedByGuessing(){var t=txn();t.setCurrencySnapshot("CNY");assertThrows(ServiceException.class,()->PaymentRouteSnapshot.capture(t,merchant(),"MOCK"));assertThrows(ServiceException.class,()->PaymentRouteSnapshot.requireMatches(t,merchant(),"MOCK"));}
    @Test void missingHistoricalEvidenceBlocksEvenMatchingCurrentMerchant(){assertThrows(ServiceException.class,()->PaymentRouteSnapshot.requireMatches(txn(),merchant(),"MOCK"));}
    @Test void merchantIdCannotRedirectOriginalPayment(){var m=merchant();m.setMerchantId(4L);assertThrows(ServiceException.class,()->PaymentRouteSnapshot.requireMatches(captured(),m,"MOCK"));}
    @Test void providerChannelCannotChangeUnderSameMerchantId(){var m=merchant();m.setChannel("OTHER");assertThrows(ServiceException.class,()->PaymentRouteSnapshot.requireMatches(captured(),m,"MOCK"));}
    @Test void mockPaymentCannotReachRealMode(){assertThrows(ServiceException.class,()->PaymentRouteSnapshot.requireMatches(captured(),merchant(),"REAL"));}
    @Test void realPaymentCannotFallBackToMock(){var t=txn();PaymentRouteSnapshot.capture(t,merchant(),"REAL");assertThrows(ServiceException.class,()->PaymentRouteSnapshot.requireMatches(t,merchant(),"MOCK"));}
    @Test void credentialsMayRotateWithoutChangingFinancialIdentity(){var m=merchant();m.setSecretRef("test-reference-not-a-secret");assertDoesNotThrow(()->PaymentRouteSnapshot.requireMatches(captured(),m,"MOCK"));}
    @Test void currencyAndUnknownModeFailClosed(){var t=captured();t.setCurrencySnapshot("USD");assertThrows(ServiceException.class,()->PaymentRouteSnapshot.requireMatches(t,merchant(),"MOCK"));assertThrows(ServiceException.class,()->PaymentRouteSnapshot.capture(txn(),merchant(),"UNKNOWN"));}
    @Test void missingMerchantIdentityCannotCreateSnapshot(){var m=merchant();m.setMerchantNo(" ");var t=txn();assertThrows(ServiceException.class,()->PaymentRouteSnapshot.capture(t,m,"MOCK"));assertNull(t.getCurrencySnapshot());}
    @Test void routeChecksSnapshotBeforeReturningAGateway(){var g=mock(MockPayGateway.class);var r=router(g);assertSame(g,r.routeForPayment(captured(),merchant()));assertThrows(ServiceException.class,()->r.routeForPayment(txn(),merchant()));verifyNoInteractions(g);}
    @Test void realRouteStillRequiresConfiguredRealAdapter(){var r=new PayGatewayRouter();var t=txn();PaymentRouteSnapshot.capture(t,merchant(),"REAL");assertThrows(ServiceException.class,()->r.routeForPayment(t,merchant()));}

    @Test void refundRequestUsesSuccessfulOriginalTransactionAndActualPayment(){
        var t=captured();t.setTxnId(9L);t.setStatus("SUCCESS");t.setChannelTradeNo("ORIGINAL-CHANNEL-TXN");
        var r=PaymentRouteSnapshot.refundRequest(t,merchant(),"MOCK","REFUND-1","退款");
        assertEquals(9L,r.txnId());assertEquals(1L,r.orderId());assertEquals("PAY-1",r.outTradeNo());
        assertEquals("ORIGINAL-CHANNEL-TXN",r.channelTradeNo());assertEquals(8800,r.paidAmountFen());
        assertEquals(r.paidAmountFen(),r.refundAmountFen());assertEquals("CNY",r.currency());
    }
    @Test void refundRequestCannotUseUnpaidOrNonpersistedTransaction(){
        var t=captured();t.setTxnId(9L);t.setStatus("PAYING");
        assertThrows(ServiceException.class,()->PaymentRouteSnapshot.refundRequest(t,merchant(),"MOCK","REFUND-1","退款"));
        t.setStatus("SUCCESS");t.setTxnId(null);
        assertThrows(ServiceException.class,()->PaymentRouteSnapshot.refundRequest(t,merchant(),"MOCK","REFUND-1","退款"));
    }
    @Test void successfulLegacyPaymentStillCannotGuessRefundRoute(){var t=txn();t.setTxnId(9L);t.setStatus("SUCCESS");assertThrows(ServiceException.class,()->PaymentRouteSnapshot.refundRequest(t,merchant(),"MOCK","REFUND-1","退款"));}
    @Test void refundRequestRejectsFractionalFenRatherThanRounding(){var t=captured();t.setTxnId(9L);t.setStatus("SUCCESS");t.setAmount(new BigDecimal("88.001"));assertThrows(IllegalArgumentException.class,()->PaymentRouteSnapshot.refundRequest(t,merchant(),"MOCK","REFUND-1","退款"));}

    private class LaunchFixture {
        final H5OrderServiceImpl service=new H5OrderServiceImpl();
        final GasPayTxnMapper txns=mock(GasPayTxnMapper.class);
        final GasBuyerMerchant m=merchant();
        final MockPayGateway gateway=mock(MockPayGateway.class);
        final AtomicBoolean inside=new AtomicBoolean();
        LaunchFixture(){
            var orders=mock(GasOrderMapper.class);var members=mock(GasMemberMapper.class);var merchants=mock(GasBuyerMerchantMapper.class);
            var member=new GasMember();member.setStatus("0");member.setPhone("test-bound-phone");when(members.selectMemberById(30L)).thenReturn(member);
            var order=new GasOrder();order.setOrderId(1L);order.setOrderNo("ORDER-1");order.setMemberId(30L);order.setBuyerId(10L);order.setStatus("WAIT_PAY");order.setPayAmount(new BigDecimal("88.00"));
            when(orders.selectOrderByNoForUpdate("ORDER-1")).thenReturn(order);when(merchants.selectMerchantByBuyerId(10L)).thenReturn(m);
            var template=mock(TransactionTemplate.class);
            doAnswer(call->{inside.set(true);try{return ((org.springframework.transaction.support.TransactionCallback<?>)call.getArgument(0)).doInTransaction(new SimpleTransactionStatus());}finally{inside.set(false);}}).when(template).execute(any());
            when(txns.insertTxn(any())).thenAnswer(call->{assertTrue(inside.get());GasPayTxn t=call.getArgument(0);assertEquals("M-3",t.getMerchantNoSnapshot());assertEquals("MOCK",t.getGatewayModeSnapshot());t.setTxnId(9L);return 1;});
            when(gateway.launch(any(),any(),any())).thenAnswer(call->{assertFalse(inside.get());return new IPayGateway.PayLaunch("test-url",null);});
            ReflectionTestUtils.setField(service,"orderMapper",orders);ReflectionTestUtils.setField(service,"memberMapper",members);
            ReflectionTestUtils.setField(service,"merchantMapper",merchants);ReflectionTestUtils.setField(service,"txnMapper",txns);
            ReflectionTestUtils.setField(service,"transactionTemplate",template);ReflectionTestUtils.setField(service,"gatewayRouter",router(gateway));
        }
        Map<String,Object> pay(){return service.pay(H5User.member("test-openid",30L,true),"ORDER-1");}
    }
    @Test void servicePersistsSnapshotBeforeCallingGatewayOutsideTemplate(){var f=new LaunchFixture();assertEquals("test-url",f.pay().get("payUrl"));verify(f.txns).insertTxn(any());verify(f.gateway).launch(any(),any(),any());}
    @Test void serviceReplaysSamePaymentWithoutRewritingSnapshot(){var f=new LaunchFixture();var t=captured();t.setTxnId(9L);when(f.txns.selectPayingByOrderId(1L)).thenReturn(t);f.pay();verify(f.txns,never()).insertTxn(any());verify(f.gateway).launch(same(t),same(f.m),any());}
    @Test void serviceDoesNotLaunchLegacyPaymentWithoutEvidence(){var f=new LaunchFixture();var t=txn();t.setTxnId(9L);when(f.txns.selectPayingByOrderId(1L)).thenReturn(t);assertThrows(ServiceException.class,f::pay);verify(f.gateway,never()).launch(any(),any(),any());verify(f.txns,never()).insertTxn(any());}
    @Test void serviceDoesNotRedirectChangedMerchantOnReplay(){var f=new LaunchFixture();var t=captured();when(f.txns.selectPayingByOrderId(1L)).thenReturn(t);f.m.setMerchantNo("NEW-MERCHANT");assertThrows(ServiceException.class,f::pay);verify(f.gateway,never()).launch(any(),any(),any());}
    @Test void failedInsertCannotLaunchPayment(){var f=new LaunchFixture();doReturn(0).when(f.txns).insertTxn(any());assertThrows(ServiceException.class,f::pay);verify(f.gateway,never()).launch(any(),any(),any());}
    @Test void paymentXmlReadsAndInsertsSnapshotsButNeverUpdatesThem() throws Exception {
        var c=new Configuration();c.getTypeAliasRegistry().registerAlias("GasPayTxn",GasPayTxn.class);
        String resource="mapper/gas/GasPayTxnMapper.xml";
        try(var input=getClass().getClassLoader().getResourceAsStream(resource)){assertNotNull(input);new XMLMapperBuilder(input,c,resource,c.getSqlFragments()).parse();}
        String prefix=GasPayTxnMapper.class.getName()+".";
        for(String method:List.of("selectByOutTradeNo","selectPayingByOrderId","selectTxnsByOrderId","insertTxn")){
            String sql=c.getMappedStatement(prefix+method).getBoundSql(new GasPayTxn()).getSql();
            for(String column:List.of("merchant_no_snapshot","merchant_channel_snapshot","currency_snapshot","gateway_mode_snapshot"))assertTrue(sql.contains(column),method+":"+column);
        }
        for(String method:List.of("markSuccess","closePayingByOrderId"))assertFalse(c.getMappedStatement(prefix+method).getBoundSql(Map.of()).getSql().contains("_snapshot"));
        assertEquals(4,c.getResultMap(prefix+"GasPayTxnResult").getResultMappings().stream().filter(m->m.getProperty().endsWith("Snapshot")).count());
        assertNull(c.getEnvironment());
    }
}
