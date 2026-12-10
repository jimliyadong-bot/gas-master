package com.gas.web.controller.h5;

import java.net.URI;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import com.gas.common.annotation.Anonymous;
import com.gas.gas.h5.H5TokenService;
import com.gas.gas.identity.H5IdentityGate;
import com.gas.gas.service.IGasConfigService;
import com.gas.gas.service.IWxApiService;
import com.gas.gas.service.InventoryAccountingGate;
import com.gas.gas.sms.SmsProperties;

@Profile("prod")
@RestController
public class H5ReadinessController {
    private final H5IdentityGate identity;
    private final InventoryAccountingGate accounting;
    private final H5TokenService tokens;
    private final IWxApiService wx;
    private final IGasConfigService config;
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final SmsProperties sms;
    private final URI callback;
    private final boolean requireSms;

    public H5ReadinessController(H5IdentityGate identity, InventoryAccountingGate accounting, H5TokenService tokens,
            IWxApiService wx, IGasConfigService config, StringRedisTemplate redis, JdbcTemplate jdbc, SmsProperties sms,
            @Value("${gas.wx.callback-url}") URI callback, @Value("${gas.readiness.require-sms:true}") boolean requireSms) {
        this.identity = identity;
        this.accounting = accounting;
        this.tokens = tokens;
        this.wx = wx;
        this.config = config;
        this.redis = redis;
        this.jdbc = jdbc;
        this.sms = sms;
        this.callback = callback;
        this.requireSms = requireSms;
    }

    // Check the catalog actually selected by the driver before this production instance can serve requests.
    @jakarta.annotation.PostConstruct
    void validateBusinessCatalog() {
        String catalog = jdbc.queryForObject("select database()", String.class);
        if (catalog == null || catalog.isBlank() || java.util.Set.of("gas_dev", "gas_rehearsal")
                .contains(catalog.toLowerCase(java.util.Locale.ROOT))) {
            throw new IllegalStateException("生产数据源指向开发库、演练库或未选择业务库，请核对部署配置");
        }
    }

    @Anonymous
    @GetMapping("/internal/h5-ready")
    public ResponseEntity<Void> ready(HttpServletRequest request) {
        if (!request.getLocalAddr().equals(request.getRemoteAddr())) return ResponseEntity.notFound().build();
        try {
            validateBusinessCatalog();
            identity.active();
            accounting.requireActive();
            tokens.validateConfiguration();
            wx.validateConfiguration();
            String baseUrl = config.selectConfigValue("h5.base.url", "");
            if (!validOrigin(callback) || !callback.getPath().endsWith("/api/h5/wx/callback")
                    || (!baseUrl.isBlank() && !sameOrigin(callback, URI.create(baseUrl)))) return unavailable();
            if (requireSms && !"ALIYUN".equals(sms.getMode())) return unavailable();
            if (!"PONG".equals(redis.execute((RedisCallback<String>) connection -> connection.ping()))) return unavailable();
            String key = jdbc.queryForObject("""
                    select group_concat(s.column_name order by s.seq_in_index)
                    from information_schema.statistics s join information_schema.tables t
                      on t.table_schema=s.table_schema and t.table_name=s.table_name
                    where s.table_schema=database() and s.table_name='gas_admin_write_request'
                      and s.index_name='PRIMARY' and t.engine='InnoDB'
                    """, String.class);
            if (!"actor_id,operation,request_id".equals(key)) return unavailable();
            jdbc.queryForList("select payload_hash,result_id from gas_admin_write_request limit 0");
            return ResponseEntity.noContent().build();
        } catch (RuntimeException failure) {
            return unavailable();
        }
    }

    private static boolean validOrigin(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                && uri.getRawFragment() == null && uri.getRawQuery() == null;
    }

    private static boolean sameOrigin(URI callback, URI base) {
        return validOrigin(base) && callback.getHost().equalsIgnoreCase(base.getHost())
                && (callback.getPort() < 0 ? 443 : callback.getPort()) == (base.getPort() < 0 ? 443 : base.getPort());
    }

    private static ResponseEntity<Void> unavailable() { return ResponseEntity.status(503).build(); }
}
