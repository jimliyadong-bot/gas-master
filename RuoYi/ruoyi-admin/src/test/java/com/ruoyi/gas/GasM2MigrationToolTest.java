package com.ruoyi.gas;

import java.nio.file.*;
import java.util.LinkedHashMap;
import javax.sql.DataSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.gas.migration.GasInventoryMigrationExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Explicit operator entry point. NOT part of ordinary regression; never enable to make tests green. */
@EnabledIfEnvironmentVariable(named="GAS_ALLOW_M2_MIGRATION_TOOL",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={
    "spring.quartz.auto-startup=false","spring.quartz.job-store-type=memory",
    "spring.datasource.druid.slave.enabled=false","ruoyi.addressEnabled=false"})
class GasM2MigrationToolTest
{
    @Autowired DataSource datasource;
    @Autowired com.ruoyi.gas.service.InventoryAccountingGate accountingGate;
    @Autowired org.quartz.Scheduler scheduler;
    @DynamicPropertySource static void fixedTarget(DynamicPropertyRegistry r) {
        r.add("spring.datasource.druid.master.url",()->"jdbc:mysql://127.0.0.1:3306/ry?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai");
        r.add("spring.datasource.druid.initialSize",()->0);r.add("spring.datasource.druid.minIdle",()->0);r.add("spring.datasource.druid.maxActive",()->1);
    }
    @Test void explicitOperatorAction() throws Exception
    {
        String action=System.getenv().getOrDefault("GAS_M2_MIGRATION_ACTION","INSPECT");
        if(!java.util.Set.of("INSPECT","BACKFILL","ACTIVATE").contains(action)) throw new IllegalArgumentException("Unknown migration action");
        Path evidence=Files.createTempDirectory("gas-m2-migration-operator-");
        var json=new ObjectMapper().writerWithDefaultPrettyPrinter();
        var audit=new LinkedHashMap<String,Object>();audit.put("action",action);audit.put("target","127.0.0.1:3306/ry");
        Files.writeString(evidence.resolve("request.json"),json.writeValueAsString(audit));
        System.out.println("M2 operator evidence: "+evidence);
        try {
            var tool=new GasInventoryMigrationExecutor(datasource,Path.of("..","sql"));
            if("INSPECT".equals(action)) {
                Files.writeString(evidence.resolve("manifest.json"),json.writeValueAsString(tool.inspect()));
            } else {
                var approval=new GasInventoryMigrationExecutor.Approval(required("GAS_M2_MANIFEST_SHA256"),Path.of(required("GAS_M2_BACKUP_FILE")),required("GAS_M2_BACKUP_SHA256"),required("GAS_M2_RESTORE_ATTESTATION"),required("GAS_M2_OPERATOR"),"true".equals(System.getenv("GAS_M2_MAINTENANCE_WINDOW")));
                audit.put("manifestSha256",approval.manifestSha256());audit.put("backupSha256",approval.backupSha256());
                audit.put("operator",approval.operator());audit.put("restoreAttestation",approval.restoreAttestation());audit.put("maintenanceWindow",approval.maintenanceWindow());
                Files.writeString(evidence.resolve("request.json"),json.writeValueAsString(audit));
                if("BACKFILL".equals(action)) Files.writeString(evidence.resolve("result.json"),json.writeValueAsString(tool.backfill(approval)));
                else {tool.activate(approval);accountingGate.requireActive();Files.writeString(evidence.resolve("result.json"),"{\"stage\":\"ACTIVE\",\"realGate\":\"PASS\"}");}
            }
            Files.writeString(evidence.resolve("outcome.txt"),"SUCCESS\n");
        } catch(Exception e) {
            // Do not persist arbitrary JDBC error text/SQL parameter values in the operator receipt.
            Files.writeString(evidence.resolve("outcome.txt"),"STOPPED: "+e.getClass().getSimpleName()+"\nInspect database stage before any retry; never delete markers or mapped rows.\n");
            throw e;
        }
    }
    /** Post-cutover read-only acceptance; never starts the application-wide scheduler. */
    @Test
    @EnabledIfEnvironmentVariable(named="GAS_ALLOW_M2_RUNTIME_VERIFY",matches="true")
    void verifyActiveRuntimeReadOnly() throws Exception
    {
        accountingGate.requireActive();
        org.junit.jupiter.api.Assertions.assertFalse(scheduler.isStarted());
        var receipt=new LinkedHashMap<String,Object>();
        try(var c=datasource.getConnection()) {
            org.junit.jupiter.api.Assertions.assertEquals("ry",c.getCatalog());
            var uri=java.net.URI.create(c.getMetaData().getURL().substring(5));
            org.junit.jupiter.api.Assertions.assertEquals("127.0.0.1",uri.getHost());
            org.junit.jupiter.api.Assertions.assertEquals(3306,uri.getPort());
            c.setReadOnly(true);c.setAutoCommit(false);
            try(var q=c.prepareStatement("select stage,target_version,manifest_sha256 from gas_inventory_accounting_migration where migration_key='M2_ACCOUNTING_V2'");var r=q.executeQuery()) {
                org.junit.jupiter.api.Assertions.assertTrue(r.next());
                org.junit.jupiter.api.Assertions.assertEquals("ACTIVE",r.getString(1));
                org.junit.jupiter.api.Assertions.assertEquals(2,r.getInt(2));
                org.junit.jupiter.api.Assertions.assertEquals(required("GAS_M2_MANIFEST_SHA256"),r.getString(3));
                receipt.put("stage",r.getString(1));receipt.put("manifestSha256",r.getString(3));
            }
            for(String table:java.util.List.of("gas_inventory_consumption","gas_inventory_allocation","gas_inventory_reservation","gas_inventory_reserve_task")) {
                try(var q=c.createStatement();var r=q.executeQuery("select count(*) from "+table)) {r.next();org.junit.jupiter.api.Assertions.assertEquals(0,r.getLong(1),"this receipt is for the empty-source cutover only");}
            }
            try(var q=c.createStatement();var r=q.executeQuery("select job_id,job_group,cron_expression,status from sys_job where invoke_target='gasOrderTask.closeExpired()'")) {
                org.junit.jupiter.api.Assertions.assertTrue(r.next(),"recovery cron entry must exist");
                long id=r.getLong(1);String group=r.getString(2),cron=r.getString(3);
                org.junit.jupiter.api.Assertions.assertEquals("0",r.getString(4),"recovery cron must be enabled");
                org.junit.jupiter.api.Assertions.assertTrue(org.quartz.CronExpression.isValidExpression(cron));
                var key=com.ruoyi.quartz.util.ScheduleUtils.getTriggerKey(id,group);
                var trigger=(org.quartz.CronTrigger)scheduler.getTrigger(key);
                org.junit.jupiter.api.Assertions.assertNotNull(trigger,"real Spring scheduler must load the existing SQL job");
                org.junit.jupiter.api.Assertions.assertEquals(cron,trigger.getCronExpression());
                org.junit.jupiter.api.Assertions.assertEquals(org.quartz.Trigger.TriggerState.NORMAL,scheduler.getTriggerState(key));
                org.junit.jupiter.api.Assertions.assertNotNull(trigger.getNextFireTime());
                receipt.put("invokeTarget","gasOrderTask.closeExpired()");receipt.put("cron",cron);
                receipt.put("loadedTriggerState","NORMAL");receipt.put("schedulerStarted",false);
                org.junit.jupiter.api.Assertions.assertFalse(r.next(),"duplicate recovery cron entries require explicit operator review");
            }
            c.rollback();
        }
        receipt.put("realGate","PASS");
        Path evidence=Files.createTempDirectory("gas-m2-runtime-verified-");
        Files.writeString(evidence.resolve("result.json"),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(receipt));
        System.out.println("M2 post-cutover read-only evidence: "+evidence);
    }

    private static String required(String key) {String value=System.getenv(key);if(value==null || value.isBlank())throw new IllegalStateException(key+" is required");return value;}
}
