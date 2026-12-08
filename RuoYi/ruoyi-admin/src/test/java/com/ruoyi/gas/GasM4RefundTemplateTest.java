package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

/** Actual template engine and shipped fragments; synthetic servlet/session/model only.
 * No Spring application, Shiro authentication, JDBC or payment provider is started.
 */
class GasM4RefundTemplateTest {
    static final String ACTOR="9007199254740993";
    static final String FRAMEWORK_TOKEN="fixture-framework-template-token";
    static final String PRIVATE_NONCE="fixture-refund-binding-not-for-html";
    String render(String basePath,String orderNo,boolean token) {
        var servlet=new MockServletContext();
        var request=new MockHttpServletRequest(servlet);
        request.setContextPath(basePath);request.setRequestURI(basePath+"/gas/refund/page");
        request.setServletPath("/gas/refund/page");
        var session=new MockHttpSession(servlet);
        if(token)session.setAttribute("csrf_token",FRAMEWORK_TOKEN);
        session.setAttribute("lockscreen",false);session.setAttribute("fixture_refund_nonce",PRIVATE_NONCE);
        request.setSession(session);
        var exchange=JakartaServletWebApplication.buildApplication(servlet).buildExchange(request,new MockHttpServletResponse());
        var resolver=new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");resolver.setSuffix(".html");resolver.setTemplateMode("HTML");
        resolver.setCharacterEncoding("UTF-8");resolver.setCacheable(false);
        var engine=new SpringTemplateEngine();engine.setTemplateResolver(resolver);
        return engine.process("gas/refund/page",new WebContext(exchange,Locale.SIMPLIFIED_CHINESE,Map.of(
                "refundActorId",ACTOR,"refundOrderNo",orderNo,"refundBasePath",basePath)));
    }
    @Test void actualHeaderFooterAndPageRenderWithExactIdentityAndFrameworkToken() throws Exception {
        String html=render("","ORDER-1",true);
        assertTrue(html.contains("data-actor-id=\""+ACTOR+"\""));
        assertTrue(html.contains("data-order-no=\"ORDER-1\""));
        // th:attr removes empty attributes; the transport's documented root-path default applies.
        assertFalse(html.contains("data-base-path="));
        assertTrue(html.matches("(?s).*<meta\\b(?=[^>]*name=\"csrf-token\")(?=[^>]*content=\""+FRAMEWORK_TOKEN+"\")[^>]*>.*"));
        assertTrue(html.contains("src=\"/gas/refund-page.js\""));
        assertTrue(html.contains("/ruoyi/js/common.js?v="));assertTrue(html.contains("/ruoyi/js/ry-ui.js?v="));
        assertTrue(html.contains("/ruoyi/css/ry-ui.css?v="));assertTrue(html.contains("/js/jquery.min.js?v="));
        assertTrue(html.contains("<title>核销前全额退款</title>"));
        assertFalse(html.contains(PRIVATE_NONCE));
        assertFalse(html.matches("(?s).*\\bth:(replace|include|attr|src|text|value)=.*"));
        export("root.html",html);
    }
    @Test void nonRootContextPrefixesAllLocalAssetsFormAndApiBase() throws Exception {
        String html=render("/refund-fixture","ORDER-1",true);
        assertTrue(html.contains("data-base-path=\"/refund-fixture\""));
        assertTrue(html.contains("action=\"/refund-fixture/gas/refund/page\""));
        assertTrue(html.contains("src=\"/refund-fixture/gas/refund-page.js\""));
        assertFalse(html.matches("(?s).*(?:src|href|action)=\"/(?!refund-fixture/)[^\"]+\".*"));
        assertFalse(html.contains(PRIVATE_NONCE));
        export("context.html",html);
    }
    @Test void absentFrameworkTokenAndEmptyOrderRenderWithoutInventingCredentials() throws Exception {
        String html=render("","",false);
        assertTrue(html.contains("name=\"csrf-token\""));assertFalse(html.contains(FRAMEWORK_TOKEN));
        assertFalse(html.contains(PRIVATE_NONCE));assertFalse(html.contains("data-order-no="));
        assertTrue(html.contains("id=\"apply-refund\""));assertTrue(html.contains("id=\"new-refund\""));
        export("empty.html",html);
    }
    @Test void knownOrderWithoutFrameworkTokenStillRendersNoWritableDefault() throws Exception {
        String html=render("","ORDER-1",false);
        assertTrue(html.contains("data-order-no=\"ORDER-1\""));
        assertTrue(html.contains("name=\"csrf-token\""));assertFalse(html.contains(FRAMEWORK_TOKEN));
        for(String id:new String[]{"apply-refund","new-refund","refresh-refund"})
            assertTrue(html.matches("(?s).*<button\\b(?=[^>]*id=\""+id+"\")(?=[^>]*\\bdisabled)[^>]*>.*"));
        assertFalse(html.contains(PRIVATE_NONCE));
        export("missing-token.html",html);
    }
    private void export(String name,String html) throws Exception {
        // Optional public fixture artifact for browser tests. Contains synthetic data only.
        String configured=System.getenv("GAS_M4_TEMPLATE_EVIDENCE_DIR");
        if(configured==null || configured.isBlank())return;
        Path directory=Path.of(configured);Files.createDirectories(directory);
        Files.writeString(directory.resolve(name),html,StandardCharsets.UTF_8);
        StringBuilder inputs=new StringBuilder();
        for(String resource:new String[]{"templates/gas/refund/page.html","templates/include.html"}) {
            try(var stream=getClass().getClassLoader().getResourceAsStream(resource)) {
                assertNotNull(stream);
                String hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes()));
                inputs.append(hash).append("  ").append(resource).append('\n');
            }
        }
        String outputHash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(html.getBytes(StandardCharsets.UTF_8)));
        // Bind each output separately: a failed partial rerender cannot refresh proof for older HTML.
        Files.writeString(directory.resolve(name+".sha256"),inputs.append(outputHash).append("  ").append(name).append('\n').toString(),StandardCharsets.UTF_8);
    }
}
