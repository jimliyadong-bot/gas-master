package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.sql.Connection;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.mapper.*;
import com.gas.gas.service.impl.*;
import com.gas.system.mapper.SysDeptMapper;
import com.gas.system.service.ISysDeptService;

/** Real Spring transaction proxies, mocked JDBC/mappers; no external services. */
class GasMasterDataIntegrityTest {
    final GasGunMapper guns=mock(GasGunMapper.class);
    final GasGunPriceMapper prices=mock(GasGunPriceMapper.class);
    final GasStationMapper stations=mock(GasStationMapper.class);
    final GasOrderMapper orders=mock(GasOrderMapper.class);
    final GasPurchaseBatchMapper batches=mock(GasPurchaseBatchMapper.class);
    final GasInventoryPoolMapper pools=mock(GasInventoryPoolMapper.class);
    final SysDeptMapper departments=mock(SysDeptMapper.class);
    final ISysDeptService departmentService=mock(ISysDeptService.class);
    final Connection connection=mock(Connection.class);
    DataSourceTransactionManager transactions;
    GasGunPriceServiceImpl priceService;
    GasGunServiceImpl gunService;
    GasStationServiceImpl stationService;

    static void field(Object target,String name,Object value){ReflectionTestUtils.setField(target,name,value);}
    static Date time(int hour){return java.sql.Timestamp.valueOf("2026-12-09 "+String.format("%02d",hour)+":00:00");}
    static GasGun gun(long id){var g=new GasGun();g.setGunId(id);g.setStationId(9L);g.setGunNo(1);g.setGasType("CNG");g.setStatus("0");return g;}
    static GasStation station(long id){var s=new GasStation();s.setStationId(id);s.setDeptId(id+100);s.setBuyerId(1L);s.setStatus("0");s.setStationName("station-"+id);return s;}
    static GasGunPrice price(long id,long gun,int hour){var p=new GasGunPrice();p.setPriceId(id);p.setGunId(gun);p.setPrice(new BigDecimal("3.50"));p.setEffectiveFrom(time(hour));return p;}
    @SuppressWarnings("unchecked") <T>T proxy(T target){
        var factory=new ProxyFactory(target);factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(transactions,new AnnotationTransactionAttributeSource()));return (T)factory.getProxy();
    }
    @BeforeEach void setup() throws Exception {
        var ds=mock(DataSource.class);when(ds.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);when(connection.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_REPEATABLE_READ);
        transactions=new DataSourceTransactionManager(ds);
        var p=new GasGunPriceServiceImpl();field(p,"gunMapper",guns);field(p,"priceMapper",prices);priceService=proxy(p);
        var g=new GasGunServiceImpl();field(g,"gunMapper",guns);field(g,"priceMapper",prices);field(g,"stationMapper",stations);field(g,"orderMapper",orders);gunService=proxy(g);
        var s=new GasStationServiceImpl();field(s,"stationMapper",stations);field(s,"gunMapper",guns);field(s,"orderMapper",orders);
        field(s,"batchMapper",batches);field(s,"poolMapper",pools);field(s,"deptMapper",departments);field(s,"deptService",departmentService);stationService=proxy(s);
        when(guns.selectGunByIdForUpdate(7L)).thenReturn(gun(7));
        when(stations.selectStationByIdForUpdate(9L)).thenReturn(station(9));when(stations.selectStationById(9L)).thenReturn(station(9));
    }
    @Test void firstPriceLocksGunEvenWhenNoPriceExists() throws Exception {
        when(prices.insertPrice(any())).thenReturn(1);assertEquals(1,priceService.insertPrice(price(1,7,8)));
        var sequence=inOrder(guns,prices);sequence.verify(guns).selectGunByIdForUpdate(7L);sequence.verify(prices).selectLatestPricesForUpdate(7L);
        sequence.verify(prices).insertPrice(any());verify(prices,never()).closePrice(any(),anyString());verify(connection).commit();
    }
    @Test void appendClosesOnlyTheValidatedTail() {
        when(prices.selectLatestPricesForUpdate(7L)).thenReturn(List.of(price(1,7,8)));when(prices.closePrice(1L,"2026-12-09 12:00:00")).thenReturn(1);
        when(prices.insertPrice(any())).thenReturn(1);assertEquals(1,priceService.insertPrice(price(2,7,12)));
        var sequence=inOrder(prices);sequence.verify(prices).selectLatestPricesForUpdate(7L);sequence.verify(prices).closePrice(1L,"2026-12-09 12:00:00");sequence.verify(prices).insertPrice(any());
    }
    @ParameterizedTest @ValueSource(ints={8,11,12}) void olderOrEqualEffectiveTimeCannotModifyTail(int hour) throws Exception {
        when(prices.selectLatestPricesForUpdate(7L)).thenReturn(List.of(price(2,7,12)));
        assertThrows(ServiceException.class,()->priceService.insertPrice(price(3,7,hour)));
        verify(prices,never()).closePrice(any(),anyString());verify(prices,never()).insertPrice(any());verify(connection).rollback();
    }
    @Test void compareAndSetFailureDoesNotInsert() throws Exception {
        when(prices.selectLatestPricesForUpdate(7L)).thenReturn(List.of(price(1,7,8)));
        assertThrows(ServiceException.class,()->priceService.insertPrice(price(2,7,12)));verify(prices,never()).insertPrice(any());verify(connection).rollback();
    }
    @Test void insertionFailureRollsBackTheOldPriceClosure() throws Exception {
        when(prices.selectLatestPricesForUpdate(7L)).thenReturn(List.of(price(1,7,8)));when(prices.closePrice(any(),anyString())).thenReturn(1);
        when(prices.insertPrice(any())).thenThrow(new DuplicateKeyException("fixture conflict"));
        assertThrows(ServiceException.class,()->priceService.insertPrice(price(2,7,12)));verify(connection).rollback();verify(connection,never()).commit();
    }
    @Test void malformedExistingChainIsNotSilentlyRewritten() {
        var previous=price(1,7,8);previous.setEffectiveTo(time(11));when(prices.selectLatestPricesForUpdate(7L)).thenReturn(List.of(price(2,7,12),previous));
        assertThrows(ServiceException.class,()->priceService.insertPrice(price(3,7,13)));verify(prices,never()).closePrice(any(),anyString());
    }
    @Test void deletionRechecksTailAfterGunLockAndRejectsNewerPrice() {
        var requested=price(2,7,11);when(prices.selectPriceById(2L)).thenReturn(requested);when(prices.selectPriceByIdForUpdate(2L)).thenReturn(requested);
        requested.setEffectiveTo(time(12));when(prices.selectLatestPricesForUpdate(7L)).thenReturn(List.of(price(3,7,12),requested));
        assertThrows(ServiceException.class,()->priceService.deletePriceByIds(new Long[]{2L}));verify(prices,never()).deletePriceByIds(any());
        var sequence=inOrder(guns,prices);sequence.verify(prices).selectPriceById(2L);sequence.verify(guns).selectGunByIdForUpdate(7L);sequence.verify(prices).selectPriceByIdForUpdate(2L);
    }
    @Test void deleteTailBeforeReopeningPreviousPrice() {
        var previous=price(1,7,8);previous.setEffectiveTo(time(12));var tail=price(2,7,12);
        when(prices.selectPriceById(2L)).thenReturn(tail);when(prices.selectPriceByIdForUpdate(2L)).thenReturn(tail);when(prices.selectLatestPricesForUpdate(7L)).thenReturn(List.of(tail,previous));
        when(prices.deletePriceByIds(any())).thenReturn(1);when(prices.reopenPrice(1L,"2026-12-09 12:00:00")).thenReturn(1);
        assertEquals(1,priceService.deletePriceByIds(new Long[]{2L,2L}));
        var sequence=inOrder(prices);sequence.verify(prices).deletePriceByIds(new Long[]{2L});sequence.verify(prices).reopenPrice(1L,"2026-12-09 12:00:00");
    }
    @Test void failedReopenRollsBackDeletion() throws Exception {
        var previous=price(1,7,8);previous.setEffectiveTo(time(12));var tail=price(2,7,12);
        when(prices.selectPriceById(2L)).thenReturn(tail);when(prices.selectPriceByIdForUpdate(2L)).thenReturn(tail);when(prices.selectLatestPricesForUpdate(7L)).thenReturn(List.of(tail,previous));
        when(prices.deletePriceByIds(any())).thenReturn(1);
        assertThrows(ServiceException.class,()->priceService.deletePriceByIds(new Long[]{2L}));verify(connection).rollback();
    }
    @Test void concurrentDeletionOfRequestedPriceIsIdempotent() {
        when(prices.selectPriceById(2L)).thenReturn(price(2,7,12));assertEquals(0,priceService.deletePriceByIds(new Long[]{2L}));verify(prices,never()).reopenPrice(any(),anyString());
    }
    @Test void priceBulkDeleteLocksGunsInAscendingOrder() {
        when(prices.selectPriceById(1L)).thenReturn(price(1,8,8));when(prices.selectPriceById(2L)).thenReturn(price(2,7,8));when(guns.selectGunByIdForUpdate(8L)).thenReturn(gun(8));
        priceService.deletePriceByIds(new Long[]{1L,2L});var sequence=inOrder(guns);sequence.verify(guns).selectGunByIdForUpdate(7L);sequence.verify(guns).selectGunByIdForUpdate(8L);
    }
    @Test void gunDeletionSharesPriceLockAndRetainsOrderGuard() {
        when(orders.countByGunIds(any())).thenReturn(1);assertThrows(ServiceException.class,()->gunService.deleteGunByIds(new Long[]{8L,7L}));
        var sequence=inOrder(guns,orders);sequence.verify(guns).selectGunByIdForUpdate(7L);sequence.verify(guns).selectGunByIdForUpdate(8L);sequence.verify(orders).countByGunIds(new Long[]{7L,8L});
        verify(prices,never()).deletePriceByGunIds(any());
    }
    @Test void gasTypeCannotChangeEvenBeforeFirstPrice() throws Exception {
        var edit=gun(7);edit.setGasType("LNG");assertThrows(ServiceException.class,()->gunService.updateGun(edit));
        verify(guns,never()).updateGun(any());verifyNoInteractions(prices);verify(connection).rollback();
    }
    @Test void sameTypeEditsAndDisablingStillWork() {
        var edit=gun(7);edit.setGunNo(2);edit.setStatus("1");when(guns.updateGun(edit)).thenReturn(1);
        assertEquals(1,gunService.updateGun(edit));verifyNoInteractions(prices);
    }
    @Test void newGunCannotBeInsertedIntoDeletedStation() {
        when(stations.selectStationByIdForUpdate(9L)).thenReturn(null);assertThrows(ServiceException.class,()->gunService.insertGun(gun(7)));verify(guns,never()).insertGun(any());
    }
    @Test void activeH5BindingBlocksStationDeletion() throws Exception {
        when(stations.countActiveH5Bindings(9L)).thenReturn(1);assertThrows(ServiceException.class,()->stationService.deleteStationByIds(new Long[]{9L}));
        verify(departments,never()).deleteDeptById(any());verify(stations,never()).deleteStationByIds(any());verify(connection).rollback();
        verify(connection).setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
    }
    @Test void unfinishedShiftBlocksDeletionEvenWithoutActiveBinding() {
        when(stations.countActiveShifts(9L)).thenReturn(1);assertThrows(ServiceException.class,()->stationService.deleteStationByIds(new Long[]{9L}));verify(stations,never()).deleteStationByIds(any());
    }
    @ParameterizedTest @ValueSource(strings={"gun","order","batch","pool","backendUser"})
    void existingStationDeletionGuardsRemain(String kind) {
        switch(kind){case "gun"->when(guns.countGunByStationId(9L)).thenReturn(1);case "order"->when(orders.countByStationId(9L)).thenReturn(1);
            case "batch"->when(batches.selectBatchList(any())).thenReturn(List.of(new GasPurchaseBatch()));case "pool"->when(pools.selectPoolList(any())).thenReturn(List.of(new GasInventoryPool()));
            default->when(departmentService.checkDeptExistUser(109L)).thenReturn(true);}
        assertThrows(ServiceException.class,()->stationService.deleteStationByIds(new Long[]{9L}));verify(stations,never()).deleteStationByIds(any());
    }
    @Test void batchWithBoundStationDoesNotDeleteEarlierCleanStation() {
        when(stations.selectStationByIdForUpdate(10L)).thenReturn(station(10));when(stations.countActiveH5Bindings(10L)).thenReturn(1);
        assertThrows(ServiceException.class,()->stationService.deleteStationByIds(new Long[]{10L,9L}));verify(departments,never()).deleteDeptById(any());
        var sequence=inOrder(stations);sequence.verify(stations).selectStationByIdForUpdate(9L);sequence.verify(stations).selectStationByIdForUpdate(10L);sequence.verify(stations).countActiveH5Bindings(9L);
    }
    @Test void cleanStationCanBeDeletedAndDuplicateIdsAreNormalized() throws Exception {
        when(stations.deleteStationByIds(any())).thenReturn(1);assertEquals(1,stationService.deleteStationByIds(new Long[]{9L,9L}));
        verify(departments).deleteDeptById(109L);verify(stations).deleteStationByIds(new Long[]{9L});verify(connection).commit();
    }
    @Test void stationDeletionRefusesInheritedRepeatableReadSnapshot() {
        var outer=new TransactionTemplate(transactions);outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        assertThrows(ServiceException.class,()->outer.execute(s->stationService.deleteStationByIds(new Long[]{9L})));verify(stations,never()).selectStationByIdForUpdate(any());
    }
}
