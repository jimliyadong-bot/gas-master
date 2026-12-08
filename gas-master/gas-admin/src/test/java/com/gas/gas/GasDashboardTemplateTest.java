package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

class GasDashboardTemplateTest {
    @Test void rootContextRendersActualPageAndSharedFragments() throws Exception {render("");}
    @Test void nestedContextKeepsAssetsAndApiBase() throws Exception {render("/test-app");}
    private void render(String context) throws Exception {
        var servlet=new MockServletContext();var request=new MockHttpServletRequest(servlet);
        request.setContextPath(context);request.setRequestURI(context+"/system/main");request.setServletPath("/system/main");
        var resolver=new ClassLoaderTemplateResolver();resolver.setPrefix("templates/");resolver.setSuffix(".html");
        resolver.setTemplateMode("HTML");resolver.setCharacterEncoding("UTF-8");resolver.setCacheable(false);
        var engine=new SpringTemplateEngine();engine.setTemplateResolver(resolver);
        var exchange=JakartaServletWebApplication.buildApplication(servlet).buildExchange(request,new MockHttpServletResponse());
        String html=engine.process("main",new WebContext(exchange,Locale.SIMPLIFIED_CHINESE,Map.of()));
        assertTrue(html.contains("经营工作台"));assertTrue(html.contains("src=\""+context+"/gas/dashboard.js?"));
        assertFalse(html.contains("Hello,Guest"));assertFalse(html.contains("捐赠"));assertFalse(html.contains("th:include"));
        Path out=Path.of(System.getenv().getOrDefault("GAS_DASHBOARD_RENDER_DIR","target/dashboard-rendered"));Files.createDirectories(out);
        Files.writeString(out.resolve(context.isEmpty()?"main.html":"context.html"),html);
        try(var source=getClass().getResourceAsStream("/templates/main.html")) {
            Files.writeString(out.resolve("source.sha256"),HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.readAllBytes())));
        }
    }
}
