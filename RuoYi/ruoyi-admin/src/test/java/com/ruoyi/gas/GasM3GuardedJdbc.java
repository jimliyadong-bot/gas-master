package com.ruoyi.gas;

import java.lang.reflect.*;
import java.sql.*;

/** Dispatch guard, not a cancellation mechanism. Resource close remains available after expiry.
 * The guard must inspect RAW fence connections, never these wrappers (no recursive checks).
 */
final class GasM3GuardedJdbc {
    @FunctionalInterface interface Check {void run() throws Exception;}
    static Connection wrap(Connection raw,Check check) {
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
            String name=method.getName();
            if(name.equals("unwrap") || name.equals("isWrapperFor"))throw new SQLException("guard wrapper escape prohibited");
            if(name.equals("prepareStatement") || name.equals("prepareCall") || name.equals("createStatement") || name.equals("commit") || name.equals("setAutoCommit") || name.equals("setCatalog"))check.run();
            Object result=invoke(raw,method,args);
            if(result instanceof Statement statement) {
                Class<?> type=statement instanceof CallableStatement?CallableStatement.class:statement instanceof PreparedStatement?PreparedStatement.class:Statement.class;
                return Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
                    String operation=m.getName();
                    if(operation.equals("unwrap") || operation.equals("isWrapperFor"))throw new SQLException("guard wrapper escape prohibited");
                    if(operation.equals("getConnection"))return proxy;
                    if(operation.startsWith("execute") || operation.equals("addBatch"))check.run();
                    return invoke(statement,m,a);
                });
            }
            return result;
        });
    }
    private static Object invoke(Object target,Method method,Object[] args) throws Throwable {
        try{return method.invoke(target,args);}catch(InvocationTargetException failure){throw failure.getCause();}
    }
}
