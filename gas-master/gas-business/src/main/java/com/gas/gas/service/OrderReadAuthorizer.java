package com.gas.gas.service;

/** Resolve the intersection of fresh operation-specific scopes. Null means explicitly authorized ALL. */
public interface OrderReadAuthorizer {
    Long requireStation(String... permissions);

    /** Runs on the authorization target, catching expected denial before its transaction interceptor.
     * Mandatory authorization continues to throw and roll back through requireStation(). */
    default StationReadScope probeStation(String... permissions) {
        try { return StationReadScope.granted(requireStation(permissions)); }
        catch (com.gas.common.exception.ServiceException denied) { return StationReadScope.denied(); }
    }
}
