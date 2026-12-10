package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.h5.H5User;
import com.gas.gas.identity.H5Identity.Principal;
import com.gas.gas.mapper.*;
import com.gas.gas.service.*;
import com.gas.gas.service.impl.H5StaffServiceImpl;

/** Pure orchestration tests, no Spring context or database. Not transaction/concurrency evidence. */
class GasM3VerificationUnitTest
{
    final H5User user = H5User.identity(new Principal(21, 3, 7L, 31L, H5User.ROLE_STAFF, true, "unit"));
    final String raw = "a".repeat(32);
    H5StaffServiceImpl service;
    IGasShiftService shifts;
    IInventoryService inventory;
    IGasConfigService config;
    GasOrderMapper orders;
    GasOrderLogMapper logs;
    GasDynamicTokenMapper tokens;
    GasRedeemVerificationMapper contexts;
    GasOrder order;
    GasShift shift;
    GasDynamicToken dynamic;
    Map<String,GasRedeemVerification> saved;

    @BeforeEach void setup()
    {
        service = new H5StaffServiceImpl();
        shifts=mock(IGasShiftService.class); inventory=mock(IInventoryService.class); config=mock(IGasConfigService.class);
        orders=mock(GasOrderMapper.class); logs=mock(GasOrderLogMapper.class);
        tokens=mock(GasDynamicTokenMapper.class); contexts=mock(GasRedeemVerificationMapper.class);
        ReflectionTestUtils.setField(service,"shiftService",shifts);
        ReflectionTestUtils.setField(service,"inventoryService",inventory);
        ReflectionTestUtils.setField(service,"configService",config);
        ReflectionTestUtils.setField(service,"orderMapper",orders);
        ReflectionTestUtils.setField(service,"orderLogMapper",logs);
        ReflectionTestUtils.setField(service,"tokenMapper",tokens);
        ReflectionTestUtils.setField(service,"verifications",contexts);
        shift=new GasShift(); shift.setShiftId(41L); shift.setStationId(31L); shift.setH5MemberId(21L); shift.setH5BindingId(7L); shift.setH5AuthVersion(3L); shift.setStaffName("unit");
        when(shifts.selectActiveByStation(31L)).thenReturn(shift);
        when(shifts.requireOwnActiveShift(any(),eq(41L))).thenReturn(shift);
        order=new GasOrder(); order.setOrderId(51L); order.setOrderNo("M3-UNIT-ORDER");
        order.setStationId(31L); order.setStatus("PAID"); order.setGasType("CNG"); order.setEstVolume(new BigDecimal("80"));
        when(orders.hasRedemptionEvidence(order)).thenReturn(true);
        when(orders.selectOrderByIdForUpdate(51L)).thenReturn(order);
        when(orders.selectOrderByNoForUpdate(order.getOrderNo())).thenReturn(order);
        when(orders.selectOrderById(51L)).thenReturn(order);
        when(orders.completeH5Order(eq(51L),any(),eq(41L),eq(21L),eq("unit"))).thenAnswer(call -> {
            order.setStatus("COMPLETED"); order.setActualVolume(call.getArgument(1));
            order.setCompletedShiftId(41L); order.setRedeemH5MemberId(21L); return 1;
        });
        dynamic=new GasDynamicToken(); dynamic.setTokenId(61L); dynamic.setRefId(51L); dynamic.setToken(raw);
        when(tokens.selectValidByToken(eq(raw),eq("REDEEM"),any())).thenReturn(dynamic);
        when(tokens.markUsed(61L)).thenReturn(1);
        when(config.selectConfigValue("redeem.verification.minutes","30")).thenReturn("30");
        when(logs.insertLog(any())).thenReturn(1);
        when(contexts.logWatermark(51L)).thenReturn(71L);
        saved=new LinkedHashMap<>();
        when(contexts.find(anyString())).thenAnswer(call -> saved.get(call.getArgument(0)));
        when(contexts.lock(anyString())).thenAnswer(call -> saved.get(call.getArgument(0)));
        when(contexts.byDigest(anyString())).thenAnswer(call -> saved.values().stream()
                .filter(c -> c.getTokenDigest().equals(call.getArgument(0))).findFirst().orElse(null));
        when(contexts.insert(any())).thenAnswer(call -> { GasRedeemVerification c=call.getArgument(0); saved.put(c.getVerificationId(),c); return 1; });
        when(contexts.complete(anyString(),any())).thenAnswer(call -> {
            GasRedeemVerification c=saved.get(call.getArgument(0)); c.setVerificationStatus("COMPLETED");
            c.setActualVolume(call.getArgument(1)); c.setCompletedAt(new Date()); return 1;
        });
    }
    GasRedeemVerification inspect()
    {
        var view=service.inspectRedeemToken(user,raw);
        return saved.get(view.get("verificationId"));
    }
    @Test void inspectionConsumesShortCodeWithoutCompletingOrDeducting()
    {
        GasRedeemVerification c=inspect();
        assertEquals(30*60_000L,c.getExpiresAt().getTime()-c.getVerifiedAt().getTime());
        assertEquals(71L,c.getStateLogId()); assertNotEquals(raw,c.getTokenDigest());
        assertEquals("PAID",order.getStatus()); verify(tokens).markUsed(61L);
        verifyNoInteractions(inventory); verify(orders,never()).completeH5Order(any(),any(),any(),any(),any());
    }
    @Test void inspectionReplayAndRecoveryHydrateDisplayWithoutExpandingOrderLocks()
    {
        GasOrder display = new GasOrder();
        org.springframework.beans.BeanUtils.copyProperties(order, display);
        display.setStationName("unit站"); display.setMemberPhone("13812345678");
        when(orders.selectOrderById(51L)).thenReturn(display);
        var first = service.inspectRedeemToken(user,raw);
        var c = saved.get(first.get("verificationId"));
        when(contexts.latestH5(51L,21L,41L,7L,3L)).thenReturn(c);
        for (var view : List.of(first, service.inspectRedeemToken(user,raw),
                service.recoverRedeemVerification(user,order.getOrderNo()))) {
            assertEquals("unit站",view.get("stationName"));
            assertEquals("138****5678",view.get("memberPhone"));
        }
        assertNull(order.getStationName()); assertNull(order.getMemberPhone());
        verifyNoInteractions(inventory);
    }
    @Test void sameCodeReplayRestoresSameDeadlineWithoutConsumingAgain()
    {
        var c=inspect(); long deadline=c.getExpiresAt().getTime();
        assertEquals(c.getVerificationId(),service.inspectRedeemToken(user,raw).get("verificationId"));
        assertEquals(deadline,c.getExpiresAt().getTime()); verify(contexts,times(1)).insert(any()); verify(tokens,times(1)).markUsed(any());
    }
    @Test void completionDoesNotConsultExpiredOriginalCodeAndOnlyConsumesOnce()
    {
        var c=inspect(); clearInvocations(tokens);
        when(tokens.selectValidByToken(any(),any(),any())).thenReturn(null);
        assertEquals("COMPLETED",service.redeem(user,c.getVerificationId(),41L,new BigDecimal("120")).getStatus());
        assertEquals("COMPLETED",service.redeem(user,c.getVerificationId(),41L,new BigDecimal("120.00")).getStatus());
        verify(inventory,times(1)).consume(eq(51L),eq(31L),eq("CNG"),eq(new BigDecimal("120")),eq(new BigDecimal("80")),anyString());
        verifyNoInteractions(tokens);
        assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,new BigDecimal("121")));
    }
    @Test void originalShortCodeCannotBypassInspection()
    {
        assertThrows(ServiceException.class,()->service.redeem(user,raw,41L,BigDecimal.ONE));
        verifyNoInteractions(inventory,tokens);
    }
    @Test void expiredUninspectedShortCodeIsRejected()
    {
        when(tokens.selectValidByToken(any(),any(),any())).thenReturn(null);
        assertThrows(ServiceException.class,()->service.inspectRedeemToken(user,raw));
        verify(contexts,never()).insert(any()); verifyNoInteractions(inventory);
    }
    @Test void expiredVerificationIsRejectedForCompletionAndRestore()
    {
        var c=inspect(); c.setExpiresAt(new Date(0));
        when(contexts.latestH5(51L,21L,41L,7L,3L)).thenReturn(c);
        assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,BigDecimal.ONE));
        assertThrows(ServiceException.class,()->service.recoverRedeemVerification(user,order.getOrderNo()));
        verifyNoInteractions(inventory);
    }
    @Test void pageRecoveryKeepsOriginalDeadlineAndDoesNotConsumeCode()
    {
        var c=inspect(); when(contexts.latestH5(51L,21L,41L,7L,3L)).thenReturn(c);
        long deadline=c.getExpiresAt().getTime(); clearInvocations(tokens);
        assertEquals(deadline,service.recoverRedeemVerification(user,order.getOrderNo()).get("expiresAtMillis"));
        verifyNoInteractions(tokens,inventory);
    }
    @Test void refundRoundTripToPaidDoesNotReviveOldVerification()
    {
        var c=inspect(); when(contexts.invalidatingTransitions(51L,71L)).thenReturn(1);
        assertEquals("PAID",order.getStatus());
        assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,BigDecimal.ONE));
        verifyNoInteractions(inventory);
    }
    @Test void crossStationAndDifferentEmployeeCannotUseContext()
    {
        var c=inspect(); order.setStationId(99L);
        assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,BigDecimal.ONE));
        order.setStationId(31L);
        H5User other=H5User.identity(new Principal(22, 3, 8L, 31L, H5User.ROLE_STAFF, true, "other"));
        assertThrows(ServiceException.class,()->service.redeem(other,c.getVerificationId(),41L,BigDecimal.ONE));
        verifyNoInteractions(inventory);
    }
    @Test void shiftChangeAndLiveIdentityRejectionStopCompletion()
    {
        var c=inspect(); c.setShiftId(42L);
        assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,BigDecimal.ONE));
        when(shifts.requireOwnActiveShift(user,41L)).thenThrow(new ServiceException("班次已结束或员工已停用"));
        assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,BigDecimal.ONE));
        verifyNoInteractions(inventory);
    }
    @Test void invalidatedOrNonPaidOrderCannotComplete()
    {
        var c=inspect(); c.setVerificationStatus("INVALIDATED");
        assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,BigDecimal.ONE));
        c.setVerificationStatus("ACTIVE");
        for(String status:List.of("REFUNDING","REFUNDED","CLOSED","WAIT_PAY")) {
            order.setStatus(status);
            assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,BigDecimal.ONE));
        }
        verifyNoInteractions(inventory);
    }
    @Test void invalidConfigAndRevokedTokenDoNotInsertContext()
    {
        for(String value:List.of("0","121","bad")) {
            when(config.selectConfigValue(anyString(),anyString())).thenReturn(value);
            assertThrows(ServiceException.class,()->service.inspectRedeemToken(user,raw));
        }
        when(config.selectConfigValue(anyString(),anyString())).thenReturn("30");
        when(tokens.markUsed(61L)).thenReturn(0);
        assertThrows(ServiceException.class,()->service.inspectRedeemToken(user,raw));
        verify(contexts,never()).insert(any()); verifyNoInteractions(inventory);
    }
    @Test void invalidQuantitiesAreRejectedBeforeContextWrites()
    {
        var c=inspect();
        for(BigDecimal qty:List.of(BigDecimal.ZERO,new BigDecimal("-1"),new BigDecimal("1.001"),new BigDecimal("1000000000000")))
            assertThrows(ServiceException.class,()->service.redeem(user,c.getVerificationId(),41L,qty));
        verify(contexts,never()).complete(any(),any()); verifyNoInteractions(inventory);
    }
}
