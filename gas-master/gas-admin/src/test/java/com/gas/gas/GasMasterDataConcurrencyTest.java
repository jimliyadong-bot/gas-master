package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.gas.gas.GasMasterDataIntegrityTest.*;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.ReentrantLock;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.*;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.*;
import com.gas.gas.identity.*;
import com.gas.gas.mapper.*;
import com.gas.gas.service.impl.*;
import com.gas.system.mapper.SysDeptMapper;
import com.gas.system.service.ISysDeptService;

/** Actual production services + Spring transaction proxies. Mapper doubles model row locks,
 * current reads and affected rows from the production SQL; locks last through commit/rollback.
 * This is deterministic offline concurrency coverage, NOT a real MySQL integration test. */
class GasMasterDataConcurrencyTest {
    final Map<Long,GasGunPrice> rows=new ConcurrentHashMap<>();
    final Map<String,ReentrantLock> locks=new ConcurrentHashMap<>();
    final CountDownLatch paused=new CountDownLatch(1),resume=new CountDownLatch(1),contended=new CountDownLatch(1);
    final AtomicBoolean pauseOnce=new AtomicBoolean(true),gunExists=new AtomicBoolean(true),deleted=new AtomicBoolean(false);
    final AtomicReference<H5Identity.Binding> binding=new AtomicReference<>();
    final AtomicInteger threadNumber=new AtomicInteger();
    final ExecutorService executor=Executors.newFixedThreadPool(2,r->new Thread(r,"master-data-"+threadNumber.incrementAndGet()));
    final GasGunMapper guns=mock(GasGunMapper.class);
    final GasGunPriceMapper prices=mock(GasGunPriceMapper.class);
    final GasStationMapper stations=mock(GasStationMapper.class);
    final H5IdentityRepository identityRepo=mock(H5IdentityRepository.class);
    DataSourceTransactionManager transactions;
    GasGunPriceServiceImpl priceService;
    GasGunServiceImpl gunService;
    GasStationServiceImpl stationService;
    H5IdentityAdminService identityService;
    @SuppressWarnings("unchecked") <T>T proxy(T target){
        var f=new ProxyFactory(target);f.setProxyTargetClass(true);f.addAdvice(new TransactionInterceptor(transactions,new AnnotationTransactionAttributeSource()));return (T)f.getProxy();
    }
    void lock(String key){
        assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
        ReentrantLock lock=locks.computeIfAbsent(key,k->new ReentrantLock());
        if(lock.isHeldByCurrentThread())return;
        if(lock.isLocked())contended.countDown();
        try {assertTrue(lock.tryLock(10,TimeUnit.SECONDS),"lock timeout: "+key);}catch(InterruptedException e){throw new AssertionError(e);}
        Map<Long,GasGunPrice> before=new HashMap<>();if(key.startsWith("gun"))rows.forEach((id,p)->before.put(id,copy(p)));
        boolean oldGun=gunExists.get(),oldDeleted=deleted.get();var oldBinding=binding.get();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCompletion(int status){
                try {
                    if(status!=STATUS_COMMITTED){
                        if(key.startsWith("gun")){rows.clear();rows.putAll(before);gunExists.set(oldGun);}
                        else {deleted.set(oldDeleted);binding.set(oldBinding);}
                    }
                } finally {lock.unlock();}
            }
        });
    }
    void pause(){
        if(Thread.currentThread().getName().equals("master-data-1") && pauseOnce.compareAndSet(true,false)){
            paused.countDown();try{assertTrue(resume.await(10,TimeUnit.SECONDS));}catch(InterruptedException e){throw new AssertionError(e);}
        }
    }
    static GasGunPrice copy(GasGunPrice p){if(p==null)return null;var c=new GasGunPrice();c.setPriceId(p.getPriceId());c.setGunId(p.getGunId());c.setPrice(p.getPrice());c.setEffectiveFrom(p.getEffectiveFrom());c.setEffectiveTo(p.getEffectiveTo());return c;}
    @BeforeEach void setup() throws Exception {
        var ds=mock(DataSource.class);when(ds.getConnection()).thenAnswer(call->{var c=mock(Connection.class);when(c.getAutoCommit()).thenReturn(true);when(c.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_REPEATABLE_READ);return c;});
        transactions=new DataSourceTransactionManager(ds);
        when(guns.selectGunByIdForUpdate(7L)).thenAnswer(c->{lock("gun7");return gunExists.get()?gun(7):null;});
        when(prices.selectPriceById(anyLong())).thenAnswer(c->copy(rows.get(c.<Long>getArgument(0))));
        when(prices.selectPriceByIdForUpdate(anyLong())).thenAnswer(c->{assertTrue(locks.get("gun7").isHeldByCurrentThread());return copy(rows.get(c.<Long>getArgument(0)));});
        when(prices.selectLatestPricesForUpdate(7L)).thenAnswer(c->{assertTrue(locks.get("gun7").isHeldByCurrentThread());return rows.values().stream().sorted(Comparator.comparing(GasGunPrice::getEffectiveFrom).reversed()).limit(2).map(GasMasterDataConcurrencyTest::copy).toList();});
        when(prices.closePrice(anyLong(),anyString())).thenAnswer(c->{
            var p=rows.get(c.<Long>getArgument(0));var end=java.sql.Timestamp.valueOf(c.<String>getArgument(1));
            if(p==null || p.getEffectiveTo()!=null || !p.getEffectiveFrom().before(end))return 0;p.setEffectiveTo(end);return 1;
        });
        when(prices.insertPrice(any())).thenAnswer(c->{assertEquals(0,rows.values().stream().filter(p->p.getEffectiveTo()==null).count());var p=c.<GasGunPrice>getArgument(0);rows.put(p.getPriceId(),copy(p));pause();return 1;});
        when(prices.deletePriceByIds(any())).thenAnswer(c->{int n=0;for(long id:c.<Long[]>getArgument(0))if(rows.remove(id)!=null)n++;pause();return n;});
        when(prices.reopenPrice(anyLong(),anyString())).thenAnswer(c->{var p=rows.get(c.<Long>getArgument(0));if(p==null || !java.sql.Timestamp.valueOf(c.<String>getArgument(1)).equals(p.getEffectiveTo()))return 0;assertTrue(rows.values().stream().noneMatch(r->r.getEffectiveTo()==null));p.setEffectiveTo(null);return 1;});
        when(prices.deletePriceByGunIds(any())).thenAnswer(c->{int n=rows.size();rows.clear();return n;});
        when(guns.deleteGunByIds(any())).thenAnswer(c->{gunExists.set(false);pause();return 1;});
        var p=new GasGunPriceServiceImpl();field(p,"gunMapper",guns);field(p,"priceMapper",prices);priceService=proxy(p);
        var g=new GasGunServiceImpl();field(g,"gunMapper",guns);field(g,"priceMapper",prices);field(g,"orderMapper",mock(GasOrderMapper.class));gunService=proxy(g);
        when(stations.selectStationByIdForUpdate(9L)).thenAnswer(c->{lock("station9");return deleted.get()?null:station(9);});
        when(stations.countActiveH5Bindings(9L)).thenAnswer(c->{assertEquals(Connection.TRANSACTION_READ_COMMITTED,TransactionSynchronizationManager.getCurrentTransactionIsolationLevel());return binding.get()==null?0:1;});
        when(stations.deleteStationByIds(any())).thenAnswer(c->{deleted.set(true);pause();return 1;});
        var s=new GasStationServiceImpl();field(s,"stationMapper",stations);field(s,"gunMapper",guns);field(s,"orderMapper",mock(GasOrderMapper.class));field(s,"batchMapper",mock(GasPurchaseBatchMapper.class));field(s,"poolMapper",mock(GasInventoryPoolMapper.class));field(s,"deptMapper",mock(SysDeptMapper.class));field(s,"deptService",mock(ISysDeptService.class));stationService=proxy(s);
        var auth=mock(H5IdentityAuthorizer.class);when(auth.require(any(String[].class))).thenReturn(new H5Identity.Authorization(1,"root",null));
        var member=new H5Identity.Member(30,"fixture","member","13800000001",LocalDateTime.now(),"0",1);
        when(identityRepo.member(30,true)).thenReturn(member);when(identityRepo.binding(eq(30L),anyBoolean())).thenAnswer(c->binding.get());
        when(identityRepo.station(9L,true)).thenAnswer(c->{lock("station9");return new H5Identity.Station(9,"fixture",!deleted.get());});
        doAnswer(c->{binding.set(new H5Identity.Binding(40,30,9,c.getArgument(2),2));pause();return null;}).when(identityRepo).bind(eq(30L),eq(9L),anyString(),eq(2L),eq(1L));
        identityService=proxy(new H5IdentityAdminService(identityRepo,auth,mock(H5IdentityGate.class)));
    }
    @AfterEach void cleanup() throws Exception {resume.countDown();executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS));assertTrue(locks.values().stream().noneMatch(ReentrantLock::isLocked));}
    Object[] race(Callable<?> first,Callable<?> second) throws Exception {
        Future<Object> a=executor.submit(()->outcome(first));assertTrue(paused.await(10,TimeUnit.SECONDS),"first must hold its lock");
        Future<Object> b=executor.submit(()->outcome(second));try {
            assertTrue(contended.await(10,TimeUnit.SECONDS),"second must wait on the same parent lock");assertFalse(b.isDone());
        } finally {resume.countDown();}
        return new Object[]{a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS)};
    }
    Object outcome(Callable<?> work) throws Exception {try{return work.call();}catch(ServiceException|H5Identity.Rejected e){return e;}}
    void validChain(){
        var ordered=rows.values().stream().sorted(Comparator.comparing(GasGunPrice::getEffectiveFrom)).toList();
        for(int i=0;i<ordered.size();i++){
            var row=ordered.get(i);if(i==ordered.size()-1)assertNull(row.getEffectiveTo());
            else {assertTrue(row.getEffectiveFrom().before(row.getEffectiveTo()));assertEquals(ordered.get(i+1).getEffectiveFrom(),row.getEffectiveTo());}
        }
    }
    @Test void twoAdjustmentsRejectTheLateRequestWithEarlierTime() throws Exception {
        rows.put(1L,price(1,7,8));var results=race(()->priceService.insertPrice(price(2,7,12)),()->priceService.insertPrice(price(3,7,11)));
        assertEquals(1,results[0]);assertInstanceOf(ServiceException.class,results[1]);assertEquals(2,rows.size());validChain();
    }
    @Test void twoIncreasingAdjustmentsBothCommitInOrder() throws Exception {
        rows.put(1L,price(1,7,8));var results=race(()->priceService.insertPrice(price(2,7,11)),()->priceService.insertPrice(price(3,7,12)));
        assertArrayEquals(new Object[]{1,1},results);assertEquals(3,rows.size());validChain();
    }
    @Test void simultaneousFirstPricesStillHaveOneTail() throws Exception {
        var results=race(()->priceService.insertPrice(price(1,7,8)),()->priceService.insertPrice(price(2,7,8)));
        assertEquals(1,results[0]);assertInstanceOf(ServiceException.class,results[1]);assertEquals(1,rows.size());validChain();
    }
    @Test void appendWinsAndDeletionOfFormerTailIsRejected() throws Exception {
        rows.put(1L,price(1,7,8));var results=race(()->priceService.insertPrice(price(2,7,12)),()->priceService.deletePriceByIds(new Long[]{1L}));
        assertEquals(1,results[0]);assertInstanceOf(ServiceException.class,results[1]);assertEquals(2,rows.size());validChain();
    }
    @Test void deletionWinsAndAppendUsesReopenedPreviousPrice() throws Exception {
        var old=price(1,7,8);old.setEffectiveTo(time(12));rows.put(1L,old);rows.put(2L,price(2,7,12));
        var results=race(()->priceService.deletePriceByIds(new Long[]{2L}),()->priceService.insertPrice(price(3,7,11)));
        assertArrayEquals(new Object[]{1,1},results);assertFalse(rows.containsKey(2L));validChain();
    }
    @Test void gunDeletionPreventsWaitingPriceInsertion() throws Exception {
        rows.put(1L,price(1,7,8));var results=race(()->gunService.deleteGunByIds(new Long[]{7L}),()->priceService.insertPrice(price(2,7,12)));
        assertEquals(1,results[0]);assertInstanceOf(ServiceException.class,results[1]);assertTrue(rows.isEmpty());
    }
    H5Identity.Receipt bind(String role){return identityService.change(new H5Identity.Command(30,1,"BIND",9L,role,"fixture binding","fixture-request-0001"),1);}
    @ParameterizedTest @ValueSource(strings={"STAFF","STATION_ADMIN"})
    void committedBindingBlocksWaitingStationDeletion(String role) throws Exception {
        var results=race(()->bind(role),()->stationService.deleteStationByIds(new Long[]{9L}));
        assertInstanceOf(H5Identity.Receipt.class,results[0]);assertInstanceOf(ServiceException.class,results[1]);assertFalse(deleted.get());assertEquals(role,binding.get().role());
    }
    @ParameterizedTest @ValueSource(strings={"STAFF","STATION_ADMIN"})
    void deletedStationRejectsWaitingBinding(String role) throws Exception {
        var results=race(()->stationService.deleteStationByIds(new Long[]{9L}),()->bind(role));
        assertEquals(1,results[0]);assertInstanceOf(H5Identity.Rejected.class,results[1]);assertTrue(deleted.get());assertNull(binding.get());
    }
}
