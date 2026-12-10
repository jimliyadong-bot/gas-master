package com.gas.gas.service.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Date;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import com.gas.common.utils.StringUtils;
import com.gas.gas.domain.GasBuyer;
import com.gas.gas.domain.GasInventoryPool;
import com.gas.gas.domain.GasRemind;
import com.gas.gas.mapper.GasBuyerMapper;
import com.gas.gas.mapper.GasInventoryPoolMapper;
import com.gas.gas.mapper.GasRemindMapper;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.IGasRemindService;
import com.gas.gas.sms.ISmsSender;

/**
 * 提醒服务实现（Dev_Plan §3.7）
 *
 * <p>规则：即将用完/已用完各 1 次；用完未开票每 N 天 1 次最多 M 次；
 * 库存预警跌破触发一次、回升后重新武装；免打扰时段（21:00–8:00）推迟到 8:00 发送。</p>
 *
 * @author gas
 */
@Service
public class GasRemindServiceImpl implements IGasRemindService
{
    private static final Logger log = LoggerFactory.getLogger(GasRemindServiceImpl.class);

    public static final String TYPE_BATCH_NEAR_EMPTY = "BATCH_NEAR_EMPTY";
    public static final String TYPE_BATCH_EMPTY = "BATCH_EMPTY";
    public static final String TYPE_BATCH_UNINVOICED = "BATCH_UNINVOICED";
    public static final String TYPE_STOCK_ALERT = "STOCK_ALERT";

    @Autowired
    private GasRemindMapper remindMapper;

    @Autowired
    private GasBuyerMapper buyerMapper;

    @Autowired
    private GasInventoryPoolMapper poolMapper;

    @Autowired
    private IGasConfigService configService;

    @Autowired
    private ISmsSender smsSender;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onBatchRemainChanged(Long stationId, String gasType, List<Long> batchIds)
    {
        if (stationId == null || gasType == null || batchIds.size() > BATCH_PAGE_SIZE)
            throw new IllegalArgumentException("Invalid batch reminder scope");
        if (!batchIds.isEmpty()) remindMapper.selectBatchBalances(stationId, gasType, batchIds).forEach(this::evaluateBalance);
    }

