package com.gas.gas.service.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.gas.common.exception.ServiceException;
import com.gas.common.utils.DateUtils;
import com.gas.common.utils.StringUtils;
import com.gas.gas.domain.GasGun;
import com.gas.gas.domain.GasGunPrice;
import com.gas.gas.mapper.GasGunMapper;
import com.gas.gas.mapper.GasGunPriceMapper;
import com.gas.gas.service.IGasGunPriceService;

/**
 * 枪价 服务实现
 *
 * <p>只增不改：新增价格时自动结束旧价（effective_to = 新价生效时间）；
 * 只允许删除每支枪最新一条价格，删除后自动恢复上一条为当前有效。</p>
 *
 * @author gas
 */
@Service
public class GasGunPriceServiceImpl implements IGasGunPriceService
{
    @Autowired
    private GasGunPriceMapper priceMapper;

    @Autowired
    private GasGunMapper gunMapper;

    @Override
    public List<GasGunPrice> selectPriceList(GasGunPrice price)
    {
        return priceMapper.selectPriceList(price);
    }

    @Override
    public GasGunPrice selectPriceById(Long priceId)
    {
        return priceMapper.selectPriceById(priceId);
    }

    @Override
    @Transactional
    public int insertPrice(GasGunPrice price)
    {
        if (price == null || price.getGunId() == null || price.getEffectiveFrom() == null
                || price.getPrice() == null || price.getPrice().signum() <= 0)
        {
            throw new ServiceException("请选择枪号，并填写有效的价格和生效时间");
        }
        // 父行锁覆盖第一条价格尚不存在的情况；先枪后价格，所有价格写入共用此顺序。
        GasGun gun = gunMapper.selectGunByIdForUpdate(price.getGunId());
        if (StringUtils.isNull(gun))
        {
            throw new ServiceException("枪不存在或已被删除");
        }
        price.setEffectiveFrom(java.util.Date.from(price.getEffectiveFrom().toInstant()
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)));
        String fromStr = DateUtils.parseDateToStr(DateUtils.YYYY_MM_DD_HH_MM_SS, price.getEffectiveFrom());
        // 以链尾开口价（可能为当前生效价，也可能为预置的未来价）为基准校验，保证价格链有序
        List<GasGunPrice> chain = priceMapper.selectLatestPricesForUpdate(price.getGunId());
        GasGunPrice latest = chain.isEmpty() ? null : chain.get(0);
        validateTail(chain);
        if (StringUtils.isNotNull(latest) && !price.getEffectiveFrom().after(latest.getEffectiveFrom()))
        {
            throw new ServiceException(String.format("新价生效时间必须晚于已录入价格的最新生效时间（%s）",
                    DateUtils.parseDateToStr(DateUtils.YYYY_MM_DD_HH_MM_SS, latest.getEffectiveFrom())));
        }
        // 新价生效时自动结束旧价，历史保留
        if (StringUtils.isNotNull(latest))
        {
            requireChanged(priceMapper.closePrice(latest.getPriceId(), fromStr));
        }
        try
        {
            return priceMapper.insertPrice(price);
        }
        catch (DuplicateKeyException e)
        {
            // 唯一键仍为兜底，价格链顺序由枪行锁与当前读保证。
            throw new ServiceException("调价保存冲突（可能有人在同时调价），请刷新后重试");
        }
    }

    @Override
    @Transactional
    public int deletePriceByIds(Long[] priceIds)
    {
        if (priceIds == null || priceIds.length == 0) return 0;
        // 非锁定查询仅用于定位不可变的 gun_id；拿齐有序枪锁后重新读取价格。
        Map<Long, Long> targets = new TreeMap<>();
        for (Long priceId : priceIds)
        {
            if (priceId == null || priceId <= 0) throw new ServiceException("价格编号无效");
            GasGunPrice hint = priceMapper.selectPriceById(priceId);
            if (hint != null) targets.put(priceId, hint.getGunId());
        }
        for (Long gunId : new TreeSet<>(targets.values()))
        {
            if (gunMapper.selectGunByIdForUpdate(gunId) == null)
                throw new ServiceException("枪不存在或已被删除，请刷新后重试");
        }
        // 待重开的上一条价格：必须先删链尾再重开，否则同枪两条开口价触发 uk_gun_current 唯一键冲突
        Map<Long, String> reopen = new TreeMap<>();
        List<Long> deleteIds = new ArrayList<>();
        for (Map.Entry<Long, Long> target : targets.entrySet())
        {
            GasGunPrice price = priceMapper.selectPriceByIdForUpdate(target.getKey());
            if (StringUtils.isNull(price))
            {
                continue;
            }
            if (!target.getValue().equals(price.getGunId())) throw new ServiceException("价格归属已变化，请刷新后重试");
            List<GasGunPrice> chain = priceMapper.selectLatestPricesForUpdate(price.getGunId());
            validateTail(chain);
            if (chain.isEmpty() || !chain.get(0).getPriceId().equals(price.getPriceId()))
            {
                throw new ServiceException("存在更新的价格记录，只能删除每支枪最新的一条价格");
            }
            deleteIds.add(price.getPriceId());
            if (chain.size() > 1)
            {
                reopen.put(chain.get(1).getPriceId(),
                        DateUtils.parseDateToStr(DateUtils.YYYY_MM_DD_HH_MM_SS, price.getEffectiveFrom()));
            }
        }
        if (deleteIds.isEmpty()) return 0;
        int rows = priceMapper.deletePriceByIds(deleteIds.toArray(Long[]::new));
        if (rows != deleteIds.size()) throw new ServiceException("价格记录已变化，请刷新后重试");
        for (Map.Entry<Long, String> entry : reopen.entrySet())
        {
            requireChanged(priceMapper.reopenPrice(entry.getKey(), entry.getValue()));
        }
        return rows;
    }

    private void validateTail(List<GasGunPrice> chain)
    {
        if (chain.isEmpty()) return;
        GasGunPrice tail = chain.get(0);
        if (tail.getEffectiveTo() != null || (chain.size() > 1
                && (!tail.getEffectiveFrom().after(chain.get(1).getEffectiveFrom())
                    || !tail.getEffectiveFrom().equals(chain.get(1).getEffectiveTo()))))
            throw new ServiceException("现有价格有效期不连续，请先核对价格历史");
    }

    private void requireChanged(int rows)
    {
        if (rows != 1) throw new ServiceException("价格记录已变化，请刷新后重试");
    }

    @Override
    public GasGunPrice selectCurrentPriceByGunId(Long gunId)
    {
        return priceMapper.selectCurrentPriceByGunId(gunId);
    }
}
