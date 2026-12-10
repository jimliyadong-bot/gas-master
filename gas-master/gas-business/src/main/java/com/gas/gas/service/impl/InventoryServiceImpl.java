package com.gas.gas.service.impl;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.gas.common.exception.ServiceException;
import com.gas.common.utils.StringUtils;
import com.gas.gas.domain.GasInventoryLedger;
import com.gas.gas.domain.GasInventoryPool;
import com.gas.gas.domain.GasPurchaseBatch;
import com.gas.gas.domain.GasPurchaseReceipt;
import com.gas.gas.mapper.GasInventoryLedgerMapper;
import com.gas.gas.mapper.GasInventoryPoolMapper;
import com.gas.gas.mapper.GasPurchaseBatchMapper;
import com.gas.gas.mapper.GasPurchaseReceiptMapper;
import com.gas.gas.service.IGasRemindService;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.mapper.GasInventoryAccountingMapper;
import com.gas.gas.mapper.GasOrderMapper;
import com.gas.gas.domain.GasOrder;
import com.gas.gas.service.IInventoryService;

/**
 * 库存服务实现（Dev_Plan §3.3）
 *
 * <p>站点池 + 到货批次 + 流水三层数据在一次事务内同步变更；
 * 池行 FOR UPDATE 锁保证同站同气种操作串行；流水表唯一键兜底订单动作幂等。</p>
 *
 * @author gas
 */
@Service
public class InventoryServiceImpl implements IInventoryService
{
    private static final Logger log = LoggerFactory.getLogger(InventoryServiceImpl.class);

    @Autowired
    private GasInventoryPoolMapper poolMapper;

    @Autowired
    private GasInventoryLedgerMapper ledgerMapper;

    @Autowired
    private GasPurchaseReceiptMapper receiptMapper;

    @Autowired
    private GasPurchaseBatchMapper batchMapper;

    @Autowired
    private IGasRemindService remindService;

    @Autowired private InventoryAccountingGate accountingGate;
    @Autowired private InventoryAccountingV2Service accountingV2;
    @Autowired private InventoryReservationV2Service reservationV2;
    @Autowired private GasInventoryAccountingMapper accountingMapper;
    @Autowired private GasOrderMapper orderMapper;

    @Override
    @Transactional
    public GasPurchaseReceipt receive(GasPurchaseReceipt receipt)
    {
        accountingGate.requireActive();
        requirePositiveQty(receipt.getQty(), "到货数量");
        GasPurchaseBatch batch = batchMapper.selectBatchByIdForUpdate(receipt.getBatchId());
        if (StringUtils.isNull(batch))
        {
            throw new ServiceException("采购批次不存在或已被删除");
        }
        receipt.setBuyerId(batch.getBuyerId());
        receipt.setStationId(batch.getStationId());
        receipt.setGasType(batch.getGasType());

        if (receipt.getReceivedAt() == null) { throw new ServiceException("到货时间不能为空"); }
        // 锁顺序：采购批次 → 库存池 → 到货记录，与核销的池→到货顺序一致。
        GasInventoryPool pool = lockOrCreatePool(batch.getStationId(), batch.getGasType(), batch.getBuyerId());
        accountingMapper.lockPending(pool.getPoolId());
        // 方案A：累计到货毛量不能超过采购量；销售消耗／调整不恢复到货额度。
        // 当前读避免事务先前查询产生的RR旧快照漏掉刚提交的另一笔到货。
        BigDecimal received = receiptMapper.sumReceivedQtyForUpdate(receipt.getBatchId());
        if (batch.getQty() == null || received.add(receipt.getQty()).compareTo(batch.getQty()) > 0)
        {
            throw new ServiceException("累计到货不能超过采购数量，超出部分请另建采购批次");
        }
        receiptMapper.insertReceipt(receipt);
        poolMapper.addTotalIn(pool.getPoolId(), receipt.getQty());
        Long source = insertLedger(pool.getPoolId(), receipt.getReceiptId(), 0L, LEDGER_IN, receipt.getQty(), null, receipt.getCreateBy());
        Set<Long> touched = accountingV2.allocateAfterSupply(pool.getPoolId(), source, safeOperator(receipt.getCreateBy()));
        scheduleReminders(batch.getStationId(), batch.getGasType(), touched, "补货");
        return receipt;
    }

