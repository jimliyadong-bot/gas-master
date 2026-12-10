package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.support.RequestContext;
import org.springframework.mock.web.*;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.spring6.expression.ThymeleafEvaluationContext;
import org.thymeleaf.spring6.context.webmvc.SpringWebMvcThymeleafRequestContext;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;
import com.gas.gas.domain.*;
import com.gas.framework.web.service.DictService;

/** Verify the SQL contract used by the concurrency doubles and render the real edit template. */
class GasMasterDataMappingTest {
    Configuration mapper(String name,Class<?> type) throws Exception {
        var config=new Configuration();config.getTypeAliasRegistry().registerAlias(type.getSimpleName(),type);
        String resource="mapper/gas/"+name+".xml";
        try(var stream=getClass().getClassLoader().getResourceAsStream(resource)){
            assertNotNull(stream);new XMLMapperBuilder(stream,config,resource,config.getSqlFragments()).parse();
        }
        return config;
    }
    String sql(Configuration config,String name,String operation){return config.getMappedStatement("com.gas.gas.mapper."+name+"."+operation).getBoundSql(Map.of("gunId",7L,"stationId",9L,"priceId",1L,"effectiveTo","2026-12-09 12:00:00")).getSql().replaceAll("\\s+"," ").trim().toLowerCase(Locale.ROOT);}
    @Test void touchedBalancesBindTheIdSetAndStationAndCountEachReceiptOnce() throws Exception {
        var config = mapper("GasRemindMapper", com.gas.gas.domain.GasRemind.class);
        var statement = config.getMappedStatement("com.gas.gas.mapper.GasRemindMapper.selectBatchBalances");
        var bound = statement.getBoundSql(Map.of("stationId", 3L, "gasType", "CNG", "batchIds", List.of(5L,7L,9L)));
        String sql = bound.getSql().replaceAll("\\\\s+", " ").toLowerCase(Locale.ROOT);
        assertTrue(sql.contains("where batch_id in") && sql.contains("group by batch_id"));
        assertTrue(sql.contains("b.station_id=?") && sql.contains("b.gas_type=?"));
        assertEquals(5, bound.getParameterMappings().size());
        var daily = config.getMappedStatement("com.gas.gas.mapper.GasRemindMapper.selectInvoicePage")
                .getBoundSql(Map.of("after",9L)).getSql();
        assertTrue(daily.contains("invoice_status='UNINVOICED'") && daily.contains("as hasReceipts"));
    }

