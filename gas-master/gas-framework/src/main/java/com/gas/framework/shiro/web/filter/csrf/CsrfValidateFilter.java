package com.gas.framework.shiro.web.filter.csrf;

import java.util.List;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.shiro.web.filter.AccessControlFilter;
import com.gas.common.constant.ShiroConstants;
import com.gas.common.core.text.Convert;
import com.gas.common.utils.ServletUtils;
import com.gas.common.utils.ShiroUtils;
import com.gas.common.utils.StringUtils;

/**
 * csrf过滤器
 * 
 * @author ruoyi
 */
public class CsrfValidateFilter extends AccessControlFilter
{
    /**
     * 白名单链接
     */
    private List<String> csrfWhites;

    @Override
    protected boolean isAccessAllowed(ServletRequest request, ServletResponse response, Object mappedValue)
            throws Exception
    {
        HttpServletRequest httpServletRequest = (HttpServletRequest) request;
        if (isSafeMethod(httpServletRequest))
        {
            return true;
        }
        if (StringUtils.matches(httpServletRequest.getServletPath(), csrfWhites))
        {
            return true;
        }
        return validateResponse(httpServletRequest, httpServletRequest.getHeader(ShiroConstants.X_CSRF_TOKEN));
    }

    public boolean validateResponse(HttpServletRequest request, String requestToken)
    {
        Object obj = ShiroUtils.getSession().getAttribute(ShiroConstants.CSRF_TOKEN);
        String sessionToken = Convert.toStr(obj, "");
        if (StringUtils.isEmpty(requestToken) || !requestToken.equals(sessionToken))
        {
            return false;
        }
        return true;
    }

    @Override
    protected boolean onAccessDenied(ServletRequest request, ServletResponse response) throws Exception
    {
        ServletUtils.renderString((HttpServletResponse) response, "{\"code\":\"1\",\"msg\":\"当前请求的安全验证未通过，请刷新页面后重试。\"}");
        return false;
    }

    private boolean isSafeMethod(HttpServletRequest request)
    {
        String method = request.getMethod();
        return "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
    }

    public List<String> getCsrfWhites()
    {
        return csrfWhites;
    }

    public void setCsrfWhites(List<String> csrfWhites)
    {
        this.csrfWhites = csrfWhites;
    }
}
