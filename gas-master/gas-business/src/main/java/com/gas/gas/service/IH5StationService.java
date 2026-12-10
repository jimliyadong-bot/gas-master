package com.gas.gas.service;

import java.util.Map;
import com.gas.gas.domain.GasPurchaseBatch;
import com.gas.gas.domain.GasPurchaseReceipt;
import com.gas.gas.h5.H5StationRequests.CreateBatch;
import com.gas.gas.h5.H5StationRequests.CreateReceipt;
import com.gas.gas.h5.H5User;

public interface IH5StationService
{
    Map<String, Object> overview(H5User user);
    Map<String, Object> batches(H5User user, int page, int size, String gasType, String batchNo);
    Map<String, Object> batches(H5User user, int page, int size, String gasType, String batchNo, String beginDate, String endDate);
    Map<String, Object> batchDetail(H5User user, Long batchId);
    Map<String, Object> receipts(H5User user, Long batchId, int page, int size);
    GasPurchaseBatch createBatch(H5User user, CreateBatch request);
    GasPurchaseReceipt receive(H5User user, Long batchId, CreateReceipt request);
}
