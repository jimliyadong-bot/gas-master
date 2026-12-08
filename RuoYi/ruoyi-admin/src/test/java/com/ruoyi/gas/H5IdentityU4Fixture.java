package com.ruoyi.gas;

import java.lang.reflect.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** Exact owned localhost fixture tables, never candidate business names or legacy private baselines. */
final class H5IdentityU4Fixture implements AutoCloseable {
    final String owner="u4_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
    final List<String> tables=new ArrayList<>();
    final Connection control;
    final DataSource source;
    final JdbcTemplate jdbc;
    final Map<String,Object> before;
    final Path receipt;
    final List<String> created=new ArrayList<>();
    static final List<String> EXTRA=List.of("gas_buyer","gas_buyer_merchant","gas_config","gas_coupon_template","gas_dynamic_token","gas_gun","gas_gun_price","gas_inventory_allocation","gas_inventory_consumption","gas_inventory_ledger","gas_inventory_pool","gas_inventory_reservation","gas_inventory_reserve_task","gas_order_log","gas_pay_txn","gas_purchase_batch","gas_purchase_payment","gas_purchase_receipt","gas_refund","gas_refund_event","gas_remind","gas_sms_log","gas_staff_binding","gas_station_write_request","sys_config","sys_dept","sys_dict_data","sys_dict_type","sys_job","sys_job_log","sys_logininfor","sys_menu","sys_notice","sys_notice_read","sys_oper_log","sys_post","sys_role","sys_role_dept","sys_role_menu","sys_user","sys_user_online","sys_user_post","sys_user_role");
    volatile boolean closed;
    H5IdentityU4Fixture(Environment env)throws Exception {this(env,jdbc->{});}
    H5IdentityU4Fixture(Environment env,java.util.function.Consumer<JdbcTemplate> beforeUpgrade)throws Exception {
        if(!"true".equals(System.getenv("GAS_ALLOW_H5_IDENTITY_U4")))throw new IllegalStateException("U4 explicit gate required");
        List<String> extra=EXTRA;
        String url="jdbc:mysql://127.0.0.1:3306/ry?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=15000";
        String user=env.getRequiredProperty("spring.datasource.druid.master.username"),password=env.getRequiredProperty("spring.datasource.druid.master.password");
        control=DriverManager.getConnection(url,user,password);GasH5IdentityU1Support.target(control);
        before=sourceSnapshot(control);
        tables.addAll(GasH5IdentityU1Support.EXISTING);tables.addAll(GasH5IdentityU1Support.NEW);tables.add("gas_station");tables.add("gas_coupon");tables.addAll(extra);
        receipt=Path.of(System.getProperty("java.io.tmpdir"),"gas-h5-identity-u4",owner+".txt");Files.createDirectories(receipt.getParent());
        for(String table:tables)if(GasH5IdentityU1Support.exists(control,name(table)))throw new IllegalStateException("owned target already exists");
        Files.writeString(receipt,"PLANNED "+owner+"\n"+String.join("\n",tables.stream().map(this::name).toList()));
        Files.writeString(receipt.resolveSibling(owner+"-before.json"),new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(before));
        source=new AbstractDataSource(){
            @Override public Connection getConnection()throws SQLException{if(closed)throw new SQLException("owned fixture closed");return wrap(DriverManager.getConnection(url,user,password));}
            @Override public Connection getConnection(String u,String p)throws SQLException{throw new SQLException("explicit alternate credentials forbidden");}
        };
        jdbc=new JdbcTemplate(source);
        try {
            List<String> clones=new ArrayList<>(GasH5IdentityU1Support.EXISTING);clones.add("gas_station");clones.add("gas_coupon");clones.addAll(extra);
            for(String table:clones){
                execute("create table `"+name(table)+"` like `"+table+"`");created.add(table);
                mark(table);
            }
            beforeUpgrade.accept(jdbc);
            for(String sql:GasH5IdentityU1Support.ddl()){
                String renamed=rewrite(sql).replaceAll("(?i)constraint ([a-z0-9_]+)","constraint "+owner+"_$1");
                var head=GasH5IdentityU1Support.HEAD.matcher(sql);if(!head.matches())throw new IllegalStateException();
                execute(renamed);
                if(head.group(1).equals("create table")){created.add(head.group(2));mark(head.group(2));}
            }
            Files.writeString(receipt,"CREATED "+owner+"\n"+String.join("\n",created.stream().map(this::name).toList()));
            jdbc.update("insert into gas_h5_identity_migration values('H5_IDENTITY_V1',1,'ACTIVE',repeat('a',64),repeat('b',64),now(6),now(6))");
            jdbc.update("insert into sys_role(role_id,role_name,role_key,role_sort,data_scope,status,del_flag) values(200,'legacy staff','gas_staff',1,'3','0','0'),(201,'legacy manager','gas_station_admin',1,'3','0','0')");

        }catch(Exception failure){try{close();}catch(Exception cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    static Map<String,Object> sourceSnapshot(Connection connection)throws Exception {
        var result=new LinkedHashMap<>(GasH5IdentityU1Support.snapshot(connection));
        for(String table:EXTRA){
            try(var st=connection.createStatement();var row=st.executeQuery("show create table `"+table+"`")){
                if(!row.next())throw new IllegalStateException("source definition missing");
                result.put(table,Map.of("count",GasH5IdentityU1Support.count(connection,"select count(*) from `"+table+"`"),"ddlSha256",GasH5IdentityU1Support.sha(row.getString(2))));
            }
        }
        return result;
    }
    String name(String table){if(!tables.contains(table))throw new IllegalArgumentException();return owner+"_"+table;}
    String rewrite(String sql){
        String result=sql;
        for(String table:tables.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList())result=result.replaceAll("\\b"+table+"\\b",name(table));
        return result;
    }
    String safeSql(String sql)throws SQLException {
        if(closed)throw new SQLException("owned fixture closed");
        if(!sql.stripLeading().matches("(?is)^(select|insert|replace|update|delete)\\b.*"))throw new SQLException("only application DML/SELECT allowed");
        var write=java.util.regex.Pattern.compile("(?is)^(?:(?:insert|replace)\\s+into|update|delete\\s+from)\\s+`?([a-z0-9_]+)").matcher(sql.stripLeading());
        if(write.find() && !tables.contains(write.group(1).toLowerCase(Locale.ROOT)))throw new SQLException("unowned write target");
        var targets=java.util.regex.Pattern.compile("(?i)\\b(?:from|join|into|update)\\s+`?((?:gas|sys)_[a-z0-9_]+)").matcher(sql);
        while(targets.find()){
            String table=targets.group(1).toLowerCase(Locale.ROOT);
            if(!tables.contains(table) && !(table.equals("gas_inventory_accounting_migration") && sql.stripLeading().toLowerCase(Locale.ROOT).startsWith("select")))throw new SQLException("unowned SQL target: "+table);
        }
        if(!sql.stripLeading().toLowerCase(Locale.ROOT).startsWith("select") && sql.contains("gas_inventory_accounting_migration"))throw new SQLException("original ACTIVE is read-only");
        return rewrite(sql);
    }
    private Connection wrap(Connection real){
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class[]{Connection.class},(proxy,method,args)->{
            try{
                if(method.getName().equals("prepareCall") || method.getName().equals("unwrap"))throw new SQLException("raw connection escape forbidden");
                if(method.getName().equals("prepareStatement") && args!=null && args[0] instanceof String)args[0]=safeSql((String)args[0]);
                if(method.getName().equals("createStatement")){
                    Statement statement=(Statement)method.invoke(real,args);
                    return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class[]{Statement.class},(p,m,a)->{
                        try {if(a!=null && a.length>0 && a[0] instanceof String)a[0]=safeSql((String)a[0]);return m.invoke(statement,a);}
                        catch(InvocationTargetException e){throw e.getCause();}
                    });
                }
                return method.invoke(real,args);
            }catch(InvocationTargetException e){throw e.getCause();}
        });
    }
    private void execute(String sql)throws SQLException{try(var s=control.createStatement()){s.execute(sql);}}
    private void mark(String table)throws SQLException{execute("alter table `"+name(table)+"` comment='H5_U4:"+owner+"'");}
    void member(long id,boolean phone){
        jdbc.update("insert into gas_member(member_id,openid,nickname,phone,phone_bound_at,status,create_time,auth_version) values(?,?,?, ?,?,'0',now(),1)",
            id,"u2-openid-"+id,"用户"+id,phone?String.format("139%08d",id):null,phone?Timestamp.valueOf("2026-12-07 00:00:00"):null);
    }
    @Override public void close()throws Exception {
        if(control.isClosed())return;
        closed=true;
        try {
            if(!sourceSnapshot(control).equals(before))throw new IllegalStateException("source snapshot changed; preserve fixture for investigation");
            List<String> reverse=new ArrayList<>(created);Collections.reverse(reverse);
            for(String table:reverse) {
                String target=name(table);
                if(!target.matches("u4_[0-9a-f]{12}_(gas|sys)_[a-z0-9_]+"))throw new IllegalStateException("invalid owned target");
                try(var s=control.prepareStatement("select table_comment from information_schema.tables where table_schema='ry' and table_name=?")){
                    s.setString(1,target);try(var r=s.executeQuery()){if(!r.next() || !("H5_U4:"+owner).equals(r.getString(1)))throw new IllegalStateException("owner mismatch");}
                }
                execute("drop table `"+target+"`");
            }
            for(String table:tables)if(GasH5IdentityU1Support.exists(control,name(table)))throw new IllegalStateException("fixture remains");
            Files.writeString(receipt,"CLEANED "+owner+"\nsourceReviewedTablesUnchanged=true\nM2ActiveUnchanged=true\n");
        }finally{control.close();}
    }
}