    @Override
    @Transactional
    public void checkOrderAvailable(Long stationId, String gasType, BigDecimal estimatedQty)
    {
        accountingGate.requireActive();
        requirePositiveQty(estimatedQty, "预计气量");
        // 当前读避开下单事务先前查询形成的RR快照；只锁到创建事务结束，不占用库存。
        GasInventoryPool pool = poolMapper.selectPoolForUpdate(stationId, gasType);
        if (pool == null)
        {
            throw new ServiceException("该站点暂未开放销售（库存未初始化）");
        }
        checkAvailable(pool, estimatedQty);
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void reserve(Long orderId, Long stationId, String gasType, BigDecimal qty, String operator)
    {
        accountingGate.requireActive();
        requirePositiveQty(qty, "预占数量");
        GasOrder order = requireOrderScope(orderId, stationId, gasType);
        if (order.getEstVolume().compareTo(qty) != 0) throw new ServiceException("预占量必须等于订单原价预计量");
        reservationV2.recoverInTransaction(orderId);
    }

    @Override
    @Transactional
    public void release(Long orderId, Long stationId, String gasType, BigDecimal qty, String operator)
    {
        accountingGate.requireActive();
        requireOrderScope(orderId, stationId, gasType);
        accountingV2.release(orderId, qty, safeOperator(operator));
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void consume(Long orderId, Long stationId, String gasType, BigDecimal actualQty, BigDecimal reservedQty, String operator)
    {
        accountingGate.requireActive();
        requireOrderScope(orderId, stationId, gasType);
        reservationV2.recoverInTransaction(orderId);
        Set<Long> touched = accountingV2.consume(orderId, actualQty, safeOperator(operator));
        scheduleReminders(stationId, gasType, touched, "核销");
    }

    @Override
    @Transactional
    public void adjust(Long stationId, String gasType, Long receiptId, BigDecimal qty, String reason, String operator)
    {
        accountingGate.requireActive();
        if (StringUtils.isNull(qty) || qty.compareTo(BigDecimal.ZERO) == 0)
        {
            throw new ServiceException("调整数量不能为0");
        }
        if (reason == null || reason.trim().isEmpty() || reason.length() > 255)
        {
            throw new ServiceException("调整原因必填，且不能超过255字");
        }
        reason = reason.trim();
        GasInventoryPool pool = requirePoolForUpdate(stationId, gasType);
        accountingMapper.lockPending(pool.getPoolId());
        GasPurchaseReceipt receipt = receiptMapper.selectReceiptByIdForUpdate(receiptId);
        if (StringUtils.isNull(receipt) || receipt.getStationId().longValue() != stationId.longValue()
                || !gasType.equals(receipt.getGasType()))
        {
            throw new ServiceException("到货批次不存在或不属于该站点气种");
        }
        if (qty.stripTrailingZeros().scale() > 2)
        {
            throw new ServiceException("调整数量最多保留两位小数");
        }
        // 负调整不能超过批次剩余量
        if (qty.compareTo(BigDecimal.ZERO) < 0 && receipt.getRemain().compareTo(qty.negate()) < 0)
        {
            throw new ServiceException(String.format("调整量(%s)不能超过批次剩余量(%s)", qty, receipt.getRemain()));
        }
        BigDecimal physicalAfter = pool.getTotalIn().add(pool.getAdjusted()).add(qty).subtract(pool.getConsumed());
        // 盘盈允许逐步改善缺口；只有负调整必须维持余额非负并覆盖有效预占。
        if (qty.signum() < 0 && (physicalAfter.compareTo(BigDecimal.ZERO) < 0 || physicalAfter.compareTo(pool.getReserved()) < 0))
        {
            throw new ServiceException("调整后实物库存不能为负，且必须覆盖已支付订单的有效预占");
        }
        receiptMapper.addAdjusted(receiptId, qty);
        poolMapper.addAdjusted(pool.getPoolId(), qty);
        Long source = insertLedger(pool.getPoolId(), receiptId, 0L, LEDGER_ADJUST, qty, reason, operator);
        Set<Long> touched = qty.signum() > 0 ? accountingV2.allocateAfterSupply(pool.getPoolId(), source, safeOperator(operator))
                : Set.of(receipt.getBatchId());
        scheduleReminders(stationId, gasType, touched, "调整");
    }

    @Override
    public List<GasInventoryPool> selectPoolList(GasInventoryPool pool)
    {
        return poolMapper.selectPoolList(pool);
    }

    @Override
    public GasInventoryPool selectPoolById(Long poolId)
    {
        return poolMapper.selectPoolById(poolId);
    }

    @Override
    public GasInventoryPool selectPoolByStationGas(Long stationId, String gasType)
    {
        GasInventoryPool query = new GasInventoryPool();
        query.setStationId(stationId);
        query.setGasType(gasType);
        List<GasInventoryPool> list = poolMapper.selectPoolList(query);
        return list.isEmpty() ? null : list.get(0);
    }

    @Override
    public int updateAlertThreshold(Long poolId, BigDecimal threshold)
    {
        if (threshold != null && (threshold.signum() < 0 || threshold.stripTrailingZeros().scale() > 2
                || threshold.compareTo(new BigDecimal("999999999999.99")) > 0))
        {
            throw new ServiceException("预警值须为非负数，最多12位整数2位小数；留空关闭");
        }
        return poolMapper.updateAlert(poolId, threshold);
    }

    @Override
    public List<GasPurchaseReceipt> selectReceiptListOfPool(Long stationId, String gasType)
    {
        GasPurchaseReceipt query = new GasPurchaseReceipt();
        query.setStationId(stationId);
        query.setGasType(gasType);
        return receiptMapper.selectReceiptList(query);
    }

    @Override
    public List<GasInventoryLedger> selectLedgerList(GasInventoryLedger ledger)
    {
        return ledgerMapper.selectLedgerList(ledger);
    }

    /**
     * 锁定站点池（入库时池可能不存在，先建后锁，uk_station_gas 兜底并发）
     */
    private GasInventoryPool lockOrCreatePool(Long stationId, String gasType, Long buyerId)
    {
        GasInventoryPool pool = poolMapper.selectPoolForUpdate(stationId, gasType);
        if (StringUtils.isNotNull(pool))
        {
            requireSameBuyer(pool, buyerId);
            return pool;
        }
        GasInventoryPool create = new GasInventoryPool();
        create.setStationId(stationId);
        create.setBuyerId(buyerId);
        create.setGasType(gasType);
        try
        {
            poolMapper.insertPool(create);
            return create;
        }
        catch (DuplicateKeyException e)
        {
            // 并发建池：回读并加锁
            pool = poolMapper.selectPoolForUpdate(stationId, gasType);
            if (StringUtils.isNull(pool))
            {
                throw new ServiceException("库存池创建失败，请重试");
            }
            requireSameBuyer(pool, buyerId);
            return pool;
        }
    }

    private void requireSameBuyer(GasInventoryPool pool, Long buyerId)
    {
        if (!pool.getBuyerId().equals(buyerId))
        {
            throw new ServiceException("库存池与采购批次归属不一致，请先核查站点采购商变更");
        }
    }

    private GasInventoryPool requirePoolForUpdate(Long stationId, String gasType)
    {
        GasInventoryPool pool = poolMapper.selectPoolForUpdate(stationId, gasType);
        if (StringUtils.isNull(pool))
        {
            throw new ServiceException("该站点尚无库存（请先登记采购到货）");
        }
        return pool;
    }

    private void checkAvailable(GasInventoryPool pool, BigDecimal qty)
    {
        BigDecimal available = pool.getTotalIn().add(pool.getAdjusted())
                .subtract(pool.getConsumed()).subtract(pool.getReserved());
        if (available.compareTo(qty) < 0)
        {
            throw new ServiceException(String.format("站点可用库存不足：可用 %s，需要 %s", available, qty));
        }
    }

    private void requirePositiveQty(BigDecimal qty, String name)
    {
        if (StringUtils.isNull(qty) || qty.compareTo(BigDecimal.ZERO) <= 0)
        {
            throw new ServiceException(name + "必须大于0");
        }
        if (qty.stripTrailingZeros().scale() > 2)
        {
            throw new ServiceException(name + "最多保留两位小数");
        }
    }

    /** 提醒在核心库存事务提交后执行，异常不得影响库存事实 */
    private void scheduleReminders(Long stationId, String gasType, Set<Long> touched, String action)
    {
        List<Long> batchIds = List.copyOf(touched);
        if (!TransactionSynchronizationManager.isSynchronizationActive())
        {
            runReminders(stationId, gasType, batchIds, action);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization()
        {
            @Override
            public void afterCommit()
            {
                runReminders(stationId, gasType, batchIds, action);
            }
        });
    }

    private void runReminders(Long stationId, String gasType, List<Long> batchIds, String action)
    {
        for (int start = 0; start < batchIds.size(); start += IGasRemindService.BATCH_PAGE_SIZE) {
            int end = Math.min(batchIds.size(), start + IGasRemindService.BATCH_PAGE_SIZE);
            try {
                remindService.onBatchRemainChanged(stationId, gasType, batchIds.subList(start, end));
            } catch (RuntimeException failure) {
                log.warn("{}后批次提醒检查失败 stationId={} gasType={} batchCount={} type={}",
                        action, stationId, gasType, end - start, failure.getClass().getSimpleName());
            }
        }
        try
        {
            remindService.checkPoolAlert(stationId, gasType);
        }
        catch (Exception e)
        {
            log.error("{}后库存提醒检查失败: stationId={}, gasType={}", action, stationId, gasType, e);
        }
    }

    private GasOrder requireOrderScope(Long orderId, Long stationId, String gasType)
    {
        GasOrder order = orderMapper.selectOrderByIdForUpdate(orderId);
        if (order == null || !java.util.Objects.equals(order.getStationId(), stationId) || !java.util.Objects.equals(order.getGasType(), gasType))
            throw new ServiceException("订单与库存站点气种不一致");
        return order;
    }

    private String safeOperator(String operator) { return StringUtils.isEmpty(operator) ? "system" : operator; }

    private Long insertLedger(Long poolId, Long receiptId, Long orderId, String bizType, BigDecimal qty, String reason, String operator)
    {
        GasInventoryLedger ledger = new GasInventoryLedger();
        ledger.setPoolId(poolId);
        ledger.setReceiptId(StringUtils.isNull(receiptId) ? 0L : receiptId);
        ledger.setOrderId(StringUtils.isNull(orderId) ? 0L : orderId);
        ledger.setBizType(bizType);
        ledger.setQty(qty);
        ledger.setReason(reason);
        ledger.setOperator(StringUtils.isEmpty(operator) ? "system" : operator);
        if (ledgerMapper.insertLedger(ledger) != 1 || ledger.getLedgerId() == null) throw new ServiceException("库存流水写入失败");
        return ledger.getLedgerId();
    }
}
