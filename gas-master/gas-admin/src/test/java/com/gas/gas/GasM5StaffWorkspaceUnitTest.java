package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.h5.H5User;
import com.gas.gas.mapper.*;
import com.gas.gas.service.IGasShiftService;
import com.gas.gas.service.impl.StaffWorkspaceService;

class GasM5StaffWorkspaceUnitTest {
    IGasShiftService auth=mock(IGasShiftService.class);
    GasShiftMapper totals=mock(GasShiftMapper.class);
    GasStaffWorkspaceMapper mapper=mock(GasStaffWorkspaceMapper.class);
    StaffWorkspaceService service=new StaffWorkspaceService(auth,totals,mapper);
    H5User user=H5User.identity(new com.gas.gas.identity.H5Identity.Principal(20, 4, 7L, 30L, H5User.ROLE_STAFF, true, "owned"));
    GasShift shift(boolean active) {
        var s=new GasShift();s.setShiftId(9007199254740993L);s.setStationId(30L);s.setH5MemberId(20L);s.setH5BindingId(7L);s.setH5AuthVersion(4L);
        s.setActiveFlag(active?1:null);s.setProxyCount(2);s.setRedeemCount(1);s.setCngVolume(new BigDecimal("120"));s.setLngVolume(BigDecimal.ZERO);s.setPayAmount(new BigDecimal("260"));return s;
    }
    @Test void freshGuardPrecedesEveryRead() {
        doThrow(new ServiceException("revoked")).when(auth).requireWorkUser(user,false);
        assertThrows(ServiceException.class,()->service.pending(user,"PAID",1));
        assertThrows(ServiceException.class,()->service.history(user,1));
        assertThrows(ServiceException.class,()->service.summary(user,1L));verifyNoInteractions(mapper,totals);
    }
    @Test void pendingRequiresOwnActiveStationShift() {
        assertThrows(ServiceException.class,()->service.pending(user,"PAID",1));
        var s=shift(true);s.setH5MemberId(21L);when(auth.selectActiveByStation(30L)).thenReturn(s);
        assertThrows(ServiceException.class,()->service.pending(user,"PAID",1));
        s.setH5MemberId(20L);s.setStationId(31L);assertThrows(ServiceException.class,()->service.pending(user,"PAID",1));
        s.setStationId(30L);s.setActiveFlag(null);assertThrows(ServiceException.class,()->service.pending(user,"PAID",1));verifyNoInteractions(mapper);
    }
    @Test void pendingProjectionHasNoCapabilitiesOrCustomerData() {
        when(auth.selectActiveByStation(30L)).thenReturn(shift(true));
        var order=new GasOrder();order.setOrderNo("OWN");order.setStatus("PAID");order.setEstVolume(new BigDecimal("80"));order.setMemberId(90L);
        when(mapper.pending(30L,"PAID",20)).thenReturn(List.of(order));when(mapper.pendingCount(30L,"PAID")).thenReturn(21L);
        var result=service.pending(user,"PAID",2);assertEquals(21,result.total());assertEquals(20,result.size());
        var tree=new ObjectMapper().valueToTree(result.rows().get(0));assertEquals(6,tree.size());assertEquals(0,new BigDecimal("80").compareTo(tree.path("estVolume").decimalValue()));
        for(String secret:List.of("memberId","phone","token","verificationId","orderId","requestKey"))assertFalse(tree.has(secret));
    }
    @Test void pagingAndStatusCannotInjectOrOverflow() {
        for(int page:List.of(0,-1,100001,Integer.MAX_VALUE)) {
            assertThrows(ServiceException.class,()->service.history(user,page));assertThrows(ServiceException.class,()->service.pending(user,"PAID",page));
        }
        for(String status:Arrays.asList(null,"COMPLETED","REFUNDED","PAID' or 1=1",""))assertThrows(ServiceException.class,()->service.pending(user,status,1));verifyNoInteractions(mapper);
    }
    @Test void historyIsOwnAndCurrentStationWithoutActiveShiftRequirement() {
        when(mapper.history(30L,20L,40)).thenReturn(List.of(shift(false)));when(mapper.historyCount(30L,20L)).thenReturn(41L);
        var page=service.history(user,3);assertEquals(41,page.total());assertEquals("9007199254740993",page.rows().get(0).shiftId());
        assertFalse(page.rows().get(0).active());verify(auth,never()).selectActiveByStation(any());verifyNoInteractions(totals);
    }
    @Test void foreignSummaryRejectedBeforeTotals() {
        assertThrows(ServiceException.class,()->service.summary(user,99L));verify(mapper).ownShift(30L,20L,99L);verifyNoInteractions(totals);
    }
    @Test void endedSummaryUsesSnapshotOnly() {
        var s=shift(false);s.setEndedBy("admin");s.setEndReason("<script>text</script>");when(mapper.ownShift(30L,20L,s.getShiftId())).thenReturn(s);
        var result=service.summary(user,s.getShiftId());assertEquals(new BigDecimal("260"),result.completedPayAmount());assertEquals(s.getEndReason(),result.endReason());verifyNoInteractions(totals);
    }
    @Test void activeSummaryComputesLiveUsingExistingHandoverDefinition() {
        var s=shift(true);when(mapper.ownShift(30L,20L,s.getShiftId())).thenReturn(s);var live=shift(true);live.setRedeemCount(3);
        when(totals.selectShiftSummary(s.getShiftId())).thenReturn(live);assertEquals(3,service.summary(user,s.getShiftId()).redeemCount());
    }
    @Test void invalidSummaryIdIsRejected() {
        for(Long id:Arrays.asList(null,0L,-1L))assertThrows(ServiceException.class,()->service.summary(user,id));verifyNoInteractions(mapper,totals);
    }
    @Test void existingShiftResponsesAlsoPreserveLargeIds() {
        var s=shift(true);s.setH5MemberId(9007199254740993L);var tree=new ObjectMapper().valueToTree(s);assertEquals("9007199254740993",tree.path("shiftId").asText());assertTrue(tree.path("shiftId").isTextual());assertTrue(tree.path("stationId").isTextual());assertEquals("9007199254740993",tree.path("h5MemberId").textValue());assertTrue(tree.path("userId").isNull());
    }
    @Test void queriesAllowLiveIdentityRowLock() {
        var annotation=StaffWorkspaceService.class.getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        assertFalse(annotation.readOnly());assertEquals(org.springframework.transaction.annotation.Isolation.READ_COMMITTED,annotation.isolation());
    }
}
