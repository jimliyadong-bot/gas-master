package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.pay.*;
import com.ruoyi.gas.service.impl.*;
import com.ruoyi.gas.service.impl.RefundDispatchTransactions.*;
import com.ruoyi.gas.service.impl.RefundSettlementService.Outcome;

/** Pure orchestration and metadata checks. No actual transactions, bank calls, sleeps or database. */
class GasM4RefundDispatchTest {
    final RefundDispatchTransactions metadata=mock(RefundDispatchTransactions.class);
    final RefundSettlementService settlement=mock(RefundSettlementService.class);
    final IPayGateway gateway=mock(IPayGateway.class);
    final RefundDispatcher dispatcher=new RefundDispatcher(metadata,settlement);
    final RefundRequest request=new RefundRequest("RF-1",1,2,3,"M-3","PAY-1","CH-1",8800,8800,"CNY","退款");
    final GasBuyerMerchant merchant=new GasBuyerMerchant();
    final Claim first=new Claim(9,"b".repeat(32),true,false);
    final Claim retry=new Claim(9,"b".repeat(32),false,false);
    final NetworkPlan plan=new NetworkPlan(request,merchant,gateway);
    @BeforeEach void setup(){TransactionSynchronizationManager.clear();when(metadata.claim(9)).thenReturn(first);when(metadata.network(any(),anyBoolean())).thenReturn(plan);when(settlement.observe(eq(9L),any())).thenReturn(Outcome.PROCESSING);}
    @AfterEach void clear(){TransactionSynchronizationManager.clear();}
    RefundResult result(RefundResult.Status status){return new RefundResult(request,status,status==RefundResult.Status.SUCCESS?"RECEIPT":null);}
    @Test void outerTransactionRejectedBeforeAnyClaimOrNetwork(){TransactionSynchronizationManager.setActualTransactionActive(true);assertThrows(IllegalStateException.class,()->dispatcher.dispatch(9));verifyNoInteractions(metadata,gateway,settlement);}
    @Test void claimFailureCannotCallChannel(){when(metadata.claim(9)).thenThrow(new ServiceException("fixture commit failure"));assertThrows(ServiceException.class,()->dispatcher.dispatch(9));verifyNoInteractions(gateway,settlement);}
    @Test void skippedClaimHasNoSideEffects(){when(metadata.claim(9)).thenReturn(null);assertFalse(dispatcher.dispatch(9).claimed());verifyNoInteractions(gateway,settlement);verify(metadata,never()).finish(any(),any());}
    @Test void firstDispatchSubmitsAfterClaimAndRouteValidationWithoutTransaction(){when(gateway.refund(merchant,request)).thenAnswer(call->{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());return result(RefundResult.Status.PROCESSING);});assertEquals(Outcome.PROCESSING,dispatcher.dispatch(9).outcome());var sequence=inOrder(metadata,gateway,settlement);sequence.verify(metadata).claim(9);sequence.verify(metadata).network(first,false);sequence.verify(gateway).refund(merchant,request);sequence.verify(settlement).observe(eq(9L),any());sequence.verify(metadata).finish(first,null);verify(gateway,never()).queryRefund(any(),any());}
    @Test void retryQueriesBeforeAnythingElse(){when(metadata.claim(9)).thenReturn(retry);when(gateway.queryRefund(merchant,request)).thenReturn(result(RefundResult.Status.PROCESSING));dispatcher.dispatch(9);verify(gateway).queryRefund(merchant,request);verify(gateway,never()).refund(any(),any());}
    @Test void unknownRetryQueryMayResubmitOnlyTheSameRequestAfterFreshGuard(){when(metadata.claim(9)).thenReturn(retry);when(gateway.queryRefund(merchant,request)).thenReturn(result(RefundResult.Status.UNKNOWN));when(gateway.refund(merchant,request)).thenReturn(result(RefundResult.Status.PROCESSING));dispatcher.dispatch(9);var sequence=inOrder(metadata,gateway,settlement);sequence.verify(gateway).queryRefund(merchant,request);sequence.verify(settlement).observe(9,result(RefundResult.Status.UNKNOWN));sequence.verify(metadata).network(retry,true);sequence.verify(gateway).refund(merchant,request);}
    @Test void holdOrExpiredLeaseAfterUnknownQueryStopsResubmission(){when(metadata.claim(9)).thenReturn(retry);when(gateway.queryRefund(merchant,request)).thenReturn(result(RefundResult.Status.UNKNOWN));when(metadata.network(retry,true)).thenReturn(null);dispatcher.dispatch(9);verify(gateway,never()).refund(any(),any());}
    @Test void firstSubmitUnknownDoesNotImmediatelyResubmit(){when(gateway.refund(merchant,request)).thenReturn(result(RefundResult.Status.UNKNOWN));dispatcher.dispatch(9);verify(gateway,times(1)).refund(merchant,request);verify(metadata,never()).network(first,true);}
    @Test void storedTerminalOnlyRetriesLocalSettlement(){var local=new Claim(9,"b".repeat(32),false,true);when(metadata.claim(9)).thenReturn(local);when(settlement.settle(9)).thenReturn(Outcome.SUCCESS);assertEquals(Outcome.SUCCESS,dispatcher.dispatch(9).outcome());verifyNoInteractions(gateway);verify(metadata,never()).network(any(),anyBoolean());}
    @Test void observationCompletesBeforeLocalSettlement(){var success=result(RefundResult.Status.SUCCESS);when(gateway.refund(merchant,request)).thenReturn(success);when(settlement.observe(9,success)).thenReturn(Outcome.READY);when(settlement.settle(9)).thenReturn(Outcome.SUCCESS);assertEquals(Outcome.SUCCESS,dispatcher.dispatch(9).outcome());var sequence=inOrder(settlement);sequence.verify(settlement).observe(9,success);sequence.verify(settlement).settle(9);}
    @Test void localSettlementFailureDoesNotRefundAgain(){when(gateway.refund(merchant,request)).thenReturn(result(RefundResult.Status.SUCCESS));when(settlement.observe(eq(9L),any())).thenReturn(Outcome.READY);when(settlement.settle(9)).thenThrow(new ServiceException("fixture stock failure"));assertEquals(Failure.LOCAL_SETTLEMENT_RETRY,dispatcher.dispatch(9).failure());verify(gateway,times(1)).refund(merchant,request);verify(metadata).finish(first,Failure.LOCAL_SETTLEMENT_RETRY);}
    @Test void timeoutIsNotManufacturedFinalFailure(){when(gateway.refund(merchant,request)).thenThrow(new IllegalStateException("fixture transport unknown"));assertEquals(Failure.TRANSPORT_UNCERTAIN,dispatcher.dispatch(9).failure());verifyNoInteractions(settlement);verify(metadata).finish(first,Failure.TRANSPORT_UNCERTAIN);}
    @Test void unsupportedChannelNeverRestoresPaid(){when(gateway.refund(merchant,request)).thenThrow(new UnsupportedOperationException("fixture unsupported"));assertEquals(Failure.UNSUPPORTED_CHANNEL,dispatcher.dispatch(9).failure());verifyNoInteractions(settlement);}
    @Test void missingResponseCannotBeObserved(){when(gateway.refund(merchant,request)).thenReturn(null);assertEquals(Failure.INVALID_CHANNEL_RESULT,dispatcher.dispatch(9).failure());verifyNoInteractions(settlement);}
    @Test void unrelatedResponseCannotBeObserved(){var other=new RefundRequest("RF-OTHER",1,2,3,"M-3","PAY-1","CH-1",8800,8800,"CNY","退款");when(gateway.refund(merchant,request)).thenReturn(new RefundResult(other,RefundResult.Status.SUCCESS,"RECEIPT"));assertEquals(Failure.INVALID_CHANNEL_RESULT,dispatcher.dispatch(9).failure());verifyNoInteractions(settlement);}
    @Test void queryTransportFailureDoesNotAuthorizeResubmission(){when(metadata.claim(9)).thenReturn(retry);when(gateway.queryRefund(merchant,request)).thenThrow(new IllegalStateException("fixture query timeout"));assertEquals(Failure.TRANSPORT_UNCERTAIN,dispatcher.dispatch(9).failure());verify(gateway,never()).refund(any(),any());verifyNoInteractions(settlement);}
    @Test void observationCommitFailureCannotEnterLocalSettlement(){when(gateway.refund(merchant,request)).thenReturn(result(RefundResult.Status.SUCCESS));when(settlement.observe(eq(9L),any())).thenThrow(new ServiceException("fixture observation commit failure"));assertEquals(Failure.LOCAL_SETTLEMENT_RETRY,dispatcher.dispatch(9).failure());verify(settlement,never()).settle(anyLong());verify(gateway,times(1)).refund(merchant,request);}
    @Test void routeFailureIsRecordedWithoutChannelCall(){when(metadata.network(first,false)).thenThrow(new ServiceException("fixture changed route"));assertEquals(Failure.ROUTE_UNAVAILABLE,dispatcher.dispatch(9).failure());verifyNoInteractions(gateway,settlement);}
    @Test void businessConflictStopsWithoutLocalSettlement(){when(gateway.refund(merchant,request)).thenReturn(result(RefundResult.Status.SUCCESS));when(settlement.observe(eq(9L),any())).thenReturn(Outcome.HELD);assertEquals(Outcome.HELD,dispatcher.dispatch(9).outcome());verify(settlement,never()).settle(anyLong());}
    @Test void failureRecordingErrorIsNotPretendedDurable(){when(gateway.refund(merchant,request)).thenThrow(new IllegalStateException("fixture transport"));doThrow(new ServiceException("fixture db down")).when(metadata).finish(first,Failure.TRANSPORT_UNCERTAIN);assertThrows(ServiceException.class,()->dispatcher.dispatch(9));}

    class MetadataFixture {
        final GasRefundMapper refunds=mock(GasRefundMapper.class);final GasOrderMapper orders=mock(GasOrderMapper.class);
        final GasPayTxnMapper payments=mock(GasPayTxnMapper.class);final GasBuyerMerchantMapper merchants=mock(GasBuyerMerchantMapper.class);
        final GasRefund row=GasRefund.intent(request,"a".repeat(32),"CUSTOMER",30,30,10,20,"member:30");
        final GasOrder order=new GasOrder();final GasPayTxn payment=new GasPayTxn();final GasBuyerMerchant m=new GasBuyerMerchant();
        final MockPayGateway mockGateway=mock(MockPayGateway.class);final PayGatewayRouter router=new PayGatewayRouter();
        final RefundDispatchTransactions service=new RefundDispatchTransactions(refunds,orders,payments,merchants,router);
        MetadataFixture(){
            TransactionSynchronizationManager.setActualTransactionActive(true);TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            row.setRefundId(9L);row.setLeaseToken(first.token());row.setLeaseUntil(LocalDateTime.of(2099,1,1,0,0));when(refunds.find(9)).thenReturn(row);when(refunds.lock(9)).thenReturn(row);
            order.setOrderId(1L);order.setMemberId(30L);order.setBuyerId(10L);order.setStationId(20L);order.setMerchantId(3L);order.setStatus("REFUNDING");order.setPayAmount(new BigDecimal("88.00"));order.setRefundedAmount(BigDecimal.ZERO);when(orders.selectOrderByIdForUpdate(1L)).thenReturn(order);
            m.setMerchantId(3L);m.setBuyerId(10L);m.setMerchantNo("M-3");m.setChannel("LAKALA");when(merchants.selectMerchantById(3L)).thenReturn(m);
            payment.setOrderId(1L);payment.setMerchantId(3L);payment.setOutTradeNo("PAY-1");payment.setChannelTradeNo("CH-1");payment.setAmount(new BigDecimal("88.00"));PaymentRouteSnapshot.capture(payment,m,"MOCK");payment.setTxnId(2L);payment.setStatus("SUCCESS");when(payments.selectTxnsByOrderId(1L)).thenReturn(List.of(payment));
            ReflectionTestUtils.setField(router,"mockMode",true);ReflectionTestUtils.setField(router,"mockPayGateway",mockGateway);
            when(refunds.claim(eq(9L),eq(0L),anyString())).thenReturn(1);when(refunds.liveLease(9,first.token())).thenReturn(1);when(refunds.releaseLease(eq(9L),eq(first.token()),nullable(String.class))).thenReturn(1);
            when(refunds.appendEvent(anyString(),eq(9L),eq(1L),anyString(),nullable(String.class),nullable(String.class),nullable(String.class))).thenReturn(1);
        }
    }
    @Test void claimGeneratesFreshTokenAndFirstAttemptOnlyAtCountZero(){var f=new MetadataFixture();f.row.setLeaseToken(null);f.row.setLeaseUntil(null);Claim c=f.service.claim(9);assertTrue(c.firstDispatch());assertTrue(c.token().matches("[0-9a-f]{32}"));assertNotEquals(first.token(),c.token());f.row.setDispatchCount(1L);assertFalse(f.service.claim(9).firstDispatch());verifyNoInteractions(f.mockGateway);}
    @Test void zeroClaimNeverProducesAPlan(){var f=new MetadataFixture();when(f.refunds.claim(eq(9L),eq(0L),anyString())).thenReturn(0);assertNull(f.service.claim(9));}
    @Test void channelFinalOrUnexpectedOrderGoesOnlyToLocalInspection(){var f=new MetadataFixture();f.row.setChannelStatus("SUCCESS");f.row.setChannelRefundNo("RECEIPT");assertTrue(f.service.claim(9).localOnly());f.row.setChannelStatus("UNKNOWN");f.row.setChannelRefundNo(null);f.order.setStatus("PAID");assertTrue(f.service.claim(9).localOnly());verifyNoInteractions(f.payments,f.merchants);}
    @Test void everyNetworkPlanIsBoundToFreshOriginalPaymentRoute(){var f=new MetadataFixture();assertEquals(request,f.service.network(first,false).request());verify(f.merchants).selectMerchantById(3L);verify(f.merchants,never()).selectMerchantByBuyerId(any());verifyNoInteractions(f.mockGateway);}
    @Test void changedModeIsRejectedOnLaterRpc(){var f=new MetadataFixture();assertNotNull(f.service.network(first,false));ReflectionTestUtils.setField(f.router,"mockMode",false);assertThrows(ServiceException.class,()->f.service.network(first,true));verifyNoInteractions(f.mockGateway);}
    @Test void changedRequestFactsAreRejectedBeforeNetwork(){var f=new MetadataFixture();f.payment.setAmount(new BigDecimal("89.00"));assertThrows(ServiceException.class,()->f.service.network(first,false));verifyNoInteractions(f.mockGateway);}
    @Test void expiredOrReplacedLeaseCannotAuthorizeRpc(){var f=new MetadataFixture();when(f.refunds.liveLease(9,first.token())).thenReturn(0);assertNull(f.service.network(first,false));f.row.setLeaseToken("c".repeat(32));assertNull(f.service.network(first,false));verifyNoInteractions(f.payments,f.merchants,f.mockGateway);}
    @Test void heldOrAcceptedEvidenceBlocksUnknownResubmission(){var f=new MetadataFixture();f.row.setReviewRequired(1);assertNull(f.service.network(first,false));f.row.setReviewRequired(0);f.row.setChannelStatus("PROCESSING");assertNull(f.service.network(first,true));verifyNoInteractions(f.mockGateway);}
    @Test void staleWorkerCannotReleaseOrRecordFailureOverNewLease(){var f=new MetadataFixture();f.row.setLeaseToken("c".repeat(32));f.service.finish(first,Failure.TRANSPORT_UNCERTAIN);verify(f.refunds,never()).releaseLease(anyLong(),anyString(),any());verify(f.refunds,never()).appendEvent(any(),anyLong(),anyLong(),any(),any(),any(),any());}
    @Test void ownedFailureStoresOnlyFixedCategoryAndReleasesOwnLease(){var f=new MetadataFixture();f.service.finish(first,Failure.TRANSPORT_UNCERTAIN);verify(f.refunds).appendEvent(anyString(),eq(9L),eq(1L),eq("TRANSPORT"),isNull(),isNull(),eq("TRANSPORT_UNCERTAIN"));verify(f.refunds).releaseLease(9,first.token(),"TRANSPORT_UNCERTAIN");}
    @Test void terminalMetadataNeverReleasesAgain(){var f=new MetadataFixture();f.row.setStatus("SUCCESS");f.service.finish(first,null);verify(f.refunds,never()).releaseLease(anyLong(),anyString(),any());}
}