    @Test void lockingQueriesDoNotTakeJoinedParentLocksAndBypassMybatisCache() throws Exception {
        for(var item:Map.of("GasGunMapper",GasGun.class,"GasStationMapper",GasStation.class,"GasGunPriceMapper",GasGunPrice.class).entrySet()){
            var config=mapper(item.getKey(),item.getValue());
            List<String> methods=switch(item.getKey()){
                case "GasGunMapper"->List.of("selectGunByIdForUpdate");
                case "GasStationMapper"->List.of("selectStationByIdForUpdate");
                default->List.of("selectPriceByIdForUpdate","selectLatestPricesForUpdate");};
            for(String method:methods){
                String statement=sql(config,item.getKey(),method);assertTrue(statement.endsWith("for update"));assertFalse(statement.contains(" join "));
                var mapped=config.getMappedStatement("com.gas.gas.mapper."+item.getKey()+"."+method);assertFalse(mapped.isUseCache());assertTrue(mapped.isFlushCacheRequired());
            }
        }
    }
    @Test void priceMutationsTargetOneValidatedRecordAndRequirePositiveInterval() throws Exception {
        var c=mapper("GasGunPriceMapper",GasGunPrice.class);
        String close=sql(c,"GasGunPriceMapper","closePrice");assertTrue(close.contains("where price_id = ?"));assertTrue(close.contains("effective_to is null"));assertTrue(close.contains("effective_from < ?"));
        String reopen=sql(c,"GasGunPriceMapper","reopenPrice");assertTrue(reopen.contains("where price_id = ? and effective_to = ?"));
        String chain=sql(c,"GasGunPriceMapper","selectLatestPricesForUpdate");assertTrue(chain.contains("order by effective_from desc, price_id desc limit 2 for update"));
    }
    @Test void stationGuardsIncludeDisabledMembersAndLegacyShiftsWithoutReverseLocks() throws Exception {
        var c=mapper("GasStationMapper",GasStation.class);String bindings=sql(c,"GasStationMapper","countActiveH5Bindings");
        assertTrue(bindings.contains("gas_h5_identity_binding"));assertTrue(bindings.contains("binding_status = 'active'"));assertFalse(bindings.contains("gas_member"));
        String shifts=sql(c,"GasStationMapper","countActiveShifts");assertTrue(shifts.contains("active_flag = 1"));assertFalse(shifts.contains("h5_member_id"));
        for(String method:List.of("countActiveH5Bindings","countActiveShifts")){
            assertFalse(sql(c,"GasStationMapper",method).contains("for update"));
            var mapped=c.getMappedStatement("com.gas.gas.mapper.GasStationMapper."+method);assertFalse(mapped.isUseCache());assertTrue(mapped.isFlushCacheRequired());
        }
    }
    @ParameterizedTest
    @ValueSource(strings={"gas/purchase/receipt/add","gas/purchase/payment/add","gas/coupon/grant","gas/station/station","monitor/cache/cache"})
    void reviewedAdminPagesRenderAgainstTheirRealTemplates(String template) {
        var servlet = new MockServletContext();
        try (var app = new GenericWebApplicationContext(servlet)) {
            var permission = mock(com.gas.framework.web.service.PermissionService.class);
            when(permission.getPrincipalProperty("userId")).thenReturn(9007199254740993L);
            app.registerBean("permission", com.gas.framework.web.service.PermissionService.class, () -> permission);
            app.registerBean("dict", DictService.class, () -> mock(DictService.class));
            app.registerBean("gasStationAccess", com.gas.web.controller.gas.GasStationAccess.class,
                    () -> mock(com.gas.web.controller.gas.GasStationAccess.class));
            app.refresh();
            servlet.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, app);
            var request = new MockHttpServletRequest(servlet);
            request.setRequestURI("/" + template);
            request.setSession(new MockHttpSession(servlet));
            var response = new MockHttpServletResponse();
            var exchange = JakartaServletWebApplication.buildApplication(servlet).buildExchange(request, response);
            var resolver = new ClassLoaderTemplateResolver();
            resolver.setPrefix("templates/");
            resolver.setSuffix(".html");
            resolver.setCharacterEncoding("UTF-8");
            var engine = new SpringTemplateEngine();
            engine.setTemplateResolver(resolver);
            var coupon = new com.gas.gas.domain.GasCouponTemplate();
            coupon.setTemplateId(4L);
            var context = new WebContext(exchange, Locale.SIMPLIFIED_CHINESE, Map.of("template", coupon,
                    "batches", List.of(), "cacheNames", List.of("sys-dict"), "cacheName", "sys-dict", "cacheKeys", List.of("fixture")));
            context.setVariable(ThymeleafEvaluationContext.THYMELEAF_EVALUATION_CONTEXT_CONTEXT_VARIABLE_NAME, new ThymeleafEvaluationContext(app, null));
            String html = engine.process(template, context);
            if (template.endsWith("/station")) assertFalse(html.contains("onclick=\"$.operate.add()"));
            else if (template.endsWith("/cache")) assertTrue(html.contains("data-key=\"fixture\""));
            else assertTrue(html.contains("\"9007199254740993\"") && html.contains("/ruoyi/js/admin-write.js"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"CNG","LNG"})
    void editPageDisplaysFixedGasTypeAndPreservesSubmittedValue(String type) throws Exception {
        var servlet=new MockServletContext();
        try(var app=new GenericWebApplicationContext(servlet)){
            var dict=mock(DictService.class);when(dict.getLabel("gas_type",type)).thenReturn(type);app.registerBean("dict",DictService.class,()->dict);app.refresh();
            servlet.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE,app);
            var request=new MockHttpServletRequest(servlet);request.setContextPath("/gas-test");request.setRequestURI("/gas-test/gas/gun/edit/7");request.setServletPath("/gas/gun/edit/7");request.setSession(new MockHttpSession(servlet));
            var resolver=new ClassLoaderTemplateResolver();resolver.setPrefix("templates/");resolver.setSuffix(".html");resolver.setCharacterEncoding("UTF-8");resolver.setCacheable(false);
            var engine=new SpringTemplateEngine();engine.setTemplateResolver(resolver);
            var response=new MockHttpServletResponse();
            var exchange=JakartaServletWebApplication.buildApplication(servlet).buildExchange(request,response);
            var gun=GasMasterDataIntegrityTest.gun(7);gun.setGasType(type);gun.setStationName("测试站");gun.setStationCode("TEST");
            var context=new WebContext(exchange,Locale.SIMPLIFIED_CHINESE,Map.of("gun",gun));
            context.setVariable(ThymeleafEvaluationContext.THYMELEAF_EVALUATION_CONTEXT_CONTEXT_VARIABLE_NAME,new ThymeleafEvaluationContext(app,null));
            context.setVariable("thymeleafRequestContext",new SpringWebMvcThymeleafRequestContext(
                    new RequestContext(request,response,servlet,Map.of("gun",gun)),request));
            String html=engine.process("gas/gun/edit",context);
            assertTrue(html.contains("type=\"hidden\" name=\"gasType\" id=\"gasType\" value=\""+type+"\""));
            assertTrue(html.contains("气种创建后不可修改"));assertFalse(html.matches("(?s).*<select[^>]*name=\"gasType\".*"));
            assertTrue(html.contains("name=\"gunNo\""));assertTrue(html.contains("/gas-test/"));
        }
    }
}
