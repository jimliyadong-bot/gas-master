package com.ruoyi.gas.mapper;

import java.util.*;
import org.apache.ibatis.annotations.Param;
import com.ruoyi.gas.domain.GasOrderReadRow;
import com.ruoyi.gas.service.impl.OrderReadService.Filter;

/** Read projection only. Scope is supplied separately from client filters by OrderReadService. */
public interface GasOrderReadMapper {
    long count(@Param("f") Filter filter,@Param("scope") Long scope);
    List<GasOrderReadRow> rows(@Param("f") Filter filter,@Param("scope") Long scope,@Param("offset") int offset,@Param("size") int size);
    long countRecords(@Param("no") String orderNo,@Param("scope") Long scope,@Param("kind") String kind);
    List<Map<String,Object>> records(@Param("no") String orderNo,@Param("scope") Long scope,@Param("kind") String kind,@Param("offset") int offset,@Param("size") int size);
}
