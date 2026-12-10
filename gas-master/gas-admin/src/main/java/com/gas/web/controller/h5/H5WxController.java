package com.gas.web.controller.h5;

import java.net.URI;
import java.net.URL;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import com.gas.common.annotation.Anonymous;
import com.gas.common.core.controller.BaseController;
import com.gas.common.core.domain.AjaxResult;
import com.gas.common.utils.StringUtils;
import com.gas.gas.h5.H5TokenService;
import com.gas.gas.h5.H5User;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.IH5AuthService;
import com.gas.gas.service.IWxApiService;

/**
 * H5 微信授权：随机 state 防登录 CSRF，一次性登录码换 JWT，JWT 不进入 URL。
 *
 * @author gas
 */
@Anonymous
@Controller
@RequestMapping("/api/h5/wx")
public class H5WxController extends BaseController
{
    private static final long STATE_TTL_MILLIS = 5 * 60_000L;
    private static final long LOGIN_CODE_TTL_MILLIS = 60_000L;
    @Value("${gas.wx.callback-url}")
    private URL callbackUrl;

    @Autowired
    private IWxApiService wxApiService;

    @Autowired
    private IH5AuthService authService;

    @Autowired
    private H5TokenService tokenService;

    @Autowired
    private IGasConfigService configService;

    private final Map<String, ExpiringValue> oauthStates = new ConcurrentHashMap<>();
    private final Map<String, ExpiringValue> loginCodes = new ConcurrentHashMap<>();

    @GetMapping("/authorize")
    public String authorize(@RequestParam("redirect") String redirect, HttpServletRequest request, HttpServletResponse response)
    {
        protectResponse(response);
        removeExpired();
        String state = randomCode();
        String proof = randomCode();
        String target = wxApiService.buildAuthorizeUrl(callbackUrl.toExternalForm(), state);
        oauthStates.put(state, new ExpiringValue(sanitizeRedirect(redirect), proof, STATE_TTL_MILLIS));
        setProofCookie(request, response, state, proof, STATE_TTL_MILLIS);
        return "redirect:" + target;
    }

    @GetMapping("/callback")
    public String callback(@RequestParam("code") String code, @RequestParam(value = "state", required = false) String state,
            HttpServletRequest request, HttpServletResponse response)
    {
        protectResponse(response);
        ExpiringValue authorization = consumeValue(oauthStates, state, request);
        if (authorization == null)
        {
            return "redirect:/index?oauth_error=invalid_state";
        }
        setProofCookie(request, response, state, "", 0);
        H5User user = authService.loginByCode(code);
        String loginCode = issueLoginCode(user, authorization.browserProof);
        setProofCookie(request, response, loginCode, authorization.browserProof, LOGIN_CODE_TTL_MILLIS);
        String redirect = authorization.value;
        String separator = redirect.contains("?") ? "&" : "?";
        return "redirect:" + redirect + separator + "h5_code=" + loginCode;
    }

    String issueLoginCode(H5User authenticatedUser, String browserProof)
    {
        removeExpired();
        String loginCode = randomCode();
        loginCodes.put(loginCode, new ExpiringValue(tokenService.issue(authenticatedUser), browserProof, LOGIN_CODE_TTL_MILLIS));
        return loginCode;
    }

    @PostMapping("/exchange")
    @ResponseBody
    public AjaxResult exchange(@RequestParam("code") String code, HttpServletRequest request, HttpServletResponse response)
    {
        protectResponse(response);
        ExpiringValue login = consumeValue(loginCodes, code, request);
        if (login == null) return error("登录码无效或已过期，请重新授权");
        setProofCookie(request, response, code, "", 0);
        return AjaxResult.success("兑换成功", login.value);
    }

    private static void protectResponse(HttpServletResponse response)
    {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
    }

    private static void setProofCookie(HttpServletRequest request, HttpServletResponse response, String code,
            String proof, long ttlMillis)
    {
        Cookie cookie = new Cookie("gas_wx_" + code, proof);
        cookie.setPath(request.getContextPath() + "/api/h5/wx");
        cookie.setHttpOnly(true);
        cookie.setSecure(request.isSecure());
        cookie.setAttribute("SameSite", "Lax");
        cookie.setMaxAge((int) (ttlMillis / 1000));
        response.addCookie(cookie);
    }

    @GetMapping("/jssdk-config")
    @ResponseBody
    public AjaxResult jssdkConfig(@RequestParam("url") String url)
    {
        Map<String, String> config = wxApiService.getJsapiConfig(url);
        return success(config);
    }

    private String randomCode()
    {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private ExpiringValue consumeValue(Map<String, ExpiringValue> store, String code, HttpServletRequest request)
    {
        if (StringUtils.isEmpty(code)) return null;
        ExpiringValue value = store.get(code);
        if (value == null) return null;
        if (value.expireAt <= System.currentTimeMillis())
        {
            store.remove(code, value);
            return null;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null)
        {
            String name = "gas_wx_" + code;
            for (Cookie cookie : cookies)
            {
                if (name.equals(cookie.getName()) && value.browserProof.equals(cookie.getValue()))
                {
                    return store.remove(code, value) ? value : null;
                }
            }
        }
        return null;
    }

    private void removeExpired()
    {
        long now = System.currentTimeMillis();
        oauthStates.values().removeIf(value -> value.expireAt < now);
        loginCodes.values().removeIf(value -> value.expireAt < now);
    }

    /** 只放行站内相对路径，或与配置 base 完全同源且路径位于 base 下的地址 */
    private String sanitizeRedirect(String redirect)
    {
        String base = configService.selectConfigValue("h5.base.url", "");
        String fallback = StringUtils.isNotEmpty(base) ? base : "/index";
        if (StringUtils.isEmpty(redirect))
        {
            return fallback;
        }
        if (redirect.indexOf('\\') >= 0 || redirect.indexOf('#') >= 0 || redirect.indexOf('\r') >= 0 || redirect.indexOf('\n') >= 0)
        {
            return fallback;
        }
        if (redirect.startsWith("/") && !redirect.startsWith("//"))
        {
            return redirect;
        }
        try
        {
            URI baseUri = URI.create(base);
            URI target = URI.create(redirect);
            if (baseUri.isAbsolute() && target.isAbsolute() && target.getUserInfo() == null
                    && equalsIgnoreCase(baseUri.getScheme(), target.getScheme())
                    && equalsIgnoreCase(baseUri.getHost(), target.getHost())
                    && effectivePort(baseUri) == effectivePort(target)
                    && pathWithin(target.getPath(), baseUri.getPath()))
            {
                return redirect;
            }
        }
        catch (IllegalArgumentException ignored)
        {
            // 非法 URI 统一回退到站内首页
        }
        return fallback;
    }

    private static boolean pathWithin(String targetPath, String basePath)
    {
        String base = StringUtils.isEmpty(basePath) || "/".equals(basePath) ? "/" : basePath.replaceAll("/+$", "");
        String target = StringUtils.isEmpty(targetPath) ? "/" : targetPath;
        return "/".equals(base) || target.equals(base) || target.startsWith(base + "/");
    }

    private static int effectivePort(URI uri)
    {
        if (uri.getPort() >= 0)
        {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static boolean equalsIgnoreCase(String left, String right)
    {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private static final class ExpiringValue
    {
        private final String value;
        private final String browserProof;
        private final long expireAt;

        private ExpiringValue(String value, String browserProof, long ttlMillis)
        {
            this.value = value;
            this.browserProof = browserProof;
            this.expireAt = System.currentTimeMillis() + ttlMillis;
        }
    }
}
