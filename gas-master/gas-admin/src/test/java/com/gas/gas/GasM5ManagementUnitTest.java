package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import java.math.BigDecimal;
import org.junit.jupiter.api.*;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.core.domain.entity.*;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.mapper.*;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.service.impl.*;
import com.gas.system.mapper.SysRoleMapper;
import com.gas.system.service.*;
import com.gas.web.controller.gas.*;

class GasM5ManagementUnitTest {
    ISysUserService users=mock(ISysUserService.class);ISysMenuService menus=mock(ISysMenuService.class);
    SysRoleMapper roles=mock(SysRoleMapper.class);GasStationMapper stations=mock(GasStationMapper.class);
    Subject subject=mock(Subject.class);SysUser user=new SysUser();
    GasStationAccess access=new GasStationAccess(users,roles,menus,stations);
    @BeforeEach void identity(){ThreadContext.bind(subject);when(subject.isAuthenticated()).thenReturn(true);user.setUserId(20L);user.setDeptId(30L);user.setStatus("0");user.setDelFlag("0");when(subject.getPrincipal()).thenReturn(user);when(users.selectUserById(20L)).thenReturn(user);var station=new GasStation();station.setStationId(40L);station.setDeptId(30L);when(stations.selectStationByDeptId(30L)).thenReturn(station);}
    @AfterEach void clear(){ThreadContext.unbindSubject();com.github.pagehelper.PageHelper.clearPage();}
    private SysRole role(long id,String scope,String...perms){var r=new SysRole();r.setRoleId(id);r.setStatus("0");r.setDelFlag("0");r.setDataScope(scope);when(menus.selectPermsByRoleId(id)).thenReturn(Set.of(perms));return r;}
    private void assigned(SysRole...items){when(roles.selectRolesByUserId(20L)).thenReturn(List.of(items));}
    @Test void masterDataOperationsUseTheScopeOfTheirOwnGrant() {
        assigned(role(1, "3", "gas:gun:edit", "gas:price:add", "gas:station:edit"), role(2, "1", "gas:station:list"));
        access.requireStation(40L, "gas:gun:edit");
        assertThrows(ServiceException.class, () -> access.requireStation(41L, "gas:gun:edit"));
        assertThrows(ServiceException.class, () -> access.requireStation(41L, "gas:price:add"));
        assertThrows(ServiceException.class, () -> access.requireGlobal("gas:station:edit"));
        access.requireGlobal("gas:station:list");
        assertFalse(access.allowsGlobal("gas:station:edit"));
        assertFalse(access.allowsGlobal("gas:station:remove"));
        assertTrue(access.allowsGlobal("gas:station:list"));
    }
    @Test void anonymousIsNeverUnrestricted(){when(subject.isAuthenticated()).thenReturn(false);assertThrows(ServiceException.class,()->access.scopedStationId("gas:batch:list"));verifyNoInteractions(users,roles,menus);}
    @Test void disabledOrDeletedAccountIsRejected(){user.setStatus("1");assertThrows(ServiceException.class,()->access.scopedStationId("gas:inventory:list"));user.setStatus("0");user.setDelFlag("2");assertThrows(ServiceException.class,()->access.scopedStationId("gas:remind:list"));}
    @Test void rootMustAlsoBeCurrentAndNormal(){user.setUserId(1L);when(users.selectUserById(1L)).thenReturn(user);assertNull(access.scopedStationId("gas:receipt:list"));user.setStatus("1");assertThrows(ServiceException.class,()->access.scopedStationId("gas:receipt:list"));}
    @Test void noPermissionOrUnsupportedScopeFailsClosed(){assigned(role(1,"2","gas:batch:*"));assertThrows(ServiceException.class,()->access.scopedStationId("gas:batch:list"));assigned();assertFalse(access.allowed("gas:batch:list"));}
    @Test void noArgumentsAndForeignPermissionFailEvenForRoot(){user.setUserId(1L);when(users.selectUserById(1L)).thenReturn(user);assertThrows(ServiceException.class,()->access.scopedStationId());assertThrows(ServiceException.class,()->access.scopedStationId("gas:refund:apply"));assertThrows(ServiceException.class,()->access.scopedStationId((String)null));}
    @Test void unrelatedAllDoesNotWidenOwnInventory(){assigned(role(1,"1","gas:buyer:*"),role(2,"3","gas:inventory:*"));assertEquals(40L,access.scopedStationId("gas:inventory:list","gas:inventory:adjust"));}
    @Test void roleNameDoesNotDetermineOwnScope(){var own=role(1,"3","gas:payment:*" );own.setRoleKey("custom_finance");assigned(own);assertEquals(40L,access.scopedStationId("gas:payment:list"));}
    @Test void listAllCannotLendItsScopeToOwnWriteOrExport(){assigned(role(1,"1","gas:batch:list"),role(2,"3","gas:batch:edit","gas:batch:export"));assertNull(access.scopedStationId("gas:batch:list"));assertEquals(40L,access.scopedStationId("gas:batch:list","gas:batch:edit"));assertEquals(40L,access.scopedStationId("gas:batch:list","gas:batch:export"));}
    @Test void ownListIntersectsAllExportAndWrite(){assigned(role(1,"3","gas:batch:list"),role(2,"1","gas:batch:edit","gas:batch:export"));assertEquals(40L,access.scopedStationId("gas:batch:list","gas:batch:edit"));assertEquals(40L,access.scopedStationId("gas:batch:list","gas:batch:export"));}
    @Test void disabledAndDeletedRolesCannotContribute(){var deleted=role(1,"1","*");deleted.setDelFlag("2");var disabled=role(2,"1","*");disabled.setStatus("1");assigned(deleted,disabled,role(3,"3","gas:remind:list"));assertEquals(40L,access.scopedStationId("gas:remind:list"));assertFalse(access.allowed("gas:remind:list","gas:remind:export"));}
    @Test void wildcardPermissionWorksButMissingStationFails(){assigned(role(1,"3","gas:receipt:*"));assertEquals(40L,access.scopedStationId("gas:receipt:list"));when(stations.selectStationByDeptId(30L)).thenReturn(null);assertThrows(ServiceException.class,()->access.scopedStationId("gas:receipt:list"));}
    @Test void requestScopeIsOverwrittenAndClientStationFilterPreserved(){assigned(role(1,"3","gas:batch:*"));var q=new GasPurchaseBatch();q.setStationId(99L);q.getParams().put("m5StationScope",99L);access.scope(q,"gas:batch:list");assertEquals(40L,q.getParams().get("m5StationScope"));assertEquals(99L,q.getStationId());assigned(role(2,"1","gas:batch:list"));access.scope(q,"gas:batch:list");assertNull(q.getParams().get("m5StationScope"));}
    @Test void detailNullZeroAndForeignNeverPassEvenAll(){assigned(role(1,"1","gas:batch:*"));assertThrows(ServiceException.class,()->access.requireStation(null,"gas:batch:list"));assertThrows(ServiceException.class,()->access.requireStation(0L,"gas:batch:list"));assigned(role(2,"3","gas:batch:*"));assertThrows(ServiceException.class,()->access.requireStation(41L,"gas:batch:list"));}
    @Test void batchWriteLookupRequiresTransactionAndChecksStation(){var batches=mock(GasPurchaseBatchMapper.class);var helper=new GasManagementSupport(access,batches,mock(GasPurchasePaymentMapper.class),mock(GasInventoryPoolMapper.class));assigned(role(1,"3","gas:batch:*"));assertThrows(ServiceException.class,()->helper.batch(1L,true,"gas:batch:list","gas:batch:edit"));verify(batches,never()).selectBatchByIdForUpdate(any());var foreign=new GasPurchaseBatch();foreign.setStationId(99L);when(batches.selectBatchById(1L)).thenReturn(foreign);assertThrows(ServiceException.class,()->helper.batch(1L,false,"gas:batch:list","gas:batch:edit"));}
    @Test void bulkIdsArePositiveSortedUniqueAndBounded(){assertArrayEquals(new Long[]{1L,3L},GasManagementSupport.ids("3,1"));for(String bad:Arrays.asList(null,"","0","-1","1,1","1,,2","9223372036854775808","1 or 1=1","1, 2"))assertThrows(ServiceException.class,()->GasManagementSupport.ids(bad));assertThrows(ServiceException.class,()->GasManagementSupport.ids(String.join(",",Collections.nCopies(101,"1"))));}
    @Test void exportOverLimitFailsBeforeWritingAndClearsPageContext(){var response=new org.springframework.mock.web.MockHttpServletResponse();assertThrows(ServiceException.class,()->GasManagementSupport.export(response,GasRemind.class,()->Collections.nCopies(5001,new GasRemind()),"提醒"));assertEquals(0,response.getContentAsByteArray().length);assertNull(com.github.pagehelper.PageHelper.getLocalPage());}
    @Test void exportIsDirectWorkbookNotSharedFileAndNoFormula()throws Exception{var response=new org.springframework.mock.web.MockHttpServletResponse();var row=new GasRemind();row.setContent("=1+1");GasManagementSupport.export(response,GasRemind.class,()->List.of(row),"提醒");assertEquals("no-store",response.getHeader("Cache-Control"));try(var book=org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(response.getContentAsByteArray()))){assertEquals(1,book.getSheetAt(0).getLastRowNum());for(var cells:book.getSheetAt(0))for(var cell:cells)assertNotEquals(org.apache.poi.ss.usermodel.CellType.FORMULA,cell.getCellType());}}
    @Test void procurementExportRetainsReconciliationAmountsIncludingNegativeBalance()throws Exception {
        var row=new GasPurchaseBatch();row.setBatchNo("owned");row.setReceivedQty(new BigDecimal("100"));row.setPaidAmount(new BigDecimal("310"));row.setUnpaidAmount(new BigDecimal("-10"));
        var response=new org.springframework.mock.web.MockHttpServletResponse();GasManagementSupport.export(response,GasPurchaseBatch.class,()->List.of(row),"采购对账");
        try(var book=org.apache.poi.ss.usermodel.WorkbookFactory.create(new java.io.ByteArrayInputStream(response.getContentAsByteArray()))){var sheet=book.getSheetAt(0);var expected=new HashMap<>(Map.of("累计到货数量","100","累计登记付款","310","未登记付款余额（可负）","-10"));for(var cell:sheet.getRow(0)){String value=expected.remove(cell.toString());if(value!=null)assertEquals(0,new BigDecimal(value).compareTo(new BigDecimal(sheet.getRow(1).getCell(cell.getColumnIndex()).toString().trim())));}assertTrue(expected.isEmpty());}
    }
    @Test void adjustmentRequiresRealReasonBeforeLockingOrWriting(){var service=new InventoryServiceImpl();var gate=mock(InventoryAccountingGate.class);var pools=mock(GasInventoryPoolMapper.class);ReflectionTestUtils.setField(service,"accountingGate",gate);ReflectionTestUtils.setField(service,"poolMapper",pools);for(String reason:Arrays.asList(null,"","  \n  ","x".repeat(256)))assertThrows(ServiceException.class,()->service.adjust(1L,"CNG",2L,BigDecimal.ONE,reason,"owned"));verifyNoInteractions(pools);}
    @Test void alertThresholdRejectsPrecisionAndOverflowButCanBeCleared(){var service=new InventoryServiceImpl();var pools=mock(GasInventoryPoolMapper.class);ReflectionTestUtils.setField(service,"poolMapper",pools);for(String bad:List.of("-1","0.001","1000000000000"))assertThrows(ServiceException.class,()->service.updateAlertThreshold(1L,new BigDecimal(bad)));verifyNoInteractions(pools);service.updateAlertThreshold(1L,null);verify(pools).updateAlert(1L,null);}
    @Test void rowButtonHintsUseTheSameOperationIntersection(){
        assigned(role(1,"1","gas:batch:list"),role(2,"3","gas:batch:edit"));
        var helper=new GasManagementSupport(access,mock(GasPurchaseBatchMapper.class),mock(GasPurchasePaymentMapper.class),mock(GasInventoryPoolMapper.class));
        var own=new GasPurchaseBatch();own.setStationId(40L);var foreign=new GasPurchaseBatch();foreign.setStationId(41L);
        var rows=new com.github.pagehelper.Page<GasPurchaseBatch>(1,20);rows.setTotal(45);rows.add(own);rows.add(foreign);
        assertSame(rows,helper.actions(rows,GasPurchaseBatch::getStationId,"gas:batch:list","gas:batch:edit","gas:batch:remove"));
        assertEquals(Map.of("gas:batch:edit",true,"gas:batch:remove",false),own.getParams().get("m5Actions"));
        assertEquals(Map.of("gas:batch:edit",false,"gas:batch:remove",false),foreign.getParams().get("m5Actions"));assertEquals(45,rows.getTotal());
    }
    @Test void dateFiltersAreStrictAndOrdered(){
        assigned(role(1,"3","gas:receipt:list"));var q=new GasPurchaseReceipt();
        for(Object bad:List.of("2026-02-30","2026-01-01 00:00:00","not-a-date",Map.of("x","y"))) { q.getParams().put("beginDate",bad);assertThrows(ServiceException.class,()->access.scope(q,"gas:receipt:list")); }
        q.getParams().put("beginDate","2026-12-01");q.getParams().put("endDate","2026-11-30");assertThrows(ServiceException.class,()->access.scope(q,"gas:receipt:list"));
        q.getParams().put("endDate","2026-12-01");access.scope(q,"gas:receipt:list");assertEquals(40L,q.getParams().get("m5StationScope"));
    }
    @Test void procurementGasTypeCannotIntroduceArbitraryUnits(){try(var factory=jakarta.validation.Validation.buildDefaultValidatorFactory()){
        var batch=new GasPurchaseBatch();batch.setGasType("OTHER");assertFalse(factory.getValidator().validateProperty(batch,"gasType").isEmpty());batch.setGasType("CNG");assertTrue(factory.getValidator().validateProperty(batch,"gasType").isEmpty());
    }}
    @Test void invoiceEnumAndWhitespaceNumberAreRejected(){var service=new GasPurchaseBatchServiceImpl();var batches=mock(GasPurchaseBatchMapper.class);when(batches.selectBatchById(1L)).thenReturn(new GasPurchaseBatch());ReflectionTestUtils.setField(service,"batchMapper",batches);assertThrows(ServiceException.class,()->service.updateBatchInvoice(1L,"ARBITRARY",null,"owned"));assertThrows(ServiceException.class,()->service.updateBatchInvoice(1L,"INVOICED"," ","owned"));verify(batches,never()).updateBatchInvoice(any(),any(),any());}
}
