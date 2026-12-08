package com.ruoyi.gas.service;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.mapper.GasInventoryAccountingMapper;
import org.springframework.stereotype.Component;

/** No flag writer or fallback: only a separately authorized cutover can enable V2. */
@Component
public class InventoryAccountingGate
{
    private final GasInventoryAccountingMapper mapper;
    public InventoryAccountingGate(GasInventoryAccountingMapper mapper) { this.mapper = mapper; }
    public void requireActive()
    {
        if (!"ACTIVE".equals(mapper.lockStage()))
            throw new ServiceException("M2账务尚未完成核对与启用，禁止V2记账");
    }
}
