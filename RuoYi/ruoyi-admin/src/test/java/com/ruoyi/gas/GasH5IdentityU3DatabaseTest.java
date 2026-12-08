package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ruoyi.gas.GasH5IdentityU2DatabaseTest.proxy;
import static com.ruoyi.gas.identity.H5Identity.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.mock.web.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.mybatis.spring.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.identity.*;
import com.ruoyi.gas.h5.*;
import com.ruoyi.gas.domain.*;
import com.ruoyi.gas.mapper.*;
import com.ruoyi.gas.service.*;
import com.ruoyi.gas.service.impl.*;

/** Real MySQL/MyBatis and Spring transactions in owned tables. Inventory boundary is mocked;
 * full accounting/HTTP migration acceptance belongs to U4. No jobs/channels/runtime restart. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_H5_IDENTITY_U3",matches="true")
@SpringBootTest(classes=GasH5IdentityU3DatabaseTest.Context.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class GasH5IdentityU3DatabaseTest {
    @Configuration(proxyBeanMethods=false) static class Context {}
    @Autowired Environment env;
    H5IdentityU2Fixture f; H5IdentitySessions sessions; H5IdentityAdminService admin;
    H5IdentityRepository repo; GasShiftServiceImpl shifts; H5StaffServiceImpl staff;
    StaffWorkspaceService workspace; DataSourceTransactionManager manager; SqlSessionTemplate sql;
    IInventoryService inventory; IWxApiService wx; IGasConfigService config;
    @BeforeEach void setup() throws Exception {
        f=new H5IdentityU2Fixture(env,List.of("gas_buyer","gas_gun","gas_gun_price","gas_order_log","gas_dynamic_token","gas_purchase_batch","gas_purchase_receipt","gas_inventory_pool","gas_purchase_payment"));
        repo=new H5IdentityRepository(f.source); manager=new DataSourceTransactionManager(f.source);
        var gate=new H5IdentityGate(repo,true); var auth=mock(H5IdentityAuthorizer.class);
        when(auth.require(any(String[].class))).thenReturn(new Authorization(1,"root",null));
        admin=proxy(new H5IdentityAdminService(repo,auth,gate),manager);wx=mock(IWxApiService.class);
        sessions=proxy(new H5IdentitySessions(repo,gate,wx),manager);
        var factory=new SqlSessionFactoryBean();factory.setDataSource(f.source);
        factory.setTypeAliasesPackage("com.ruoyi.gas.domain");
        var resources=new ArrayList<ClassPathResource>();
        for(String name:List.of("GasBuyer","GasShift","GasOrder","GasMember","GasStation","GasGun","GasGunPrice","GasDynamicToken","GasOrderLog","GasStaffWorkspace","GasH5StationWriteRequest","GasPurchaseBatch","GasPurchaseReceipt"))
            resources.add(new ClassPathResource("mapper/gas/"+name+"Mapper.xml"));
        factory.setMapperLocations(resources.toArray(ClassPathResource[]::new));
        var sf=factory.getObject();sf.getConfiguration().addMapper(GasRedeemVerificationMapper.class);sql=new SqlSessionTemplate(sf);
        var shiftBean=new GasShiftServiceImpl();set(shiftBean,"shiftMapper",mapper(GasShiftMapper.class));set(shiftBean,"identities",sessions);set(shiftBean,"verifications",mapper(GasRedeemVerificationMapper.class));
        shifts=proxy(shiftBean,manager);
        inventory=mock(IInventoryService.class);config=mock(IGasConfigService.class);
        when(config.selectConfigValue(anyString(),anyString())).thenAnswer(i->i.getArgument(1));
        var staffBean=new H5StaffServiceImpl();set(staffBean,"shiftService",shifts);set(staffBean,"identities",sessions);set(staffBean,"inventoryService",inventory);set(staffBean,"configService",config);
        set(staffBean,"tokenMapper",mapper(GasDynamicTokenMapper.class));set(staffBean,"orderMapper",mapper(GasOrderMapper.class));set(staffBean,"orderLogMapper",mapper(GasOrderLogMapper.class));
        set(staffBean,"memberMapper",mapper(GasMemberMapper.class));set(staffBean,"stationMapper",mapper(GasStationMapper.class));set(staffBean,"gunMapper",mapper(GasGunMapper.class));set(staffBean,"priceMapper",mapper(GasGunPriceMapper.class));set(staffBean,"verifications",mapper(GasRedeemVerificationMapper.class));
        staff=proxy(staffBean,manager);workspace=proxy(new StaffWorkspaceService(shifts,mapper(GasShiftMapper.class),mapper(GasStaffWorkspaceMapper.class)),manager);
        f.jdbc.update("insert into gas_buyer(buyer_id,buyer_name,status) values(1,'owned buyer','0')");
        f.jdbc.update("insert into gas_gun(gun_id,station_id,gun_no,gas_type,status) values(1,1,1,'CNG','0')");
        f.jdbc.update("insert into gas_gun_price(gun_id,price,effective_from) values(1,5,date_sub(now(),interval 1 day))");
    }
    static void set(Object bean,String field,Object value){ReflectionTestUtils.setField(bean,field,value);}
    <T>T mapper(Class<T> type){return sql.getMapper(type);}
    @AfterEach void cleanup() throws Exception {H5UserContext.clear();if(f!=null)f.close();}
    void change(long id,long version,String action,Long station,String role){admin.change(new Command(id,version,action,station,role,"U3 owned fixture",UUID.randomUUID().toString()),1);}
    H5User worker(long id,long station,String role){f.member(id,true);change(id,1,"BIND",station,role);return H5User.identity(sessions.refresh(id,2));}
    GasOrder paid(){f.member(91,true);GasOrder o=new GasOrder();o.setOrderNo("U3-"+UUID.randomUUID().toString().substring(0,24));o.setSource("SELF");o.setStatus("PAID");o.setBuyerId(1L);o.setStationId(1L);o.setGunId(1L);o.setGunNo(1);o.setGasType("CNG");o.setMemberId(91L);o.setUnitPrice(new BigDecimal("5"));o.setOrderAmount(new BigDecimal("100"));o.setDiscountAmount(BigDecimal.ZERO);o.setPayAmount(new BigDecimal("100"));o.setEstVolume(new BigDecimal("20"));mapper(GasOrderMapper.class).insertOrder(o);return o;}
    String token(String type,long ref){String value=UUID.randomUUID().toString().replace("-","");GasDynamicToken t=new GasDynamicToken();t.setToken(value);t.setTokenType(type);t.setRefId(ref);t.setExpireAt(new Date(System.currentTimeMillis()+60000));mapper(GasDynamicTokenMapper.class).insertToken(t);return value;}
    @Test void phoneVerificationVersionsAndDuplicatePhoneNeverMerge(){
        f.member(10,false);f.member(11,false);var old=H5User.identity(sessions.refresh(10,1));
        assertThrows(ServiceException.class,()->sessions.consumer(old));
        var bound=sessions.bindPhone(old,"13912345678");assertEquals(2,bound.version());assertThrows(ServiceException.class,()->sessions.refresh(10,1));
        var user=H5User.identity(bound);assertEquals(2,sessions.bindPhone(user,"13912345678").version());
        assertThrows(ServiceException.class,()->sessions.bindPhone(user,"13987654321"));
        assertThrows(ServiceException.class,()->sessions.bindPhone(H5User.identity(sessions.refresh(11,1)),"13912345678"));
        assertEquals(1,repo.member(11,false).version());assertNull(repo.member(11,false).phone());
        assertEquals("139****5678",sessions.profile(user).get("phone"));assertFalse(sessions.profile(user).containsKey("userId"));
    }
    @Test void httpInterceptorRejectsLegacyRevokedAndDisabledStationSessions() throws Exception {
        var user=worker(12,1,"STAFF");var tokens=new H5TokenService();set(tokens,"configService",config);set(tokens,"envSecret","owned-U3-test-secret-32-characters-minimum");
        var interceptor=new H5AuthInterceptor();set(interceptor,"identityTokens",new H5IdentityTokens(tokens,sessions));
        String jwt=tokens.issue(user);var request=new MockHttpServletRequest();request.addHeader("Authorization","Bearer "+jwt);
        assertTrue(interceptor.preHandle(request,new MockHttpServletResponse(),new Object()));assertNull(H5UserContext.get().getUserId());
        change(12,2,"DISABLE",null,null);var response=new MockHttpServletResponse();assertFalse(interceptor.preHandle(request,response,new Object()));assertEquals(401,response.getStatus());assertNull(H5UserContext.get());
        var legacy=new MockHttpServletRequest();legacy.addHeader("Authorization","Bearer "+tokens.issue(H5User.member("legacy",12L,true)));
        assertFalse(interceptor.preHandle(legacy,new MockHttpServletResponse(),new Object()));
        change(12,3,"ENABLE",null,null);assertThrows(ServiceException.class,()->sessions.refresh(12,2));
        f.jdbc.update("update gas_station set status='1' where station_id=1");assertThrows(ServiceException.class,()->sessions.refresh(12,4));
    }
    @Test void staffShiftUsesH5NamespaceAndManagerScopeIsFresh(){
        var a=worker(21,1,"STAFF");var b=worker(22,1,"STAFF");var boss=worker(23,1,"STATION_ADMIN");var other=worker(24,2,"STATION_ADMIN");
        var shift=shifts.startShift(a);assertNull(shift.getUserId());assertEquals(21L,shift.getH5MemberId());assertEquals(a.getBindingId(),shift.getH5BindingId());
        assertEquals(shift.getShiftId(),shifts.startShift(a).getShiftId());assertThrows(ServiceException.class,()->shifts.startShift(b));
        assertThrows(ServiceException.class,()->shifts.forceEndShiftForH5(b,shift.getShiftId(),"wrong role"));assertThrows(ServiceException.class,()->shifts.forceEndShiftForH5(other,shift.getShiftId(),"wrong station"));
        assertThrows(Rejected.class,()->change(21,2,"REBIND",2L,"STAFF"));
        change(21,2,"DISABLE",null,null);assertThrows(ServiceException.class,()->shifts.endShift(a,shift.getShiftId()));
        var ended=shifts.forceEndShiftForH5(boss,shift.getShiftId(),"disabled worker handover");assertFalse(ended.isActive());assertEquals("h5:23",ended.getEndedBy());
        assertThrows(ServiceException.class,()->sessions.consumer(boss));assertThrows(ServiceException.class,()->shifts.startShift(H5User.staff("legacy",21L,1L,"STAFF")));
    }
    @Test void redeemPersistsH5ActorAndReceiptRetryDoesNotConsumeAgain(){
        var u=worker(31,1,"STAFF");var shift=shifts.startShift(u);var order=paid();
        var context=staff.inspectRedeemToken(u,token("REDEEM",order.getOrderId()));String id=(String)context.get("verificationId");
        var v=mapper(GasRedeemVerificationMapper.class).find(id);assertNull(v.getStaffId());assertEquals(31L,v.getH5MemberId());assertEquals(u.getBindingId(),v.getH5BindingId());
        assertEquals(id,staff.recoverRedeemVerification(u,order.getOrderNo()).get("verificationId"));assertEquals(1,((List<?>)staff.openRedeemVerifications(u,1).get("rows")).size());
        var done=staff.redeem(u,id,shift.getShiftId(),new BigDecimal("19"));assertNull(done.getRedeemStaffId());assertEquals(31L,done.getRedeemH5MemberId());assertEquals(shift.getStaffName(),done.getRedeemH5Name());
        staff.redeem(u,id,shift.getShiftId(),new BigDecimal("19"));verify(inventory,times(1)).consume(order.getOrderId(),1L,"CNG",new BigDecimal("19"),new BigDecimal("20.00"),"h5:31");
        assertThrows(ServiceException.class,()->staff.redeem(u,id,shift.getShiftId(),new BigDecimal("18")));
        assertEquals(1,shifts.endShift(u,shift.getShiftId()).getRedeemCount());
    }
    @Test void inventoryFailureRollsBackVerificationAndOrder(){
        var u=worker(32,1,"STAFF");var shift=shifts.startShift(u);var order=paid();String id=(String)staff.inspectRedeemToken(u,token("REDEEM",order.getOrderId())).get("verificationId");
        doThrow(new ServiceException("owned inventory failure")).when(inventory).consume(anyLong(),anyLong(),anyString(),any(),any(),anyString());
        assertThrows(ServiceException.class,()->staff.redeem(u,id,shift.getShiftId(),BigDecimal.TEN));
        assertEquals("ACTIVE",mapper(GasRedeemVerificationMapper.class).find(id).getVerificationStatus());assertEquals("PAID",mapper(GasOrderMapper.class).selectOrderById(order.getOrderId()).getStatus());
    }
    @Test void proxyOrderAndAuditKeepNewActorWithoutLegacyId(){
        var u=worker(33,1,"STAFF");var shift=shifts.startShift(u);f.member(92,true);String code=token("MEMBER",92);
        assertEquals(92L,staff.inspectMemberToken(u,code).get("memberId"));var order=staff.createProxyOrder(u,code,shift.getShiftId(),1L,new BigDecimal("100"));
        var saved=mapper(GasOrderMapper.class).selectOrderById(order.getOrderId());assertEquals(33L,saved.getProxyH5MemberId());assertNull(saved.getProxyStaffId());assertEquals("WAIT_CONFIRM",saved.getStatus());
        assertEquals("h5:33",f.jdbc.queryForObject("select operator from gas_order_log where order_id=?",String.class,order.getOrderId()));
        assertThrows(ServiceException.class,()->staff.createProxyOrder(u,code,shift.getShiftId(),1L,new BigDecimal("100")));
        verify(inventory).checkOrderAvailable(1L,"CNG",new BigDecimal("20.00"));
    }
    @Test void legacyNumericCollisionNeedsReviewedMappingAndNeverOwnsActiveShift(){
        var u=worker(41,1,"STAFF");
        f.jdbc.update("insert into gas_shift(shift_id,station_id,user_id,staff_name,started_at,ended_at,active_flag) values(1,1,41,'legacy',now(),now(),null),(2,2,41,'other station',now(),now(),null),(3,1,41,'legacy active',now(),null,1)");
        assertEquals(0,workspace.history(u,1).total());assertThrows(ServiceException.class,()->workspace.summary(u,1L));assertThrows(ServiceException.class,()->shifts.startShift(u));
        f.jdbc.update("insert into gas_h5_legacy_staff_map(legacy_user_id,legacy_binding_id,member_id,mapping_status,evidence_hash,verified_by,verified_at,reason) values(41,1,41,'VERIFIED',repeat('a',64),1,now(),'owned mapping')");
        assertEquals(1,workspace.history(u,1).total());assertEquals("legacy",workspace.summary(u,1L).staffName());
        assertThrows(ServiceException.class,()->workspace.summary(u,2L));assertThrows(ServiceException.class,()->workspace.summary(u,3L));assertThrows(ServiceException.class,()->workspace.pending(u,"ALL",1));
    }
    @Test void stationRequestNamespaceStoresBindingAndRejectsOldSession(){
        var u=worker(51,1,"STATION_ADMIN");var requests=mapper(GasH5StationWriteRequestMapper.class);
        var key=new GasH5StationWriteRequest();key.setStationId(1L);key.setMemberId(51L);key.setBindingId(u.getBindingId());key.setAuthVersion(2L);key.setOperation("CREATE_BATCH");key.setRequestId("owned-request-51");key.setPayloadHash("a".repeat(64));
        new TransactionTemplate(manager).executeWithoutResult(s->{shifts.requireWorkUser(u,true);requests.claim(key);key.setResultId(123L);assertEquals(1,requests.complete(key));requests.claim(key);assertEquals(123L,requests.selectForUpdate(key).getResultId());});
        assertEquals(1L,f.jdbc.queryForObject("select count(*) from gas_h5_station_write_request",Long.class));
        change(51,2,"UNBIND",null,null);assertThrows(ServiceException.class,()->new TransactionTemplate(manager).execute(s->shifts.requireWorkUser(u,true)));
        assertEquals(1L,f.jdbc.queryForObject("select count(*) from gas_h5_station_write_request",Long.class));
    }
    H5StationServiceImpl stationService(){
        var batches=new GasPurchaseBatchServiceImpl();set(batches,"batchMapper",mapper(GasPurchaseBatchMapper.class));set(batches,"stationMapper",mapper(GasStationMapper.class));set(batches,"buyerMapper",mapper(GasBuyerMapper.class));
        var bean=new H5StationServiceImpl(shifts,proxy(batches,manager),inventory,mapper(GasStationMapper.class),mapper(GasBuyerMapper.class),mapper(GasPurchaseBatchMapper.class),mapper(GasPurchaseReceiptMapper.class),null,jakarta.validation.Validation.buildDefaultValidatorFactory().getValidator());
        set(bean,"h5Requests",mapper(GasH5StationWriteRequestMapper.class));return proxy(bean,manager);
    }
    @Test void managerBatchReplaysOneWriteRejectsChangedPayloadAndCrossStation(){
        var boss=worker(52,1,"STATION_ADMIN");var other=worker(53,2,"STATION_ADMIN");var worker=worker(54,1,"STAFF");var service=stationService();
        var command=new H5StationRequests.CreateBatch("owned-batch-52","CNG",new Date(),new BigDecimal("100"),new BigDecimal("3"),"owned");
        assertThrows(ServiceException.class,()->service.createBatch(worker,command));
        var batch=service.createBatch(boss,command);assertEquals("h5:52",batch.getCreateBy());assertEquals(1L,batch.getStationId());assertEquals(1L,batch.getBuyerId());
        assertEquals(batch.getBatchId(),service.createBatch(boss,command).getBatchId());
        assertThrows(ServiceException.class,()->service.createBatch(boss,new H5StationRequests.CreateBatch(command.requestId(),"CNG",command.purchaseDate(),new BigDecimal("101"),command.unitPrice(),"owned")));
        assertThrows(ServiceException.class,()->service.batchDetail(other,batch.getBatchId()));
        assertEquals(1L,f.jdbc.queryForObject("select count(*) from gas_purchase_batch",Long.class));assertEquals(1L,f.jdbc.queryForObject("select count(*) from gas_h5_station_write_request",Long.class));
        change(52,2,"UNBIND",null,null);assertThrows(ServiceException.class,()->service.createBatch(boss,command));
    }
    @Test void consumerQueriesUseSameMemberOwnershipButRejectWorkAndOldSessions(){
        var order=paid();f.member(93,true);var consumer=H5User.identity(sessions.refresh(91,1));var stranger=H5User.identity(sessions.refresh(93,1));
        var bean=new H5OrderServiceImpl();set(bean,"identities",sessions);set(bean,"memberMapper",mapper(GasMemberMapper.class));set(bean,"orderMapper",mapper(GasOrderMapper.class));
        var service=proxy(bean,manager);assertEquals(order.getOrderId(),service.myOrder(consumer,order.getOrderNo()).getOrderId());
        assertThrows(ServiceException.class,()->service.myOrder(stranger,order.getOrderNo()));
        f.jdbc.update("update gas_order set status='CLOSED',closed_at=now() where order_id=?",order.getOrderId());
        change(91,1,"BIND",1L,"STAFF");assertThrows(ServiceException.class,()->service.myOrder(consumer,order.getOrderNo()));
        assertThrows(ServiceException.class,()->service.myOrder(H5User.identity(sessions.refresh(91,2)),order.getOrderNo()));
        assertEquals(91L,mapper(GasOrderMapper.class).selectOrderById(order.getOrderId()).getMemberId());
    }
    @Test void jobAssignmentBlocksAllUnfinishedConsumerStatesWithoutRevokingCodes(){
        var order=paid();String code=token("MEMBER",91);
        for(String state:List.of("WAIT_CONFIRM","WAIT_PAY","PAID","REFUNDING")){
            f.jdbc.update("update gas_order set status=? where order_id=?",state,order.getOrderId());
            assertEquals(1,admin.detail(91).openConsumerOrders());
            assertThrows(Rejected.class,()->change(91,1,"BIND",1L,"STAFF"));
            assertNull(repo.binding(91,false));assertEquals(1,repo.member(91,false).version());
            assertEquals(0,admin.audits(91,1,20).size());
            assertNotNull(mapper(GasDynamicTokenMapper.class).selectValidByToken(code,"MEMBER",new Date()));
        }
        f.jdbc.update("update gas_order set status='CLOSED',closed_at=now() where order_id=?",order.getOrderId());
        change(91,1,"BIND",1L,"STAFF");assertEquals(2,repo.member(91,false).version());
        assertNull(mapper(GasDynamicTokenMapper.class).selectValidByToken(code,"MEMBER",new Date()));
        assertEquals(91L,mapper(GasOrderMapper.class).selectOrderById(order.getOrderId()).getMemberId());
    }
    @Test void everyIdentityChangeRevokesOldMemberCodesAndRollbackPreservesThem(){
        f.member(94,true);long version=1;
        for(String action:List.of("BIND","REBIND","DISABLE","ENABLE","UNBIND")){
            String code=token("MEMBER",94);
            Long station=switch(action){case "BIND" -> 1L;case "REBIND" -> 2L;default -> null;};
            change(94,version++,action,station,station==null?null:"STAFF");
            assertNull(mapper(GasDynamicTokenMapper.class).selectValidByToken(code,"MEMBER",new Date()));
        }
        String code=token("MEMBER",94);var failing=spy(repo);
        doThrow(new ServiceException("owned audit failure")).when(failing).audit(any(),any(),anyString(),anyString(),anyString(),anyLong());
        var auth=mock(H5IdentityAuthorizer.class);when(auth.require(any(String[].class))).thenReturn(new Authorization(1,"root",null));
        var broken=proxy(new H5IdentityAdminService(failing,auth,new H5IdentityGate(failing,true)),manager);
        assertThrows(Rejected.class,()->broken.change(new Command(94,6,"BIND",1L,"STAFF","owned rollback",UUID.randomUUID().toString()),1));
        assertNotNull(mapper(GasDynamicTokenMapper.class).selectValidByToken(code,"MEMBER",new Date()));assertEquals(6,repo.member(94,false).version());
    }
    @Test void memberCodeConsumerCheckRejectsWorkRoleAndOldCodesEvenAfterUnbind(){
        var u=worker(61,1,"STAFF");var shift=shifts.startShift(u);f.member(95,true);String old=token("MEMBER",95);
        change(95,1,"BIND",2L,"STAFF");
        assertThrows(ServiceException.class,()->staff.inspectMemberToken(u,old));
        assertThrows(ServiceException.class,()->staff.createProxyOrder(u,old,shift.getShiftId(),1L,BigDecimal.TEN));
        // Even a still-valid residual code cannot bypass the live recipient role check.
        String residual=token("MEMBER",95);
        assertThrows(ServiceException.class,()->staff.inspectMemberToken(u,residual));
        assertThrows(ServiceException.class,()->staff.createProxyOrder(u,residual,shift.getShiftId(),1L,BigDecimal.TEN));
        change(95,2,"UNBIND",null,null);
        assertThrows(ServiceException.class,()->staff.createProxyOrder(u,residual,shift.getShiftId(),1L,BigDecimal.TEN));
        assertEquals(0,repo.orders(95));
        String fresh=token("MEMBER",95);assertEquals(95L,staff.inspectMemberToken(u,fresh).get("memberId"));
        assertEquals("WAIT_CONFIRM",staff.createProxyOrder(u,fresh,shift.getShiftId(),1L,BigDecimal.TEN).getStatus());
    }
    @Test void proxyCommitSerializesWithBindingAndMakesBindingRejectUnfinishedOrder()throws Exception{
        var u=worker(62,1,"STAFF");var shift=shifts.startShift(u);f.member(96,true);String code=token("MEMBER",96);
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var bindingStarted=new java.util.concurrent.CountDownLatch(1);var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        doAnswer(call->{entered.countDown();assertTrue(release.await(8,java.util.concurrent.TimeUnit.SECONDS));return null;}).when(inventory).checkOrderAvailable(anyLong(),anyString(),any());
        try {
            var order=pool.submit(()->staff.createProxyOrder(u,code,shift.getShiftId(),1L,BigDecimal.TEN));
            assertTrue(entered.await(8,java.util.concurrent.TimeUnit.SECONDS));
            var bind=pool.submit(()->{bindingStarted.countDown();return assertThrows(Rejected.class,()->change(96,1,"BIND",2L,"STAFF"));});
            assertTrue(bindingStarted.await(8,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class,()->bind.get(250,java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown();assertEquals("WAIT_CONFIRM",order.get(8,java.util.concurrent.TimeUnit.SECONDS).getStatus());
            assertTrue(bind.get(8,java.util.concurrent.TimeUnit.SECONDS).getMessage().contains("未结消费订单"));
            assertNull(repo.binding(96,false));assertEquals(1,repo.member(96,false).version());
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS));}
    }
    @Test void bindingCommitMakesConcurrentOldMemberCodeFailWithoutCreatingOrder()throws Exception{
        var u=worker(63,1,"STAFF");var shift=shifts.startShift(u);f.member(97,true);String code=token("MEMBER",97);
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var started=new java.util.concurrent.CountDownLatch(1);var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var bind=pool.submit(()->{var tx=new TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
                tx.executeWithoutResult(status->{change(97,1,"BIND",2L,"STAFF");entered.countDown();try{assertTrue(release.await(8,java.util.concurrent.TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}});});
            assertTrue(entered.await(8,java.util.concurrent.TimeUnit.SECONDS));
            var order=pool.submit(()->{started.countDown();return assertThrows(ServiceException.class,()->staff.createProxyOrder(u,code,shift.getShiftId(),1L,BigDecimal.TEN));});
            assertTrue(started.await(8,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class,()->order.get(250,java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown();bind.get(8,java.util.concurrent.TimeUnit.SECONDS);order.get(8,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(0,repo.orders(97));assertEquals("STAFF",sessions.refresh(97,2).role());
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS));}
    }

    @Test void transientBindAndUnbindCannotReviveCodeReadBeforeRecipientLock()throws Exception{
        var u=worker(64,1,"STAFF");var shift=shifts.startShift(u);f.member(98,true);String code=token("MEMBER",98);
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var started=new java.util.concurrent.CountDownLatch(1);var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var bind=pool.submit(()->{var tx=new TransactionTemplate(manager);tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
                tx.executeWithoutResult(status->{change(98,1,"BIND",2L,"STAFF");change(98,2,"UNBIND",null,null);entered.countDown();try{assertTrue(release.await(8,java.util.concurrent.TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}});});
            assertTrue(entered.await(8,java.util.concurrent.TimeUnit.SECONDS));
            var order=pool.submit(()->{started.countDown();return assertThrows(ServiceException.class,()->staff.createProxyOrder(u,code,shift.getShiftId(),1L,BigDecimal.TEN));});
            assertTrue(started.await(8,java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class,()->order.get(250,java.util.concurrent.TimeUnit.MILLISECONDS));
            release.countDown();bind.get(8,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(order.get(8,java.util.concurrent.TimeUnit.SECONDS).getMessage().contains("会员码已失效"));
            assertEquals(0,repo.orders(98));assertEquals("MEMBER",sessions.refresh(98,3).role());
        }finally{release.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS));}
    }

}
