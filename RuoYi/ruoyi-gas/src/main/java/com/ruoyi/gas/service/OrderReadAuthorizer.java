package com.ruoyi.gas.service;

/** Resolve the intersection of fresh operation-specific scopes. Null means explicitly authorized ALL. */
public interface OrderReadAuthorizer {
    Long requireStation(String... permissions);
}
