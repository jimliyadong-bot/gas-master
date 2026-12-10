package com.gas.quartz.util;

import java.util.Set;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import com.gas.common.constant.Constants;
import com.gas.common.constant.ScheduleConstants;
import com.gas.common.exception.job.TaskException;
import com.gas.common.exception.job.TaskException.Code;
import com.gas.common.utils.StringUtils;
import com.gas.common.utils.spring.SpringUtils;
import com.gas.quartz.domain.SysJob;

/**
 * 定时任务工具类
 * 
 * @author ruoyi
 *
 */
public class ScheduleUtils
{
    private static final Set<String> BUSINESS_TASKS = Set.of("gasOrderTask.closeExpired",
            "gasOrderTask.recoverReservations", "gasRemindTask.scanDaily", "gasRefundTask.retry");

    public static boolean isExampleTarget(String target)
    {
        String owner = JobInvokeUtil.getBeanName(target);
        return "ryTask".equals(owner) || "com.gas.quartz.task.RyTask".equals(owner);
    }

    public static boolean isManagedJob(JobDetail detail)
    {
        if (detail == null || (detail.getJobClass() != QuartzJobExecution.class
                && detail.getJobClass() != QuartzDisallowConcurrentExecution.class)) return false;
        Object data = detail.getJobDataMap().get(ScheduleConstants.TASK_PROPERTIES);
        return data instanceof SysJob job && job.getJobId() != null && job.getJobGroup() != null
                && detail.getKey().equals(getJobKey(job.getJobId(), job.getJobGroup()));
    }

    public static boolean managedJobExists(Scheduler scheduler, JobKey key) throws SchedulerException
    {
        JobDetail existing = scheduler.getJobDetail(key);
        if (existing == null) return false;
        if (!isManagedJob(existing)) throw new SchedulerException("调度键已被其他任务占用：" + key);
        return true;
    }

    public static void deleteManagedJob(Scheduler scheduler, JobKey key) throws SchedulerException
    {
        if (managedJobExists(scheduler, key)) scheduler.deleteJob(key);
    }

    /**
     * 得到quartz任务类
     *
     * @param sysJob 执行计划
     * @return 具体执行任务类
     */
    private static Class<? extends Job> getQuartzJobClass(SysJob sysJob)
    {
        boolean isConcurrent = "0".equals(sysJob.getConcurrent());
        return isConcurrent ? QuartzJobExecution.class : QuartzDisallowConcurrentExecution.class;
    }

    /**
     * 构建任务触发对象
     */
    public static TriggerKey getTriggerKey(Long jobId, String jobGroup)
    {
        return TriggerKey.triggerKey(ScheduleConstants.TASK_CLASS_NAME + jobId, jobGroup);
    }

    /**
     * 构建任务键对象
     */
    public static JobKey getJobKey(Long jobId, String jobGroup)
    {
        return JobKey.jobKey(ScheduleConstants.TASK_CLASS_NAME + jobId, jobGroup);
    }

    /**
     * 创建定时任务
     */
    public static void createScheduleJob(Scheduler scheduler, SysJob job) throws SchedulerException, TaskException
    {
        Class<? extends Job> jobClass = getQuartzJobClass(job);
        // 构建job信息
        Long jobId = job.getJobId();
        String jobGroup = job.getJobGroup();
        JobDetail jobDetail = JobBuilder.newJob(jobClass).withIdentity(getJobKey(jobId, jobGroup)).build();

        // 表达式调度构建器
        CronScheduleBuilder cronScheduleBuilder = CronScheduleBuilder.cronSchedule(job.getCronExpression());
        cronScheduleBuilder = handleCronScheduleMisfirePolicy(job, cronScheduleBuilder);

        // 按新的cronExpression表达式构建一个新的trigger
        CronTrigger trigger = TriggerBuilder.newTrigger().withIdentity(getTriggerKey(jobId, jobGroup))
                .forJob(jobDetail).withSchedule(cronScheduleBuilder).build();

        // 放入参数，运行时的方法可以获取
        jobDetail.getJobDataMap().put(ScheduleConstants.TASK_PROPERTIES, job);

        if (CronUtils.getNextExecution(job.getCronExpression()) == null)
        {
            deleteManagedJob(scheduler, jobDetail.getKey());
            return;
        }
        managedJobExists(scheduler, jobDetail.getKey());
        var previousTrigger = scheduler.getTrigger(trigger.getKey());
        if (previousTrigger != null && !jobDetail.getKey().equals(previousTrigger.getJobKey()))
            throw new SchedulerException("触发器已被其他任务占用：" + trigger.getKey());
        scheduler.scheduleJob(jobDetail, Set.of(trigger), true);
        if (job.getStatus().equals(ScheduleConstants.Status.PAUSE.getValue()))
        {
            scheduler.pauseJob(ScheduleUtils.getJobKey(jobId, jobGroup));
        }
    }

    /**
     * 设置定时任务策略
     */
    public static CronScheduleBuilder handleCronScheduleMisfirePolicy(SysJob job, CronScheduleBuilder cb)
            throws TaskException
    {
        switch (job.getMisfirePolicy())
        {
            case ScheduleConstants.MISFIRE_DEFAULT:
                return cb;
            case ScheduleConstants.MISFIRE_IGNORE_MISFIRES:
                return cb.withMisfireHandlingInstructionIgnoreMisfires();
            case ScheduleConstants.MISFIRE_FIRE_AND_PROCEED:
                return cb.withMisfireHandlingInstructionFireAndProceed();
            case ScheduleConstants.MISFIRE_DO_NOTHING:
                return cb.withMisfireHandlingInstructionDoNothing();
            default:
                throw new TaskException("The task misfire policy '" + job.getMisfirePolicy()
                        + "' cannot be used in cron schedule tasks", Code.CONFIG_ERROR);
        }
    }

    /**
     * 检查包名是否为白名单配置
     * 
     * @param invokeTarget 目标字符串
     * @return 结果
     */
    public static boolean whiteList(String invokeTarget)
    {
        if (StringUtils.isBlank(invokeTarget) || isExampleTarget(invokeTarget)) return false;
        String packageName = StringUtils.substringBefore(invokeTarget, "(");
        if (BUSINESS_TASKS.contains(packageName))
        {
            return invokeTarget.equals(packageName) || invokeTarget.equals(packageName + "()");
        }
        int count = StringUtils.countMatches(packageName, ".");
        if (count > 1)
        {
            return isTaskPackage(JobInvokeUtil.getBeanName(invokeTarget));
        }
        String beanName = JobInvokeUtil.getBeanName(invokeTarget);
        if (StringUtils.isBlank(beanName) || !SpringUtils.containsBean(beanName)) return false;
        Object obj = SpringUtils.getBean(beanName);
        String beanPackageName = obj.getClass().getPackage().getName();
        return isTaskPackage(beanPackageName)
                && !StringUtils.startsWithAny(beanPackageName, Constants.JOB_ERROR_STR);
    }

    private static boolean isTaskPackage(String name)
    {
        for (String allowed : Constants.JOB_WHITELIST_STR)
            if (name.equals(allowed) || name.startsWith(allowed + ".")) return true;
        return false;
    }
}
