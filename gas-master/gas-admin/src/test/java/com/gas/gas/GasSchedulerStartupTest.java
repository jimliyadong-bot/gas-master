package com.gas.gas;

import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobExecutionContext;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger.TriggerState;
import org.quartz.impl.StdSchedulerFactory;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.quartz.domain.SysJob;
import com.gas.quartz.mapper.SysJobMapper;
import com.gas.quartz.service.impl.SysJobServiceImpl;
import com.gas.quartz.util.ScheduleUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GasSchedulerStartupTest {
    private Scheduler scheduler;
    private final SysJobMapper mapper = mock(SysJobMapper.class);
    private final SysJobServiceImpl service = new SysJobServiceImpl();

    public static class ForeignJob implements Job {
        public void execute(JobExecutionContext context) { throw new AssertionError("Fixture must remain in standby"); }
    }

    @BeforeEach void createScheduler() throws Exception {
        var settings = new Properties();
        settings.setProperty("org.quartz.scheduler.instanceName", "owned-" + UUID.randomUUID());
        settings.setProperty("org.quartz.threadPool.threadCount", "1");
        settings.setProperty("org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore");
        scheduler = new StdSchedulerFactory(settings).getScheduler();
        ReflectionTestUtils.setField(service, "scheduler", scheduler);
        ReflectionTestUtils.setField(service, "jobMapper", mapper);
    }

    @AfterEach void close() throws Exception { if (scheduler != null) scheduler.shutdown(true); }

    private SysJob job(long id, String target) {
        var job = new SysJob();
        job.setJobId(id);
        job.setJobGroup("DEFAULT");
        job.setInvokeTarget(target);
        job.setStatus("1");
        job.setCronExpression("0 0 0 * * ?");
        return job;
    }

    @Test void restartReconcilesOnlyOwnedJobsAndSkipsHistoricalExamples() throws Exception {
        var real = job(101, "gasOrderTask.closeExpired()");
        var old = job(102, "gasRemindTask.scanDaily()");
        var demo = job(1, "ryTask.ryNoParams");
        var foreign = JobBuilder.newJob(ForeignJob.class).withIdentity("foreign").storeDurably().build();
        scheduler.addJob(foreign, false);
        ScheduleUtils.createScheduleJob(scheduler, old);
        when(mapper.selectJobAll()).thenReturn(List.of(real, demo));
        service.init();
        service.init();
        assertTrue(scheduler.checkExists(foreign.getKey()));
        assertFalse(scheduler.checkExists(ScheduleUtils.getJobKey(102L, "DEFAULT")));
        assertFalse(scheduler.checkExists(ScheduleUtils.getJobKey(1L, "DEFAULT")));
        assertEquals(TriggerState.PAUSED, scheduler.getTriggerState(ScheduleUtils.getTriggerKey(101L, "DEFAULT")));
        when(mapper.selectJobById(1L)).thenReturn(demo);
        assertFalse(service.run(demo));
        assertThrows(SchedulerException.class, () -> service.resumeJob(demo));
    }

    @Test void sameKeyFromAnotherApplicationIsPreserved() throws Exception {
        var key = ScheduleUtils.getJobKey(101L, "DEFAULT");
        scheduler.addJob(JobBuilder.newJob(ForeignJob.class).withIdentity(key).storeDurably().build(), false);
        when(mapper.selectJobAll()).thenReturn(List.of(job(101, "gasOrderTask.closeExpired()")));
        assertThrows(SchedulerException.class, service::init);
        assertEquals(ForeignJob.class, scheduler.getJobDetail(key).getJobClass());
    }

    @Test void movingToAnOccupiedGroupKeepsThePriorSchedule() throws Exception {
        var previous = job(101, "gasOrderTask.closeExpired()");
        ScheduleUtils.createScheduleJob(scheduler, previous);
        var changed = job(101, previous.getInvokeTarget());
        changed.setJobGroup("OTHER");
        var occupied = ScheduleUtils.getJobKey(101L, "OTHER");
        scheduler.addJob(JobBuilder.newJob(ForeignJob.class).withIdentity(occupied).storeDurably().build(), false);
        assertThrows(SchedulerException.class, () -> service.updateSchedulerJob(changed, previous.getJobGroup()));
        assertEquals(TriggerState.PAUSED, scheduler.getTriggerState(ScheduleUtils.getTriggerKey(101L, "DEFAULT")));
        assertEquals(ForeignJob.class, scheduler.getJobDetail(occupied).getJobClass());
        changed.setJobGroup("NEW");
        service.updateSchedulerJob(changed, previous.getJobGroup());
        assertFalse(scheduler.checkExists(ScheduleUtils.getJobKey(101L, "DEFAULT")));
        assertEquals(TriggerState.PAUSED, scheduler.getTriggerState(ScheduleUtils.getTriggerKey(101L, "NEW")));
    }

    @Test void statusChangesRejectForeignJobsWithMatchingKeys() throws Exception {
        var stored = job(101, "gasOrderTask.closeExpired()");
        var collision = ScheduleUtils.getJobKey(101L, "DEFAULT");
        scheduler.addJob(JobBuilder.newJob(ForeignJob.class).withIdentity(collision).storeDurably().build(), false);
        when(mapper.selectJobById(101L)).thenReturn(stored);
        when(mapper.updateJob(stored)).thenReturn(1);
        assertThrows(SchedulerException.class, () -> service.pauseJob(stored));
        assertThrows(SchedulerException.class, () -> service.resumeJob(stored));
        assertEquals(ForeignJob.class, scheduler.getJobDetail(collision).getJobClass());
    }

    @Test void allowlistedBusinessCommandsExcludeRetiredSamplesAndUnexpectedArguments() {
        for (String target : List.of("gasOrderTask.closeExpired()", "gasOrderTask.recoverReservations",
                "gasRemindTask.scanDaily()", "gasRefundTask.retry()")) assertTrue(ScheduleUtils.whiteList(target));
        assertFalse(ScheduleUtils.whiteList("ryTask.ryNoParams"));
        assertFalse(ScheduleUtils.whiteList("com.gas.quartz.task.RyTask.ryParams('fixture')"));
        assertFalse(ScheduleUtils.whiteList("gasOrderTask.closeExpired('fixture')"));
    }
}
