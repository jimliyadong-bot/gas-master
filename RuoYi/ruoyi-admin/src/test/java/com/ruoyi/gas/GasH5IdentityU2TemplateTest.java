package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.apache.shiro.subject.Subject;
import org.apache.shiro.util.ThreadContext;
import org.springframework.mock.web.*;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;
import at.pollux.thymeleaf.shiro.dialect.ShiroDialect;

class GasH5IdentityU2TemplateTest {
    String render(boolean all,boolean token,String context)throws Exception {
        Subject subject=mock(Subject.class);when(subject.isAuthenticated()).thenReturn(true);
        when(subject.isPermitted(anyString())).thenAnswer(i->all || "gas:h5User:list".equals(i.getArgument(0)));
        ThreadContext.bind(subject);
        try{
            var servlet=new MockServletContext();var request=new MockHttpServletRequest(servlet);
            request.setContextPath(context);request.setRequestURI(context+"/gas/h5User");request.setServletPath("/gas/h5User");
            var session=new MockHttpSession(servlet);session.setAttribute("lockscreen",false);
            if(token)session.setAttribute("csrf_token","u2-browser-csrf");request.setSession(session);
            var resolver=new ClassLoaderTemplateResolver();resolver.setPrefix("templates/");resolver.setSuffix(".html");
            resolver.setTemplateMode("HTML");resolver.setCharacterEncoding("UTF-8");resolver.setCacheable(false);
            var engine=new SpringTemplateEngine();engine.setTemplateResolver(resolver);engine.addDialect(new ShiroDialect());
            var exchange=JakartaServletWebApplication.buildApplication(servlet).buildExchange(request,new MockHttpServletResponse());
            return engine.process("gas/h5User/list",new WebContext(exchange,Locale.SIMPLIFIED_CHINESE,Map.of("identityAdminId","9007199254740993")));
        }finally{ThreadContext.unbindSubject();}
    }
    void export(String name,String html)throws Exception {
        Path dir=Path.of(System.getProperty("java.io.tmpdir"),"gas-h5-identity-u2","rendered");Files.createDirectories(dir);
        Files.writeString(dir.resolve(name),html);
        Files.writeString(dir.resolve("source.sha256"),GasH5IdentityU1Support.sha(Files.readString(Path.of("src/main/resources/templates/gas/h5User/list.html"))));
    }
    @Test void administratorGetsActionsAndEscapedContext()throws Exception {
        String html=render(true,true,"");assertTrue(html.contains("data-admin-id=\"9007199254740993\""));
        assertTrue(html.contains("value=\"BIND\""));assertTrue(html.contains("u2-browser-csrf"));assertTrue(html.contains("data-base=\"/gas/h5User\""));
        assertFalse(html.contains("th:attr"));export("admin.html",html);
    }
    @Test void listOnlyRoleHasNoDetailOrMutationUi()throws Exception {
        String html=render(false,true,"");assertFalse(html.contains("id=\"detail\""));assertFalse(html.contains("value=\"BIND\""));export("list-only.html",html);
    }
    @Test void missingCsrfAndNonRootContextArePreserved()throws Exception {
        String html=render(true,false,"/u2");assertFalse(html.contains("u2-browser-csrf"));assertTrue(html.contains("data-base=\"/u2/gas/h5User\""));
        assertTrue(html.contains("src=\"/u2/gas/h5-users.js\""));export("no-token.html",html);
    }
}
