package com.gas.gas.service.impl;

import java.time.LocalDate;
import java.util.*;
import com.gas.common.exception.ServiceException;
import com.gas.gas.domain.GasOrderReadRow;
import com.gas.gas.mapper.GasOrderReadMapper;
import com.gas.gas.service.OrderReadAuthorizer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Read-only, one RR snapshot per request. Every path resolves its own operation-specific scope. */
@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class OrderReadService {
    public static final String LIST="gas:order:list",QUERY="gas:order:query",EXPORT="gas:order:export";
    public static final int EXPORT_LIMIT=5000;
    public enum Kind { PAYMENTS, REFUNDS, VERIFICATIONS, LOGS, ALLOCATIONS }
    public record Page<T>(List<T> rows,long total) { }
    public record Filter(String orderNo,Long buyerId,Long stationId,String memberPhone,String status,String gasType,
                         String timeBasis,LocalDate beginDate,LocalDate endDate,boolean pendingOnly) {
        public static Filter parse(Map<String,String> input) {
            try {
                String no=optional(input,"orderNo"),phone=optional(input,"memberPhone"),state=optional(input,"status"),gas=optional(input,"gasType");
                require(no==null || no.matches("[A-Za-z0-9_-]{1,64}"),"订单号格式不合法");
                require(phone==null || phone.matches("[0-9]{11}"),"请输入完整11位手机号");
                require(state==null || Set.of("WAIT_CONFIRM","WAIT_PAY","PAID","DRILL_READY","DRILL_DONE","COMPLETED","CLOSED","REFUNDING","REFUNDED").contains(state),"订单状态不合法");
                require(gas==null || Set.of("CNG","LNG").contains(gas),"气种不合法");
                String basis=optional(input,"timeBasis");if(basis==null)basis="CREATE";
                require(Set.of("CREATE","PAID","DRILL_READY","DRILL_DONE","COMPLETED").contains(basis),"日期维度不合法");
                LocalDate begin=date(optional(input,"beginDate")),end=date(optional(input,"endDate"));
                require(begin==null || end==null || !begin.isAfter(end),"开始日期不得晚于结束日期");
                String pending=optional(input,"pendingOnly");require(pending==null || Set.of("true","false").contains(pending),"待分摊筛选不合法");
                return new Filter(no,id(optional(input,"buyerId")),id(optional(input,"stationId")),phone,state,gas,basis,begin,end,"true".equals(pending));
            } catch(java.time.DateTimeException | NumberFormatException invalid){throw new ServiceException("日期或编号格式不合法");}
        }
        private static String optional(Map<String,String> input,String key){String value=input.get(key);return value==null || value.isBlank()?null:value.trim();}
        private static Long id(String s){if(s==null)return null;require(s.matches("[1-9][0-9]{0,18}"),"编号格式不合法");return Long.valueOf(s);}
        private static LocalDate date(String s){if(s==null)return null;require(s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"),"日期格式不合法");LocalDate date=LocalDate.parse(s);require(date.getYear()>=1900 && date.getYear()<=9998,"日期超出范围");return date;}
    }
    private final GasOrderReadMapper mapper;
    private final OrderReadAuthorizer auth;
    public OrderReadService(GasOrderReadMapper mapper,OrderReadAuthorizer auth){this.mapper=mapper;this.auth=auth;}
    public Page<GasOrderReadRow> list(Map<String,String> input,int page,int size) {
        Long scope=auth.requireStation(LIST);Filter filter=Filter.parse(input);int offset=offset(page,size);
        long total=mapper.count(filter,scope);
        return new Page<>(mapper.rows(filter,scope,offset,size),total);
    }
    public List<GasOrderReadRow> export(Map<String,String> input) {
        Long scope=auth.requireStation(LIST,EXPORT);Filter filter=Filter.parse(input);
        require(mapper.count(filter,scope)<=EXPORT_LIMIT,"单次最多导出5000条，请缩小筛选范围");
        return mapper.rows(filter,scope,0,EXPORT_LIMIT);
    }
    public GasOrderReadRow detail(String orderNo) {return requireOrder(orderNo,auth.requireStation(LIST,QUERY));}
    public Page<Map<String,Object>> records(String orderNo,String kind,int page,int size) {
        Long scope=auth.requireStation(LIST,QUERY);requireOrder(orderNo,scope);int offset=offset(page,size);
        Kind selected;
        try {selected=Kind.valueOf(kind);}catch(IllegalArgumentException | NullPointerException invalid){throw new ServiceException("追溯类型不合法");}
        return new Page<>(mapper.records(orderNo,scope,selected.name(),offset,size),mapper.countRecords(orderNo,scope,selected.name()));
    }
    private GasOrderReadRow requireOrder(String no,Long scope) {
        Filter filter=Filter.parse(Map.of("orderNo",no==null?"":no));require(filter.orderNo()!=null,"订单号不能为空");
        var rows=mapper.rows(filter,scope,0,1);require(rows.size()==1,"订单不存在或无权访问");return rows.get(0);
    }
    private static int offset(int page,int size) {
        require(page>=1 && page<=100000 && size>=1 && size<=100,"分页范围不合法");return (page-1)*size;
    }
    private static void require(boolean condition,String message){if(!condition)throw new ServiceException(message);}
}
