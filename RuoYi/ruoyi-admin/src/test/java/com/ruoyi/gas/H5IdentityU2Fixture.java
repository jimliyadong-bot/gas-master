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
final class H5IdentityU2Fixture implements AutoCloseable {
    final String owner="u2_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
    final List<String> tables=new ArrayList<>();
    final Connection control;
    final DataSource source;
    final JdbcTemplate jdbc;
    final Map<String,Object> before;
    final Path receipt;
    final List<String> created=new ArrayList<>();
    H5IdentityU2Fixture(Environment env)throws Exception { this(env, List.of()); }
    H5IdentityU2Fixture(Environment env,List<String> extra)throws Exception {
        if(!Set.of("gas_buyer","gas_gun","gas_gun_price","gas_order_log","gas_dynamic_token","gas_purchase_batch","gas_purchase_receipt","gas_inventory_pool","gas_purchase_payment").containsAll(extra) || new HashSet<>(extra).size()!=extra.size())throw new IllegalArgumentException("unapproved fixture table");
        extra=new ArrayList<>(extra);if(!extra.contains("gas_dynamic_token"))extra.add("gas_dynamic_token");
        String url="jdbc:mysql://127.0.0.1:3306/ry?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=15000";
        String user=env.getRequiredProperty("spring.datasource.druid.master.username"),password=env.getRequiredProperty("spring.datasource.druid.master.password");
        control=DriverManager.getConnection(url,user,password);GasH5IdentityU1Support.target(control);
        before=sourceSnapshot(control);
        tables.addAll(GasH5IdentityU1Support.EXISTING);tables.addAll(GasH5IdentityU1Support.NEW);tables.add("gas_station");tables.add("gas_coupon");tables.addAll(extra);
        receipt=Path.of(System.getProperty("java.io.tmpdir"),"gas-h5-identity-u2",owner+".txt");Files.createDirectories(receipt.getParent());
        for(String table:tables)if(GasH5IdentityU1Support.exists(control,name(table)))throw new IllegalStateException("owned target already exists");
        Files.writeString(receipt,"PLANNED "+owner+"\n"+String.join("\n",tables.stream().map(this::name).toList()));
        source=new AbstractDataSource(){
            @Override public Connection getConnection()throws SQLException{return wrap(DriverManager.getConnection(url,user,password));}
            @Override public Connection getConnection(String u,String p)throws SQLException{throw new SQLException("explicit alternate credentials forbidden");}
        };
        jdbc=new JdbcTemplate(source);
        try {
            List<String> clones=new ArrayList<>(GasH5IdentityU1Support.EXISTING);clones.add("gas_station");clones.add("gas_coupon");clones.addAll(extra);
            for(String table:clones){
                execute("create table `"+name(table)+"` like `"+table+"`");created.add(table);
                mark(table);
            }
            for(String sql:GasH5IdentityU1Support.ddl()){
                String renamed=rewrite(sql).replaceAll("(?i)constraint ([a-z0-9_]+)","constraint "+owner+"_$1");
                var head=GasH5IdentityU1Support.HEAD.matcher(sql);if(!head.matches())throw new IllegalStateException();
                execute(renamed);
                if(head.group(1).equals("create table")){created.add(head.group(2));mark(head.group(2));}
            }
            Files.writeString(receipt,"CREATED "+owner+"\n"+String.join("\n",created.stream().map(this::name).toList()));
            jdbc.update("insert into gas_h5_identity_migration values('H5_IDENTITY_V1',1,'ACTIVE',repeat('a',64),repeat('b',64),now(6),now(6))");
            jdbc.update("insert into gas_station(station_id,station_code,station_name,buyer_id,dept_id,qr_token,status,del_flag) values(1,'u2-a','站点A',1,1,'u2-a','0','0'),(2,'u2-b','站点B',1,2,'u2-b','0','0')");
        }catch(Exception failure){try{close();}catch(Exception cleanup){failure.addSuppressed(cleanup);}throw failure;}
    }
    private static Map<String,Object> sourceSnapshot(Connection c)throws Exception {
        var snapshot=new LinkedHashMap<>(GasH5IdentityU1Support.snapshot(c));
        try(var s=c.createStatement();var r=s.executeQuery("show create table gas_dynamic_token")){
            if(!r.next())throw new IllegalStateException("dynamic token source missing");
            snapshot.put("gas_dynamic_token",Map.of("count",GasH5IdentityU1Support.count(c,"select count(*) from gas_dynamic_token"),"ddlSha256",GasH5IdentityU1Support.sha(r.getString(2))));
        }
        return snapshot;
    }
    String name(String table){if(!tables.contains(table))throw new IllegalArgumentException();return owner+"_"+table;}
    String rewrite(String sql){
        String result=sql;
        for(String table:tables.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList())result=result.replaceAll("\\b"+table+"\\b",name(table));
        return result;
    }
    private Connection wrap(Connection real){
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class[]{Connection.class},(proxy,method,args)->{
            try{
                if(method.getName().equals("prepareStatement") && args!=null && args[0] instanceof String)args[0]=rewrite((String)args[0]);
                if(method.getName().equals("createStatement")){
                    Statement statement=(Statement)method.invoke(real,args);
                    return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class[]{Statement.class},(p,m,a)->{
                        try {if(a!=null && a.length>0 && a[0] instanceof String)a[0]=rewrite((String)a[0]);return m.invoke(statement,a);}
                        catch(InvocationTargetException e){throw e.getCause();}
                    });
                }
                return method.invoke(real,args);
            }catch(InvocationTargetException e){throw e.getCause();}
        });
    }
    private void execute(String sql)throws SQLException{try(var s=control.createStatement()){s.execute(sql);}}
    private void mark(String table)throws SQLException{execute("alter table `"+name(table)+"` comment='H5_U2:"+owner+"'");}
    void member(long id,boolean phone){
        jdbc.update("insert into gas_member(member_id,openid,nickname,phone,phone_bound_at,status,create_time,auth_version) values(?,?,?, ?,?,'0',now(),1)",
            id,"u2-openid-"+id,"用户"+id,phone?String.format("139%08d",id):null,phone?Timestamp.valueOf("2026-12-07 00:00:00"):null);
    }
    @Override public void close()throws Exception {
        if(control.isClosed())return;
        try {
            if(!sourceSnapshot(control).equals(before))throw new IllegalStateException("source snapshot changed; preserve fixture for investigation");
            List<String> reverse=new ArrayList<>(created);Collections.reverse(reverse);
            for(String table:reverse) {
                String target=name(table);
                if(!target.matches("u2_[0-9a-f]{12}_gas_[a-z0-9_]+"))throw new IllegalStateException("invalid owned target");
                try(var s=control.prepareStatement("select table_comment from information_schema.tables where table_schema='ry' and table_name=?")){
                    s.setString(1,target);try(var r=s.executeQuery()){if(!r.next() || !("H5_U2:"+owner).equals(r.getString(1)))throw new IllegalStateException("owner mismatch");}
                }
                execute("drop table `"+target+"`");
            }
            for(String table:tables)if(GasH5IdentityU1Support.exists(control,name(table)))throw new IllegalStateException("fixture remains");
            Files.writeString(receipt,"CLEANED "+owner+"\nsource19TablesUnchanged=true\nM2ActiveUnchanged=true\n");
        }finally{control.close();}
    }
}