    private void evaluateBalance(GasRemindMapper.BatchBalance batch)
    {
        if (batch.remaining().signum() <= 0) {
            if (!batch.emptyRecorded()) {
                insertRemind(TYPE_BATCH_EMPTY, batch.buyerId(), batch.stationId(), batch.batchId(), 0L, 1,
                        String.format("批次[%s]气量已用完，请及时安排开票", batch.batchNo()));
            }
            return;
        }
        BigDecimal threshold = batch.quantity().multiply(batch.ratio()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        if (!batch.nearRecorded() && batch.remaining().compareTo(threshold) <= 0) {
            insertRemind(TYPE_BATCH_NEAR_EMPTY, batch.buyerId(), batch.stationId(), batch.batchId(), 0L, 1,
                    String.format("批次[%s]剩余 %s（不足采购量的%s%%），请及时安排开票",
                            batch.batchNo(), batch.remaining(), batch.ratio().stripTrailingZeros().toPlainString()));
        }
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void checkPoolAlert(Long stationId, String gasType)
    {
        GasInventoryPool pool = poolMapper.selectAlertForUpdate(stationId, gasType);
        if (pool != null) checkSinglePool(pool);
    }

    private void checkSinglePool(GasInventoryPool pool)
    {
        if (StringUtils.isNull(pool.getAlertThreshold()))
        {
            return;
        }
        BigDecimal available = pool.getTotalIn().add(pool.getAdjusted())
                .subtract(pool.getConsumed()).subtract(pool.getReserved());
        boolean below = available.compareTo(pool.getAlertThreshold()) <= 0;
        if (below && pool.getAlertArmed() == 1)
        {
            // 跌破预警值：触发一次并解除武装；seq 递增防重复
            poolMapper.updateAlertArmed(pool.getPoolId(), 0);
            int seq = remindMapper.countByType(TYPE_STOCK_ALERT, 0L, pool.getPoolId()) + 1;
            insertRemind(TYPE_STOCK_ALERT, pool.getBuyerId(), pool.getStationId(), 0L, pool.getPoolId(), seq,
                    String.format("站点[%s]%s可用余量 %s，已低于预警值 %s",
                            pool.getStationName(), pool.getGasType(), available, pool.getAlertThreshold()));
        }
        else if (!below && pool.getAlertArmed() == 0)
        {
            // 回升到阈值以上：重新武装，下次跌破再提醒
            poolMapper.updateAlertArmed(pool.getPoolId(), 1);
        }
    }

    @Override
    public void scanDaily()
    {
        long poolCursor = 0;
        while (true) {
            long after = poolCursor;
            List<GasInventoryPool> page = transactionTemplate.execute(status -> {
                var pools = poolMapper.selectAlertPage(after);
                pools.forEach(this::checkSinglePool);
                return pools;
            });
            if (page.isEmpty()) break;
            poolCursor = page.get(page.size() - 1).getPoolId();
        }

        long batchCursor = 0;
        while (true) {
            long after = batchCursor;
            List<GasRemindMapper.InvoiceCandidate> page = transactionTemplate.execute(status -> {
                var candidates = remindMapper.selectInvoicePage(after);
                candidates.forEach(this::checkInvoice);
                return candidates;
            });
            if (page.isEmpty()) break;
            batchCursor = page.get(page.size() - 1).batchId();
        }

        if (!smsSender.remindersEnabled()) return;
        long sendCursor = 0;
        while (true) {
            var pending = remindMapper.selectPendingPage(sendCursor);
            if (pending.isEmpty()) break;
            pending.forEach(this::sendSingle);
            sendCursor = pending.get(pending.size() - 1).getRemindId();
        }
    }

    private void checkInvoice(GasRemindMapper.InvoiceCandidate candidate)
    {
        // The daily invoice page already has the balance. Recover missed alerts only for actual receipts.
        if (candidate.hasReceipts()) {
            evaluateBalance(new GasRemindMapper.BatchBalance(candidate.batchId(), candidate.batchNo(), candidate.stationId(),
                    candidate.buyerId(), candidate.quantity(), candidate.remaining(), candidate.ratio(),
                    candidate.emptyAt() != null, candidate.nearRecorded()));
        }
        if (candidate.emptyAt() == null || candidate.remaining().signum() != 0) return;
        long elapsed = Duration.between(candidate.emptyAt().toInstant(), java.time.Instant.now()).toDays();
        if (candidate.nextSeq() <= candidate.maxCount() && elapsed >= (long) candidate.nextSeq() * candidate.days()) {
            insertRemind(TYPE_BATCH_UNINVOICED, candidate.buyerId(), candidate.stationId(),
                    candidate.batchId(), 0L, candidate.nextSeq(),
                    String.format("批次[%s]已用完 %d 天仍未开票，请及时处理", candidate.batchNo(), elapsed));
        }
    }

    /** 真实提醒模板/持久派发尚未接线时保持待发，不能借验证码通道发自由文本或伪报SENT。 */
    private void sendSingle(GasRemind remind)
    {
        if (!smsSender.remindersEnabled()) return;
        try
        {
            GasBuyer buyer = buyerMapper.selectBuyerById(remind.getBuyerId());
            String phones = StringUtils.isNotNull(buyer) ? buyer.getNotifyPhones() : "";
            boolean allOk = true;
            if (StringUtils.isNotEmpty(phones))
            {
                for (String phone : phones.split(","))
                {
                    allOk &= smsSender.send(phone, remind.getRemindType(), remind.getContent(), remind.getRemindType());
                }
            }
            remindMapper.updateStatus(remind.getRemindId(), allOk ? "SENT" : "FAILED");
        }
        catch (Exception e)
        {
            log.error("提醒发送失败: remindId={}", remind.getRemindId(), e);
        }
    }

    @Override
    public List<GasRemind> selectRemindList(GasRemind remind)
    {
        return remindMapper.selectRemindList(remind);
    }

    private void insertRemind(String type, Long buyerId, Long stationId, Long batchId, Long poolId, int seq, String content)
    {
        GasRemind remind = new GasRemind();
        remind.setRemindType(type);
        remind.setBuyerId(buyerId);
        remind.setStationId(stationId);
        remind.setBatchId(batchId);
        remind.setPoolId(poolId);
        remind.setSeq(seq);
        remind.setContent(content);
        remind.setPlanSendAt(calcPlanSendAt(new Date()));
        try
        {
            remindMapper.insertRemind(remind);
        }
        catch (DuplicateKeyException e)
        {
            // uk_remind 兜底并发防重，静默忽略
        }
    }

    /**
     * 免打扰（gas_config sms.quiet.* 默认 21:00–8:00）：区间内触发的推迟到 8:00 发送
     */
    private Date calcPlanSendAt(Date now)
    {
        LocalDateTime dt = LocalDateTime.ofInstant(now.toInstant(), java.time.ZoneId.systemDefault());
        LocalTime quietStart = parse(configService.selectConfigValue("sms.quiet.start", "21:00"));
        LocalTime quietEnd = parse(configService.selectConfigValue("sms.quiet.end", "08:00"));
        LocalTime time = dt.toLocalTime();
        boolean inQuiet = time.isAfter(quietStart) || time.isBefore(quietEnd) || time.equals(quietStart);
        if (!inQuiet)
        {
            return now;
        }
        LocalDateTime sendAt = dt.toLocalDate().atTime(quietEnd);
        if (!time.isBefore(quietEnd))
        {
            sendAt = sendAt.plusDays(1);
        }
        return Date.from(sendAt.atZone(java.time.ZoneId.systemDefault()).toInstant());
    }

    private LocalTime parse(String hhmm)
    {
        String[] parts = hhmm.split(":");
        return LocalTime.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
    }
}
