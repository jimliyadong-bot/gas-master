package com.ruoyi.gas.service;

import com.ruoyi.common.exception.ServiceException;

/** Trusted server collaborator, never a request-body authorization DTO. */
public interface RefundAdminAuthorizer {
    Authorization requireCurrent();

    /** Immutable authorization snapshot. null stationId means explicitly authorized all-station access. */
    record Authorization(long userId, Long stationId) {
        public Authorization {
            if(userId<=0 || (stationId!=null && stationId<=0))throw new ServiceException("退款后台授权无效");
        }
        public void requireStation(Long target) {
            if(target==null || target<=0 || (stationId!=null && !stationId.equals(target)))
                throw new ServiceException("无权退款其他站点的订单");
        }
        public String operator(){return "admin:"+userId;}
    }
}
