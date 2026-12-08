package com.gas.web.controller.gas;

import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import com.gas.common.exception.ServiceException;
import com.gas.gas.mapper.GasDashboardMapper;
import com.gas.gas.service.OrderReadAuthorizer;
import com.gas.gas.service.StationReadScope;

/** Each module keeps its own fresh operation-granting scope, even on a combined dashboard. */
@Service
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
public class GasDashboardService {
    private final GasDashboardMapper mapper;
    private final GasStationAccess access;
    private final OrderReadAuthorizer orders;
    private final Clock clock = Clock.system(ZoneId.of("Asia/Shanghai"));

    public GasDashboardService(GasDashboardMapper mapper, GasStationAccess access, OrderReadAuthorizer orders) {
        this.mapper=mapper; this.access=access; this.orders=orders;
    }

    public Map<String,Object> read(String period, int trendDays, Long stationId, int inventoryPage) {
        if (!Set.of("TODAY","WEEK","MONTH").contains(period == null ? "" : period)
                || (trendDays!=7 && trendDays!=30) || inventoryPage<1 || inventoryPage>100000
                || (stationId!=null && stationId<=0)) throw new ServiceException("筛选条件无效");
        LocalDate today=LocalDate.now(clock), end=today.plusDays(1);
        LocalDate begin=switch(period) {case "WEEK" -> today.minusDays(6); case "MONTH" -> today.withDayOfMonth(1); default -> today;};
        Map<String,StationReadScope> scopes=new LinkedHashMap<>();
        scopes.put("orders",orders.probeStation("gas:order:list"));
        scopes.put("payment",access.probeStation("gas:payment:list"));
        scopes.put("batch",access.probeStation("gas:batch:list"));
        scopes.put("inventory",access.probeStation("gas:inventory:list"));
        scopes.put("receipt",access.probeStation("gas:receipt:list"));
        scopes.put("shift",access.probeStation("gas:shift:list"));
        boolean all=scopes.values().stream().anyMatch(s->s.allowed() && s.station()==null);
        List<Long> ids=scopes.values().stream().filter(s->s.allowed() && s.station()!=null).map(StationReadScope::station).distinct().toList();
        var stations=mapper.stations(all,ids);
        if(stationId!=null && stations.stream().noneMatch(s->stationId.toString().equals(Objects.toString(s.get("id")))))
            throw new ServiceException("站点不存在或无权访问");
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("stations",stations); result.put("begin",begin.toString()); result.put("end",today.toString());
        result.put("updatedAt",LocalDateTime.now(clock).toString());
        Map<String,Boolean> allowed=new LinkedHashMap<>();
        scopes.forEach((key,value)->allowed.put(key,value.includes(stationId)));
        result.put("allowed",allowed);
        if(allowed.get("orders")) {
            Long station=scopes.get("orders").effective(stationId);
            var sales=new LinkedHashMap<>(mapper.sales(station,begin,end));
            LocalDate trendBegin=today.minusDays(trendDays-1);
            var facts=mapper.trend(station,trendBegin,end);
            Map<String,Map<String,Object>> byDay=new HashMap<>();
            facts.forEach(row->byDay.put(row.get("day").toString(),row));
            List<Map<String,Object>> trend=new ArrayList<>();
            for(LocalDate day=trendBegin; day.isBefore(end); day=day.plusDays(1))
                trend.add(byDay.getOrDefault(day.toString(),Map.of("day",day.toString(),"received",0,"refunded",0)));
            sales.put("trend",trend); sales.put("hasActivity",!facts.isEmpty());
            sales.put("todos",mapper.orderTodos(station)); result.put("orders",sales);
        }
        if(allowed.get("payment")) result.put("purchasePaid",mapper.purchasePaid(scopes.get("payment").effective(stationId),begin,end));
        if(allowed.get("batch")) result.put("pendingReceipts",mapper.pendingReceipts(scopes.get("batch").effective(stationId)));
        if(allowed.get("inventory")) {
            Long station=scopes.get("inventory").effective(stationId);
            long total=mapper.inventoryCount(station);
            int page=(int)Math.min(inventoryPage,Math.max(1,(total+9)/10));
            result.put("inventory",Map.of("rows",mapper.inventory(station,(page-1)*10),"total",total,"page",page));
        }
        return result;
    }

}
