package com.gas.gas.mapper;

import java.util.List;
import com.gas.gas.domain.GasOrderLog;

/**
 * 订单状态日志 数据层
 *
 * @author gas
 */
public interface GasOrderLogMapper
{
    public List<GasOrderLog> selectLogsByOrderId(Long orderId);

    public int insertLog(GasOrderLog log);
}
