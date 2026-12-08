package com.ruoyi.gas.task;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.mapper.GasRefundMapper;
import com.ruoyi.gas.service.impl.RefundDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Candidate Quartz entry gasRefundTask.retry(); no @Scheduled or sys_job installation/activation here. */
@Component("gasRefundTask")
public class GasRefundTask {
    private static final Logger log=LoggerFactory.getLogger(GasRefundTask.class);
    public record Batch(int scanned,int claimed,int deferred) { }
    private final GasRefundMapper refunds;
    private final RefundDispatcher dispatcher;
    public GasRefundTask(GasRefundMapper refunds,RefundDispatcher dispatcher){this.refunds=refunds;this.dispatcher=dispatcher;}
    /** Counts are dispatch work, NEVER counts of money returned. */
    public Batch retry() {
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Refund task must start outside a transaction");
        final java.util.List<Long> ids;
        try {ids=refunds.dueIds();}
        catch(RuntimeException unavailable){throw new ServiceException("退款补偿扫描暂不可用，未派发");}
        int claimed=0,deferred=0;
        for(Long id:ids) {
            try {
                RefundDispatcher.Result result=dispatcher.dispatch(id);
                if(result.claimed()) {
                    claimed++;
                    if(result.failure()!=null || result.outcome()==null)deferred++;
                }
            } catch(RuntimeException unavailable) {deferred++;} // Metadata persistence failed: keep intent for later scan.
        }
        if(deferred>0)log.warn("退款补偿存在待重试记录：scanned={},claimed={},deferred={}",ids.size(),claimed,deferred);
        return new Batch(ids.size(),claimed,deferred);
    }
}
