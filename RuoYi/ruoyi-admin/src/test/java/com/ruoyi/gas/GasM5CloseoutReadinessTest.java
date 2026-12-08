package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import org.apache.shiro.authz.permission.WildcardPermission;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Read-only configuration inventory, not a menu installer or a production readiness approval. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M5_CLOSEOUT_READINESS",matches="true")
@SpringBootTest(classes=GasM5CloseoutReadinessTest.Context.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class GasM5CloseoutReadinessTest {
    @Configuration(proxyBeanMethods=false) static class Context {}
    @Autowired Environment env;
    @Test void inventoryMenusScopesAndSchedulersWithoutInstallingAnything()throws Exception {
        String url="jdbc:mysql://127.0.0.1:3306/ry?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=10000";
        try(var c=DriverManager.getConnection(url,env.getRequiredProperty("spring.datasource.druid.master.username"),env.getRequiredProperty("spring.datasource.druid.master.password"))){
            assertEquals("ry",c.getCatalog());c.setReadOnly(true);
            try(var s=c.createStatement();var r=s.executeQuery("select stage from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2' and target_version=2")){assertTrue(r.next());assertEquals("ACTIVE",r.getString(1));assertFalse(r.next());}
            var permissions=new TreeSet<String>();
            for(String family:List.of("order","batch","receipt","payment","inventory","remind","shift")) permissions.add("gas:"+family+":list");
            permissions.addAll(List.of("gas:order:query","gas:order:export","gas:batch:add","gas:batch:edit","gas:batch:remove","gas:batch:invoice","gas:batch:export","gas:receipt:add","gas:receipt:export","gas:payment:add","gas:payment:remove","gas:payment:export","gas:inventory:query","gas:inventory:export","gas:inventory:adjust","gas:inventory:alert","gas:remind:export","gas:shift:force","gas:refund:apply"));
            var roles=new TreeMap<Long,Set<String>>();var scopes=new HashMap<Long,String>();
            try(var s=c.createStatement();var r=s.executeQuery("select r.role_id,r.data_scope,m.perms from sys_role r join sys_role_menu rm on rm.role_id=r.role_id join sys_menu m on m.menu_id=rm.menu_id where r.status='0' and r.del_flag='0' and m.visible='0' and m.perms is not null and m.perms<>''")){
                while(r.next()){long id=r.getLong(1);scopes.put(id,r.getString(2));roles.computeIfAbsent(id,k->new HashSet<>()).addAll(Arrays.asList(r.getString(3).trim().split(",")));}
            }
            for(String permission:permissions){
                int all=0,own=0,unsupported=0;var required=new WildcardPermission(permission);
                for(var entry:roles.entrySet()) if(entry.getValue().stream().filter(p->!p.isBlank()).anyMatch(p->new WildcardPermission(p.trim()).implies(required))){switch(String.valueOf(scopes.get(entry.getKey()))){case "1"->all++;case "3"->own++;default->unsupported++;}}
                try(var s=c.prepareStatement("select count(*) from sys_menu where visible='0' and perms=?")){s.setString(1,permission);try(var r=s.executeQuery()){assertTrue(r.next());System.out.println("M5_CONFIG: "+permission+" EXACT_VISIBLE_MENUS="+r.getInt(1)+" GRANTING_ROLES_ALL="+all+" OWN="+own+" UNSUPPORTED="+unsupported);}}
            }
            for(String route:List.of("gas/order","gas/purchase/batch","gas/purchase/receipt","gas/purchase/payment","gas/inventory","gas/inventory/trace","gas/remind","gas/shift","gas/refund/page")){
                try(var s=c.prepareStatement("select count(*) from sys_menu where menu_type='C' and visible='0' and url in (?,?)")){s.setString(1,route);s.setString(2,"/"+route);try(var r=s.executeQuery()){assertTrue(r.next());System.out.println("M5_CONFIG: NAV "+route+" VISIBLE_PAGES="+r.getInt(1));}}
            }
            for(String target:List.of("gasRefundTask.retry()","gasRemindTask.scanDaily()")){
                try(var s=c.prepareStatement("select count(*),coalesce(sum(status='0'),0) from sys_job where invoke_target=?")){s.setString(1,target);try(var r=s.executeQuery()){assertTrue(r.next());System.out.println("M5_CONFIG: JOB "+target+" TOTAL="+r.getInt(1)+" ENABLED="+r.getInt(2));}}
            }
            System.out.println("M5_CONFIG: READ_ONLY_NO_INSTALL_NO_GRANT_NO_DISPATCH; ROLE_COUNTS_ARE_NOT_USER_AUTHORIZATION");
        }
    }
}
