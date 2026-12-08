package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Read-only local readiness; no component scan, application startup, scheduler or fixtures. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_LOCAL_READINESS",matches="true")
@SpringBootTest(classes=GasM1M4LocalReadinessTest.Context.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class GasM1M4LocalReadinessTest {
    @Configuration(proxyBeanMethods=false) static class Context { }
    @Autowired Environment env;
    @Test void verifyExistingLocalSchemaWithoutMutation() throws Exception {
        String url="jdbc:mysql://127.0.0.1:3306/ry?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=10000";
        try(Connection c=DriverManager.getConnection(url,env.getRequiredProperty("spring.datasource.druid.master.username"),env.getRequiredProperty("spring.datasource.druid.master.password"))) {
            assertEquals("ry",c.getCatalog());c.setReadOnly(true);
            assertEquals("ACTIVE",single(c,"select stage from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2' and target_version=2"));
            assertEquals("3",single(c,"select count(*) from information_schema.tables where table_schema=database() and table_name in ('gas_redeem_verification','gas_refund','gas_refund_event')"));
            assertEquals("4",single(c,"select count(*) from information_schema.columns where table_schema=database() and table_name='gas_pay_txn' and column_name in ('merchant_no_snapshot','merchant_channel_snapshot','currency_snapshot','gateway_mode_snapshot')"));
            assertEquals("7",single(c,"select count(*) from information_schema.columns where table_schema=database() and table_name='gas_refund' and column_name in ('request_key','actor_id','channel_status','review_required','revision','active_order_id','active_txn_id')"));
            for(String name:List.of("ck_m4_identity","ck_m4_actor","ck_m4_request_key","ck_m4_amount","ck_m4_status","ck_m4_channel_status","ck_m4_finalization","ck_m4_success_receipt","ck_m4_lease","ck_m4_counters","ck_m4_event_identity","ck_m4_event_type","ck_m4_event_status","ck_m4_payment_route")) {
                try(var s=c.prepareStatement("select enforced from information_schema.table_constraints where constraint_schema=database() and constraint_name=? and constraint_type='CHECK'")) {
                    s.setString(1,name);try(var r=s.executeQuery()){assertTrue(r.next(),name);assertEquals("YES",r.getString(1),name);assertFalse(r.next());}
                }
            }
            for(var entry:Map.of("uk_m4_actor_request","source,actor_id,request_key","uk_m4_active_order","active_order_id","uk_m4_active_txn","active_txn_id").entrySet()) {
                try(var s=c.prepareStatement("select group_concat(column_name order by seq_in_index),max(non_unique) from information_schema.statistics where table_schema=database() and table_name='gas_refund' and index_name=?")) {
                    s.setString(1,entry.getKey());try(var r=s.executeQuery()){assertTrue(r.next());assertEquals(entry.getValue(),r.getString(1));assertEquals(0,r.getInt(2));}
                }
            }
            assertEquals("2",single(c,"select count(*) from information_schema.columns where table_schema=database() and table_name='gas_refund' and column_name in ('active_order_id','active_txn_id') and extra='STORED GENERATED' and generation_expression like '%SUCCESS%' and generation_expression like '%PROCESSING%'"));
            Set<Long> refundRoles=new HashSet<>();
            try(var s=c.createStatement();var r=s.executeQuery("select distinct r.role_id,m.perms from sys_role r join sys_role_menu rm on rm.role_id=r.role_id join sys_menu m on m.menu_id=rm.menu_id where r.status='0' and r.del_flag='0' and m.visible='0' and m.perms is not null and m.perms<>''")) {
                var required=new org.apache.shiro.authz.permission.WildcardPermission("gas:refund:apply");
                while(r.next())for(String perm:r.getString(2).split(","))if(!perm.isBlank() && new org.apache.shiro.authz.permission.WildcardPermission(perm.trim()).implies(required))refundRoles.add(r.getLong(1));
            }
            int matchingJobs=0,enabledJobs=0;
            try(var s=c.createStatement();var r=s.executeQuery("select invoke_target,status from sys_job")) {
                while(r.next())if(r.getString(1)!=null && r.getString(1).toLowerCase(Locale.ROOT).contains("refund")){matchingJobs++;if("0".equals(r.getString(2)))enabledJobs++;}
            }
            System.out.println("READINESS: LOCAL_RY M2_ACTIVE M3_TABLE M4_REQUIRED_COLUMNS_14_ENFORCED_CHECKS_3_UNIQUE_INDEXES_GENERATED_SLOTS_PRESENT");
            System.out.println("READINESS: REFUND_GRANTING_NORMAL_ROLES_INCLUDING_WILDCARDS="+refundRoles.size()+" NORMAL_ROOT_ACCOUNTS="+single(c,"select count(*) from sys_user where user_id=1 and status='0' and del_flag='0'"));
            System.out.println("READINESS: REFUND_NAMED_JOBS="+matchingJobs+" ENABLED="+enabledJobs);
            try(Statement s=c.createStatement();ResultSet r=s.executeQuery("select count(*) from sys_menu where perms='gas:refund:apply'")){assertTrue(r.next());System.out.println("READINESS: REFUND_PERMISSION_MENU_COUNT="+r.getLong(1));}
            try(Statement s=c.createStatement();ResultSet r=s.executeQuery("select count(*) from sys_job where invoke_target='gasRefundTask.retry()' and status='0'")){assertTrue(r.next());System.out.println("READINESS: ENABLED_REFUND_JOB_COUNT="+r.getLong(1));}
        }
    }
    private static String single(Connection c,String sql)throws SQLException {
        try(Statement s=c.createStatement();ResultSet r=s.executeQuery(sql)){assertTrue(r.next());String result=r.getString(1);assertFalse(r.next());return result;}
    }
}
