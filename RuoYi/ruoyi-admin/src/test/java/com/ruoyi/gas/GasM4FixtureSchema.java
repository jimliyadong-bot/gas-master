package com.ruoyi.gas;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;

/** Extract only reviewed table DDL from hash-pinned repository files. NEVER execute seed scripts. */
final class GasM4FixtureSchema {
    record Source(String file,String hash,int creates,int alters,boolean seeds) { }
    record Ddl(String table,boolean create,String sql) { }
    static final List<Source> SOURCES=List.of(
        new Source("ry_20261117.sql","73f4a419d398edd92b601134029112ebb95009b2633f4c8d21bbd53628b0670a",21,0,true),
        new Source("gas_schema.sql","b9973966872ab743aa77839871af2fc56c84933e3a375e7968745ca510be88cc",25,0,true),
        new Source("gas_m1_station_refill_upgrade.sql","4c0d6174e987d6a91dcd1a68dbe8d9d89a2e73f1e2d8f2c24e8b7371c69e8760",1,0,false),
        new Source("gas_m2_inventory_accounting_upgrade.sql","5d981026ac83dba16f142897188ec49745e007b3aac70fed0abf848654cdf285",5,0,false),
        new Source("gas_m3_verification_upgrade.sql","9b0a6860afa6d57836e6673b67e836d92049e259e83af3baddb74f4602a71bbb",1,0,false),
        new Source("gas_m4_refund_upgrade.sql","8a4c0e7276f7e4e4a25f618ee9cd97287abcc09f71507de33a464ffd00f7abb9",1,1,false),
        new Source("gas_m4_payment_route_upgrade.sql","1a2f288930598e8f16ffcfd3f2ee9b5aab3aedb44d76f8909b4d0071f111136b",0,1,false));
    private static final Pattern HEAD=Pattern.compile("(?is)^(create\\s+table\\s+(?:if\\s+not\\s+exists\\s+)?|alter\\s+table\\s+)([a-z][a-z0-9_]*)\\s*(\\(.*|add\\s+.*)$");
    static List<Ddl> load(Path root) throws Exception {
        List<Ddl> result=new ArrayList<>();Set<String> tables=new HashSet<>();
        for(Source source:SOURCES) {
            Path path=root.resolve(source.file());need(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS));
            byte[] bytes=Files.readAllBytes(path);need(hash(bytes).equals(source.hash()));int creates=0,alters=0;
            for(String sql:split(new String(bytes,StandardCharsets.UTF_8))) {
                Matcher match=HEAD.matcher(sql);
                if(!match.matches()){need(source.seeds());continue;}
                boolean create=match.group(1).toLowerCase(Locale.ROOT).startsWith("create");String table=match.group(2);
                if(create){need(tables.add(table));creates++;}
                else {need(Set.of("gas_refund","gas_pay_txn").contains(table) && tables.contains(table));alters++;}
                result.add(new Ddl(table,create,(create?"create table ":"alter table ")+table+" "+match.group(3)));
            }
            need(creates==source.creates() && alters==source.alters());
        }
        need(tables.size()==54 && result.size()==56);return List.copyOf(result);
    }
    static String qualify(Ddl ddl,GasM4IsolationGate gate,GasM4IsolationGate.Target target) {
        gate.runtimeUrl(target);String head=(ddl.create()?"create table ":"alter table ")+ddl.table();
        need(ddl.sql().startsWith(head+" ") && ddl.table().matches("[a-z][a-z0-9_]*"));
        return (ddl.create()?"create table ":"alter table ")+"`"+target.catalog()+"`.`"+ddl.table()+"`"+ddl.sql().substring(head.length());
    }
    /** SQL lexer, used only on the exact hash-pinned inputs above. Executable comments are rejected. */
    static List<String> split(String input) {
        List<String> result=new ArrayList<>();StringBuilder part=new StringBuilder();char quote=0;
        for(int i=0;i<input.length();i++) {
            char c=input.charAt(i),next=i+1<input.length()?input.charAt(i+1):0;
            if(quote!=0) {
                part.append(c);
                if(c=='\\' && i+1<input.length())part.append(input.charAt(++i));
                else if(c==quote) {if(next==quote){part.append(next);i++;}else quote=0;}
                continue;
            }
            if(c=='\'' || c=='"' || c=='`'){quote=c;part.append(c);continue;}
            if(c=='#' || (c=='-' && next=='-' && (i+2==input.length() || Character.isWhitespace(input.charAt(i+2))))) {
                while(i<input.length() && input.charAt(i)!='\n')i++;part.append(' ');continue;
            }
            if(c=='/' && next=='*') {
                need(i+2<input.length() && input.charAt(i+2)!='!');int end=input.indexOf("*/",i+2);need(end>=0);i=end+1;part.append(' ');continue;
            }
            if(c==';'){if(!part.toString().isBlank())result.add(part.toString().trim());part.setLength(0);}else part.append(c);
        }
        need(quote==0);if(!part.toString().isBlank())result.add(part.toString().trim());return result;
    }
    static String hash(byte[] bytes) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    static void need(boolean condition){if(!condition)throw new IllegalStateException("M4_FIXTURE_SCHEMA_REJECTED");}
}
