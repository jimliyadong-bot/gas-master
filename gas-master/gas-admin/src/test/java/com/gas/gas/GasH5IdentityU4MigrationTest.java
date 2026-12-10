package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.gas.gas.GasH5IdentityU2DatabaseTest.proxy;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import com.gas.gas.identity.*;
import com.gas.gas.h5.H5User;
import com.gas.gas.service.IWxApiService;
import com.gas.common.exception.ServiceException;

/** Rehearsal: real candidate DDL over populated OLD owned tables. Never an installer for ry. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_H5_IDENTITY_U4",matches="true")
@SpringBootTest(classes=GasH5IdentityU4MigrationTest.Context.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class GasH5IdentityU4MigrationTest {
    @Configuration(proxyBeanMethods=false) static class Context {}
    @Autowired Environment env;
    H5IdentityU4Fixture f;
    Map<String,List<Map<String,Object>>> before;
    @AfterEach void cleanup()throws Exception{if(f!=null)f.close();}
    Map<String,List<Map<String,Object>>> facts(JdbcTemplate jdbc){
        var result=new LinkedHashMap<String,List<Map<String,Object>>>();
        result.put("member",jdbc.queryForList("select member_id,openid,phone,phone_bound_at,status from gas_member order by member_id"));
        result.put("shift",jdbc.queryForList("select shift_id,station_id,user_id,staff_name,active_flag from gas_shift order by shift_id"));
        result.put("order",jdbc.queryForList("select order_id,member_id,station_id,status,proxy_staff_id,redeem_staff_id,order_amount,pay_amount from gas_order order by order_id"));
        result.put("coupon",jdbc.queryForList("select coupon_id,member_id,status,face_value from gas_coupon order by coupon_id"));
        result.put("ledger",jdbc.queryForList("select * from gas_inventory_ledger order by ledger_id"));
        result.put("pool",jdbc.queryForList("select * from gas_inventory_pool order by pool_id"));
        return result;
    }
    void seed(JdbcTemplate j){
        j.update("insert into gas_station(station_id,station_code,station_name,buyer_id,dept_id,qr_token,status,del_flag) values(1,'owned','owned',1,10,'owned','0','0'),(2,'disabled','disabled',1,20,'disabled','1','0')");
        for(int i=1;i<=8;i++){
            j.update("insert into sys_user(user_id,dept_id,login_name,user_name,status,del_flag) values(?,10,?,?,'0','0')",100+i,"legacy"+i,"legacy"+i);
            j.update("insert into sys_user_role values(?,200)",100+i);
            j.update("insert into gas_staff_binding(binding_id,user_id,openid,station_id,bound_at) values(?,?,?,1,now())",i,100+i,"legacy-open-"+i);
            if(i!=3)j.update("insert into gas_member(member_id,openid,phone,phone_bound_at,status,create_time) values(?,?,?,if(?=4,null,now()),'0',now())",300+i,"legacy-open-"+i,String.format("139%08d",300+i),i);
        }
        j.update("insert into sys_user_role values(102,201)");
        j.update("update sys_user set status='1' where user_id=106");
        j.update("update gas_staff_binding set station_id=2 where user_id=107");
        j.update("update sys_user set dept_id=99 where user_id=108");
        j.update("insert into gas_member(member_id,openid,phone,phone_bound_at,status,create_time) values(101,'different-openid','13900000999',now(),'0',now())"); // numeric collision is a different person
        j.update("insert into gas_shift(shift_id,station_id,user_id,staff_name,started_at,active_flag) values(1,1,105,'legacy5',now(),1)");
        j.update("insert into gas_order(order_id,order_no,source,status,buyer_id,station_id,gun_id,gun_no,gas_type,member_id,unit_price,order_amount,discount_amount,pay_amount,est_volume,proxy_staff_id,redeem_staff_id,create_time) values(1,'U4-OLD-ORDER','PROXY','COMPLETED',1,1,1,1,'CNG',301,5,100,10,90,20,101,101,now())");
        j.update("insert into gas_coupon(coupon_id,template_id,buyer_id,member_id,face_value,threshold_amount,status,expire_at,issued_by,create_time) values(1,1,1,301,10,0,'USED',date_add(now(),interval 1 day),'legacy',now())");
        j.update("insert into gas_inventory_pool(pool_id,buyer_id,station_id,gas_type,total_in,consumed,reserved,adjusted) values(1,1,1,'CNG',100,20,10,0)");
        j.update("insert into gas_inventory_ledger(pool_id,receipt_id,order_id,biz_type,qty,operator,create_time) values(1,0,1,'CONSUME_TOTAL',20,'legacy101',now())");
        before=facts(j);
    }
    @Test void populatedLegacyDdlPreservesFactsAndCandidateConflictsNeverGrant()throws Exception{
        f=new H5IdentityU4Fixture(env,this::seed);
        assertEquals(before,facts(f.jdbc));
        String query=Files.readString(Path.of("..","sql","identity","h5_identity_v1","mapping-candidates.sql")).replaceAll("(?m)^--.*$","").trim();
        var candidates=f.jdbc.queryForList(query);assertEquals(8,candidates.size());
        var expected=List.of("READY_FOR_REVIEW","MISSING_OR_MULTIPLE_WORK_ROLES","H5_MEMBER_REQUIRED","VERIFIED_PHONE_REQUIRED","HANDOVER_REQUIRED","INACTIVE_BACKEND_USER","INVALID_STATION","STATION_DEPARTMENT_CONFLICT");
        for(int i=0;i<expected.size();i++)assertEquals(expected.get(i),candidates.get(i).get("review_status"));
        assertEquals(301L,((Number)candidates.get(0).get("candidate_h5_member_id")).longValue());
        assertEquals(0L,f.jdbc.queryForObject("select count(*) from gas_h5_identity_binding",Long.class));
        var repo=new H5IdentityRepository(f.source);var manager=new DataSourceTransactionManager(f.source);var sessions=proxy(new H5IdentitySessions(repo,new H5IdentityGate(repo,true),mock(IWxApiService.class),manager),manager);
        assertEquals("MEMBER",sessions.refresh(301,1).role());assertEquals("MEMBER",sessions.refresh(101,1).role());
        // Explicit owned review decision records history correspondence only, never copies a role.
        f.jdbc.update("insert into gas_h5_legacy_staff_map(legacy_user_id,legacy_binding_id,member_id,mapping_status,evidence_hash,verified_by,verified_at,reason) values(101,1,301,'VERIFIED',repeat('a',64),900,now(),'owned approved mapping')");
        assertEquals("MEMBER",sessions.refresh(301,1).role());assertEquals(before,facts(f.jdbc));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->f.jdbc.update("insert into gas_h5_legacy_staff_map(legacy_user_id,legacy_binding_id,member_id,mapping_status,reason) values(102,2,301,'PENDING','duplicate member')"));
        assertEquals(1L,f.jdbc.queryForObject("select count(*) from gas_h5_legacy_staff_map",Long.class));
    }
    @Test void readOnlyCheckpointRejectsNewSessionsPreservesNewRowsAndCannotReviveOldVersion()throws Exception{
        f=new H5IdentityU4Fixture(env);f.member(601,true);
        var repo=new H5IdentityRepository(f.source);var gate=new H5IdentityGate(repo,true);var manager=new DataSourceTransactionManager(f.source);
        var auth=mock(H5IdentityAuthorizer.class);when(auth.require(any(String[].class))).thenReturn(new H5Identity.Authorization(900,"owned",null));
        var admin=proxy(new H5IdentityAdminService(repo,auth,gate),manager);var sessions=proxy(new H5IdentitySessions(repo,gate,mock(IWxApiService.class),manager),manager);
        f.jdbc.update("insert into gas_station(station_id,station_code,station_name,buyer_id,dept_id,qr_token,status,del_flag) values(1,'u4','u4',1,10,'u4','0','0')");
        admin.change(new H5Identity.Command(601,1,"BIND",1L,"STAFF","owned",UUID.randomUUID().toString()),900);
        assertEquals("STAFF",sessions.refresh(601,2).role());
        f.jdbc.update("update gas_h5_identity_migration set stage='READ_ONLY'");
        assertThrows(ServiceException.class,()->sessions.refresh(601,2));assertThrows(ServiceException.class,()->admin.change(new H5Identity.Command(601,2,"UNBIND",null,null,"owned",UUID.randomUUID().toString()),900));
        assertEquals(1L,f.jdbc.queryForObject("select count(*) from gas_h5_identity_binding",Long.class));assertEquals(2,repo.member(601,false).version());
        f.jdbc.update("update gas_h5_identity_migration set stage='ACTIVE'");
        admin.change(new H5Identity.Command(601,2,"DISABLE",null,null,"owned",UUID.randomUUID().toString()),900);
        admin.change(new H5Identity.Command(601,3,"ENABLE",null,null,"owned",UUID.randomUUID().toString()),900);
        assertThrows(ServiceException.class,()->sessions.refresh(601,2));assertEquals(4,sessions.refresh(601,4).version());
        assertThrows(org.springframework.jdbc.UncategorizedSQLException.class,()->f.jdbc.update("update gas_inventory_accounting_migration set stage='ACTIVE'"));
    }
}
