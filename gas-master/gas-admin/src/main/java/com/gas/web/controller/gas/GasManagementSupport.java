package com.gas.web.controller.gas;

import java.util.*;
import java.util.function.Supplier;
import jakarta.servlet.http.HttpServletResponse;
import com.github.pagehelper.PageHelper;
import com.gas.common.core.page.TableSupport;
import com.gas.common.exception.ServiceException;
import com.gas.common.utils.poi.ExcelUtil;
import com.gas.gas.domain.*;
import com.gas.gas.mapper.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Scoped parent lookups and bounded exports shared only by the management controllers. */
@Component
public class GasManagementSupport {
    private final GasStationAccess access;
    private final GasPurchaseBatchMapper batches;
    private final GasPurchasePaymentMapper payments;
    private final GasInventoryPoolMapper pools;
    public GasManagementSupport(GasStationAccess access,GasPurchaseBatchMapper batches,GasPurchasePaymentMapper payments,GasInventoryPoolMapper pools) {
        this.access=access;this.batches=batches;this.payments=payments;this.pools=pools;
    }
    public GasPurchaseBatch batch(Long id,boolean lock,String... permissions) {
        Long scope=access.scopedStationId(permissions);
        if(id==null || id<=0)throw new ServiceException("采购批次编号无效");
        if(lock && (!TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isCurrentTransactionReadOnly()))
            throw new ServiceException("批次写入必须在事务内校验归属");
        var batch=lock?batches.selectBatchByIdForUpdate(id):batches.selectBatchById(id);
        GasStationAccess.check(scope,batch==null?null:batch.getStationId());
        return batch;
    }
    public GasInventoryPool pool(Long id,String... permissions) {
        Long scope=access.scopedStationId(permissions);
        if(id==null || id<=0)throw new ServiceException("库存池编号无效");
        var pool=pools.selectPoolById(id);
        GasStationAccess.check(scope,pool==null?null:pool.getStationId());
        return pool; // Pool station/gas identity is immutable; adjust still locks pool->pending->receipt in its service.
    }
    public void lockPaymentBatches(Long[] ids,String... permissions) {
        access.scopedStationId(permissions);
        SortedSet<Long> parents=new TreeSet<>();
        for(Long id:ids) {
            var payment=payments.selectPaymentById(id);
            if(payment==null)throw new ServiceException("付款登记不存在或已删除");
            parents.add(payment.getBatchId()); // payment.batch_id is immutable; lock parents before child deletions.
        }
        for(Long parent:parents)batch(parent,true,permissions);
    }
    /** Row buttons are only hints; every write still reauthorizes and checks the real parent. */
    public <T extends com.gas.common.core.domain.BaseEntity> List<T> actions(List<T> rows,java.util.function.Function<T,Long> station,String list,String... operations) {
        Map<String,Long> scopes=new HashMap<>();
        for(String operation:operations) {
            try { scopes.put(operation,access.scopedStationId(list,operation)); }
            catch(ServiceException denied) { scopes.put(operation,-1L); }
        }
        for(T row:rows) {
            Map<String,Boolean> hints=new HashMap<>();
            scopes.forEach((operation,scope)->hints.put(operation,station.apply(row)!=null && (scope==null || scope.equals(station.apply(row)))));
            row.getParams().put("m5Actions",hints);
        }
        return rows;
    }
    public static Long[] ids(String text) {
        if(text==null || !text.matches("[1-9][0-9]*(,[1-9][0-9]*){0,99}"))throw new ServiceException("请选择1至100个有效编号");
        try {
            var ids=Arrays.stream(text.split(",")).map(Long::valueOf).sorted().toArray(Long[]::new);
            if(new HashSet<>(Arrays.asList(ids)).size()!=ids.length)throw new ServiceException("编号不能重复");
            return ids;
        } catch(NumberFormatException e){throw new ServiceException("编号超出范围");}
    }
    public static void page() {
        var page=TableSupport.buildPageRequest();
        if(page.getPageNum()==null || page.getPageNum()<1 || page.getPageNum()>100000 || page.getPageSize()==null || page.getPageSize()<1 || page.getPageSize()>100)
            throw new ServiceException("页码或每页条数无效（最多100条）");
        PageHelper.startPage(page.getPageNum(),page.getPageSize()).setReasonable(false); // Fixed mapper ordering, no client SQL sort.
    }
    public static <T> List<T> exportRows(Supplier<List<T>> query) {
        List<T> rows;
        try { PageHelper.startPage(1,5001,false); rows=query.get(); }
        finally { PageHelper.clearPage(); }
        if(rows.size()>5000)throw new ServiceException("最多导出5000条，请缩小筛选范围");
        return rows;
    }
    public static <T> void export(HttpServletResponse response,Class<T> type,Supplier<List<T>> query,String name) {
        List<T> rows = exportRows(query);
        response.setHeader("Cache-Control","no-store");
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        new ExcelUtil<>(type).exportExcel(response,rows,name);
    }
}
