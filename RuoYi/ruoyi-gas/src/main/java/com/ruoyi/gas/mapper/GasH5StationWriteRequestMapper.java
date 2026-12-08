package com.ruoyi.gas.mapper;

import com.ruoyi.gas.domain.GasH5StationWriteRequest;

public interface GasH5StationWriteRequestMapper
{
    /** 唯一键争用会等待前一事务；绝不覆盖首次提交的内容或结果。 */
    int claim(GasH5StationWriteRequest request);
    GasH5StationWriteRequest selectForUpdate(GasH5StationWriteRequest request);
    int complete(GasH5StationWriteRequest request);
}
