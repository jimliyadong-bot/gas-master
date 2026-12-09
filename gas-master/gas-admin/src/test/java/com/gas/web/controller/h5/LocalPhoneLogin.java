package com.gas.web.controller.h5;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;

import com.gas.GasApplication;
import com.gas.common.exception.ServiceException;
import com.gas.gas.h5.H5User;
import com.gas.gas.identity.H5IdentitySessions;

/** Interactive entry point for a separate loopback backend. Compiled in test scope only. */
public final class LocalPhoneLogin {
    private LocalPhoneLogin() {}

    public static void main(String[] args) throws Exception {
        String database = System.getenv().getOrDefault("GAS_LOCAL_DATABASE", "gas_dev");
        if (!java.util.Set.of("gas_dev", "gas_rehearsal").contains(database))
            throw new IllegalArgumentException("仅支持本机 gas_dev 或 gas_rehearsal");
        SpringApplication app = new SpringApplication(GasApplication.class);
        app.setAdditionalProfiles("dev");
        app.addInitializers(context -> {
            var env = context.getEnvironment();
            if (Arrays.stream(env.getActiveProfiles()).anyMatch(p -> p.toLowerCase(Locale.ROOT).contains("prod"))) {
                throw new IllegalStateException("本地登录工具不能在生产 Profile 下启动");
            }
            // Pin this instance to the local development database, even when other projects export a datasource URL.
            env.getPropertySources().addFirst(new MapPropertySource("localPhoneConsole", Map.ofEntries(
                    Map.entry("server.address", "127.0.0.1"),
                    Map.entry("server.port", "9091"),
                    Map.entry("server.servlet.context-path", "/"),
                    Map.entry("spring.datasource.druid.master.url", "jdbc:mysql://127.0.0.1:3306/" + database + "?characterEncoding=utf8&serverTimezone=Asia/Shanghai"),
                    Map.entry("spring.datasource.druid.slave.enabled", "false"),
                    Map.entry("spring.data.redis.host", "127.0.0.1"),
                    Map.entry("gas.redis.namespace", "gas:local-phone:v1:" + database),
                    Map.entry("spring.quartz.job-store-type", "memory"),
                    Map.entry("spring.quartz.properties.org.quartz.jobStore.class", "org.quartz.simpl.RAMJobStore"),
                    Map.entry("spring.quartz.auto-startup", "false"),
                    Map.entry("gas.h5.identity-v1.enabled", "true"),
                    Map.entry("gas.sms.mode", "DISABLED"),
                    Map.entry("gas.h5.jwt-secret", UUID.randomUUID().toString() + UUID.randomUUID())
            )));
        });
        try (ConfigurableApplicationContext context = app.run(args)) {
            var db = context.getBean(JdbcTemplate.class);
            var identities = context.getBean(H5IdentitySessions.class);
            var login = context.getBean(H5WxController.class);
            var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            System.out.println("已连接本机开发环境 " + database + "。保持此窗口打开，输入 q 退出。");
            while (true) {
                System.out.print("请输入测试库已验证的手机号 > ");
                System.out.flush();
                String line = input.readLine();
                if (line == null || "q".equalsIgnoreCase(line.trim())) return;
                try {
                    var member = findUser(line.trim(), db, identities);
                    System.out.println("60 秒内在本机浏览器打开（仅一次有效）：");
                    System.out.println("http://127.0.0.1:5301/mine?h5_code=" + login.issueLoginCode(member));
                } catch (ServiceException e) {
                    System.out.println(e.getMessage());
                }
            }
        }
    }

    private record Account(long id, long version) {}

    static H5User findUser(String phone, JdbcTemplate db, H5IdentitySessions identities) {
        if (!phone.matches("1[3-9][0-9]{9}")) throw new ServiceException("请输入完整的 11 位手机号");
        var rows = db.query("select member_id,auth_version from gas_member where phone=? and phone_bound_at is not null and status='0'",
                (r, n) -> new Account(r.getLong(1), r.getLong(2)), phone);
        if (rows.size() != 1) throw new ServiceException("测试库中未找到唯一、已启用且已验证此手机号的 H5 会员");
        var row = rows.get(0);
        var principal = identities.refresh(row.id(), row.version());
        if (!principal.phoneBound()) throw new ServiceException("手机号绑定已变更，请重新核对");
        return H5User.identity(principal);
    }
}
