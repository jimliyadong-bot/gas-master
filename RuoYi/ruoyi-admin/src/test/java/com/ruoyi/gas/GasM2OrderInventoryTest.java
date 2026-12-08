package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import javax.sql.DataSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.gas.domain.GasOrder;
import com.ruoyi.gas.domain.GasPayTxn;
import com.ruoyi.gas.h5.H5TokenService;
import com.ruoyi.gas.h5.H5User;
import com.ruoyi.gas.mapper.GasPayTxnMapper;
import com.ruoyi.gas.service.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.any;

/**
 * M2-01: real MySQL and loopback HTTP. Only explicitly authorized local ry is allowed.
 * Fixtures are committed for HTTP/concurrency and deleted by their generated IDs.
 * Expected quantities are hand-calculated from PRD, never obtained from preview().
 * Signed fixture identities exercise JWT/MVC/service authentication, not real WeChat.
 */
@EnabledIfEnvironmentVariable(named = "GAS_ALLOW_DB_TESTS", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "spring.quartz.auto-startup=false", "spring.quartz.job-store-type=memory",
        "gas.h5.mock-mode=true", "spring.datasource.druid.slave.enabled=false", "ruoyi.addressEnabled=false" })
class GasM2OrderInventoryTest
{
    @org.springframework.test.context.DynamicPropertySource
    static void isolatedTarget(org.springframework.test.context.DynamicPropertyRegistry r) { GasLocalTestTarget.register(r); }
    @Autowired private DataSource datasource;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate tx;
    @Autowired private IH5OrderService orders;
    @Autowired private IH5StaffService staff;
    @Autowired private IGasShiftService shifts;
    @Autowired private IInventoryService inventory;
    @MockitoSpyBean private InventoryAccountingGate accountingGate;
    @MockitoSpyBean private com.ruoyi.gas.mapper.GasOrderLogMapper orderLogs;
    @Autowired private IGasCouponService coupons;
    @Autowired private GasPayTxnMapper payments;
    @Autowired private H5TokenService tokens;
    @LocalServerPort private int port;
    private final List<Fixture> fixtures = new ArrayList<>();
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach void approvedTargetOnly() throws Exception
    {
        try (var connection = datasource.getConnection()) {
            URI uri = URI.create(connection.getMetaData().getURL().substring(5));
            assertEquals("127.0.0.1", uri.getHost(), "force approved loopback before any fixture write");
            assertEquals(3306, uri.getPort());
            GasLocalTestTarget.assertExpected(connection);
            assertEquals("LEGACY",GasLocalTestTarget.mode());
        }
        assertEquals(0, jdbc.queryForObject("select count(*) from gas_inventory_accounting_migration", Integer.class));
        // Test-local substitute only; do not activate the database to run request-path regression.
        doNothing().when(accountingGate).requireActive();
    }

    @ParameterizedTest
    @ValueSource(strings = { "10", "10.01" })
    void selfEnoughOrExactDoesNotReserve(String available)
    {
        Fixture f = fixture(available);
        Map<String, Object> before = pool(f);
        GasOrder order = orders.createOrder(f.member(), f.gunId, bd("35"));
        assertEquals(GasOrder.STATUS_WAIT_PAY, order.getStatus());
        assertDecimal("10", order.getEstVolume());
        assertEquals(before, pool(f));
        assertNoInventoryWrites(f);
    }

    @ParameterizedTest
    @ValueSource(strings = { "9.99", "0", "-1" })
    void selfInsufficientRollsBackWithoutOrderOrCouponOccupation(String available)
    {
        Fixture f = fixture(available);
        long coupon = coupon(f);
        Map<String, Object> before = pool(f);
        ServiceException error = assertThrows(ServiceException.class,
                () -> orders.createOrder(f.member(), f.gunId, bd("35"), coupon, "m2-self-shortage"));
        assertTrue(error.getMessage().contains("库存不足"));
        assertEquals(0, count("gas_order", "station_id", f.stationId));
        // No surviving-order join: early rejection must not even attempt an order-log insert.
        verify(orderLogs, never()).insertLog(any(com.ruoyi.gas.domain.GasOrderLog.class));
        assertEquals("UNUSED", jdbc.queryForObject("select status from gas_coupon where coupon_id=?", String.class, coupon));
        assertEquals(before, pool(f));
        assertNoInventoryWrites(f);
    }

    @ParameterizedTest
    @ValueSource(strings = { "10", "10.01" })
    void proxyEnoughOrExactDoesNotReserve(String available)
    {
        Fixture f = fixture(available);
        long shift = shifts.startShift(f.staff()).getShiftId();
        String code = orders.memberToken(f.member()).getToken();
        Map<String, Object> before = pool(f);
        GasOrder order = staff.createProxyOrder(f.staff(), code, shift, f.gunId, bd("35"));
        assertEquals(GasOrder.STATUS_WAIT_CONFIRM, order.getStatus());
        assertDecimal("10", order.getEstVolume());
        assertEquals(before, pool(f));
        assertNoInventoryWrites(f);
    }

    @ParameterizedTest
    @ValueSource(strings = { "9.99", "0", "-1" })
    void proxyInsufficientKeepsMemberCodeAndCanRetry(String available)
    {
        Fixture f = fixture(available);
        long shift = shifts.startShift(f.staff()).getShiftId();
        var code = orders.memberToken(f.member());
        Map<String, Object> before = pool(f);
        ServiceException error = assertThrows(ServiceException.class,
                () -> staff.createProxyOrder(f.staff(), code.getToken(), shift, f.gunId, bd("35")));
        assertTrue(error.getMessage().contains("库存不足"));
        assertEquals(0, count("gas_order", "station_id", f.stationId));
        assertNull(jdbc.queryForObject("select used_at from gas_dynamic_token where token_id=?", Object.class, code.getTokenId()));
        assertEquals(before, pool(f));
        assertNoInventoryWrites(f);
        setAvailable(f, "10");
        GasOrder retried = staff.createProxyOrder(f.staff(), code.getToken(), shift, f.gunId, bd("35"));
        assertEquals(GasOrder.STATUS_WAIT_CONFIRM, retried.getStatus());
        assertEquals(1, count("gas_order", "station_id", f.stationId));
        assertNoInventoryWrites(f);
    }

    @Test void usesNetAvailableAndDoesNotBorrowAnotherStationOrGas()
    {
        Fixture f = fixture("100");
        Fixture other = fixture("1000");
        jdbc.update("insert into gas_inventory_pool(station_id,buyer_id,gas_type,total_in) values(?,?,'LNG',1000)", f.stationId, f.buyerId);
        // 100 + 5 - 15 - 80 = 10, despite 100 gross receipts.
        jdbc.update("update gas_inventory_pool set adjusted=5,consumed=15,reserved=80 where station_id=? and gas_type='CNG'", f.stationId);
        Map<String, Object> otherBefore = pool(other);
        assertDecimal("10", orders.createOrder(f.member(), f.gunId, bd("35")).getEstVolume());
        assertThrows(ServiceException.class, () -> orders.createOrder(f.member(), f.gunId, bd("35.04")));
        assertEquals(otherBefore, pool(other));
        assertDecimal("1000", jdbc.queryForObject("select total_in from gas_inventory_pool where station_id=? and gas_type='LNG'", BigDecimal.class, f.stationId));
        long shift = shifts.startShift(f.staff()).getShiftId();
        String code = orders.memberToken(f.member()).getToken();
        assertThrows(ServiceException.class, () -> staff.createProxyOrder(f.staff(), code, shift, f.gunId, bd("35.04")));
        assertNoInventoryWrites(f);
    }

    @ParameterizedTest
    @ValueSource(strings = { "CNG", "LNG" })
    void gasSpecificBoundaryInBothPaths(String gasType)
    {
        Fixture f = fixture("9.99");
        jdbc.update("update gas_gun set gas_type=? where gun_id=?", gasType, f.gunId);
        jdbc.update("update gas_inventory_pool set gas_type=? where station_id=?", gasType, f.stationId);
        long shift = shifts.startShift(f.staff()).getShiftId();
        String code = orders.memberToken(f.member()).getToken();
        assertThrows(ServiceException.class, () -> orders.createOrder(f.member(), f.gunId, bd("35")));
        assertThrows(ServiceException.class, () -> staff.createProxyOrder(f.staff(), code, shift, f.gunId, bd("35")));
        jdbc.update("update gas_inventory_pool set total_in=10 where station_id=?", f.stationId);
        GasOrder self = orders.createOrder(f.member(), f.gunId, bd("35"));
        GasOrder proxy = staff.createProxyOrder(f.staff(), code, shift, f.gunId, bd("35"));
        assertEquals(gasType, self.getGasType());
        assertEquals(gasType, proxy.getGasType());
        assertDecimal("10", self.getEstVolume());
        assertDecimal("10", proxy.getEstVolume());
        assertDecimal("0", jdbc.queryForObject("select reserved from gas_inventory_pool where station_id=?", BigDecimal.class, f.stationId));
        assertNoInventoryWrites(f);
    }

    /** Safety preflight for legacy tests whose cleanup uses fixed fixture prefixes. */
    @Test void legacyRegressionFixturePrefixesAreAbsent()
    {
        assertEquals(0, jdbc.queryForObject("select count(*) from gas_buyer where buyer_name like 'JUnit%'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from sys_dept where dept_name like 'JUnit%'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from gas_station where station_code like 'JUNIT%'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from gas_member where openid like 'MOCK-ORD-%' or openid like 'JUNIT6-%' or openid='MOCK-JUNIT-USER'", Integer.class));
    }

    @Test void couponAndProxyConfirmationKeepOriginalEstimateAndPayOnlyReservation()
    {
        Fixture f = fixture("10");
        long coupon = coupon(f);
        GasOrder self = orders.createOrder(f.member(), f.gunId, bd("35"), coupon, "m2-coupon-self");
        assertDecimal("30", self.getPayAmount());
        assertDecimal("10", self.getEstVolume());
        assertNoInventoryWrites(f);
        long shift = shifts.startShift(f.staff()).getShiftId();
        GasOrder proxy = staff.createProxyOrder(f.staff(), orders.memberToken(f.member()).getToken(), shift, f.gunId, bd("35"));
        pay(f, self);
        assertDecimal("10", (BigDecimal) pool(f).get("reserved"));
        // No new stock gate at confirmation: order was checked when created.
        GasOrder confirmed = orders.confirmProxyOrder(f.member(), proxy.getOrderNo(), coupon(f));
        assertDecimal("10", confirmed.getEstVolume());
        assertDecimal("30", confirmed.getPayAmount());
        assertDecimal("10", (BigDecimal) pool(f).get("reserved"));
        pay(f, confirmed);
        assertDecimal("20", (BigDecimal) pool(f).get("reserved"));
        assertEquals(2, jdbc.queryForObject("select count(*) from gas_inventory_ledger where pool_id=? and biz_type='RESERVE'", Integer.class, pool(f).get("pool_id")));
    }

    @Test void zeroRoundedEstimateRejectedInBothPathsWithoutSideEffects()
    {
        Fixture f = fixture("10");
        assertThrows(ServiceException.class, () -> orders.createOrder(f.member(), f.gunId, bd("0.01")));
        long shift = shifts.startShift(f.staff()).getShiftId();
        var code = orders.memberToken(f.member());
        assertThrows(ServiceException.class, () -> staff.createProxyOrder(f.staff(), code.getToken(), shift, f.gunId, bd("0.01")));
        assertEquals(0, count("gas_order", "station_id", f.stationId));
        assertNull(jdbc.queryForObject("select used_at from gas_dynamic_token where token_id=?", Object.class, code.getTokenId()));
        // 0.02 / 3.5 rounds up to 0.01, not zero.
        assertDecimal("0.01", orders.createOrder(f.member(), f.gunId, bd("0.02")).getEstVolume());
        assertDecimal("0.01", staff.createProxyOrder(f.staff(), code.getToken(), shift, f.gunId, bd("0.02")).getEstVolume());
        assertNoInventoryWrites(f);
    }

    @Test void retryReturnsOriginalOrderAfterStockAndPriceChange()
    {
        Fixture f = fixture("10");
        GasOrder first = orders.createOrder(f.member(), f.gunId, bd("35"), null, "m2-original-request");
        setAvailable(f, "0");
        jdbc.update("update gas_gun_price set price=7 where gun_id=?", f.gunId);
        GasOrder retry = orders.createOrder(f.member(), f.gunId, bd("35"), null, "m2-original-request");
        assertEquals(first.getOrderId(), retry.getOrderId());
        assertDecimal("10", retry.getEstVolume());
        assertDecimal("3.5", retry.getUnitPrice());
        assertThrows(ServiceException.class, () -> orders.createOrder(f.member(), f.gunId, bd("36"), null, "m2-original-request"));
        assertThrows(ServiceException.class, () -> orders.createOrder(f.member(), f.gunId, bd("35"), null, "m2-new-request"));
        assertEquals(1, count("gas_order", "station_id", f.stationId));
        setAvailable(f, "10");
        GasOrder currentPrice = orders.createOrder(f.member(), f.gunId, bd("35"), null, "m2-current-price");
        assertDecimal("5", currentPrice.getEstVolume());
        assertDecimal("7", currentPrice.getUnitPrice());
        assertNoInventoryWrites(f);
    }

    @Test void noPoolStillRejectsBothPaths()
    {
        Fixture f = fixture("10");
        jdbc.update("delete from gas_inventory_pool where station_id=?", f.stationId);
        assertThrows(ServiceException.class, () -> orders.createOrder(f.member(), f.gunId, bd("35")));
        long shift = shifts.startShift(f.staff()).getShiftId();
        String code = orders.memberToken(f.member()).getToken();
        assertThrows(ServiceException.class, () -> staff.createProxyOrder(f.staff(), code, shift, f.gunId, bd("35")));
        assertEquals(0, count("gas_order", "station_id", f.stationId));
    }

    @Test void concurrentUnpaidOrdersMayBothPassWithoutReserving() throws Exception
    {
        Fixture f = fixture("10");
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<GasOrder> create = () -> { assertTrue(start.await(10, TimeUnit.SECONDS)); return orders.createOrder(f.member(), f.gunId, bd("35")); };
            Future<GasOrder> a = executor.submit(create);
            Future<GasOrder> b = executor.submit(create);
            start.countDown();
            assertNotEquals(a.get(20, TimeUnit.SECONDS).getOrderId(), b.get(20, TimeUnit.SECONDS).getOrderId());
            assertEquals(2, count("gas_order", "station_id", f.stationId));
            assertDecimal("0", (BigDecimal) pool(f).get("reserved"));
            assertNoInventoryWrites(f);
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test void stockCheckUsesCurrentReadInsteadOfOlderRepeatableReadSnapshot() throws Exception
    {
        Fixture f = fixture("10");
        GasOrder existing = orders.createOrder(f.member(), f.gunId, bd("3.5"));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            tx.executeWithoutResult(status -> {
                assertDecimal("10", inventory.selectPoolByStationGas(f.stationId, "CNG").getAvailable());
                try {
                    executor.submit(() -> pay(f, existing))
                            .get(15, TimeUnit.SECONDS);
                } catch (Exception e) { throw new IllegalStateException("controlled reserve failed", e); }
                assertThrows(ServiceException.class, () -> orders.createOrder(f.member(), f.gunId, bd("35")));
                status.setRollbackOnly();
            });
            assertEquals(1, count("gas_order", "station_id", f.stationId));
            assertDecimal("1", (BigDecimal) pool(f).get("reserved"));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test void realHttpSelfStockErrorsRetryAndAuthentication() throws Exception
    {
        Fixture f = fixture("9.99");
        String bearer = tokens.issue(f.member());
        Map<String, Object> input = Map.of("gunId", f.gunId, "orderAmount", "35", "requestId", "m2-http-self");
        JsonNode rejected = post("/api/h5/c/order", bearer, input);
        assertNotEquals(0, rejected.path("code").asInt());
        assertTrue(rejected.path("msg").asText().contains("库存不足"), () -> safeError(rejected));
        assertEquals(0, count("gas_order", "station_id", f.stationId));
        assertNotEquals(0, post("/api/h5/c/order", null, input).path("code").asInt());
        setAvailable(f, "10");
        JsonNode accepted = post("/api/h5/c/order", bearer, input);
        assertEquals(0, accepted.path("code").asInt(), () -> safeError(accepted));
        assertDecimal("10", accepted.path("data").path("estVolume").decimalValue());
        setAvailable(f, "0");
        assertEquals(accepted.path("data").path("orderNo"), post("/api/h5/c/order", bearer, input).path("data").path("orderNo"));
        assertEquals(1, count("gas_order", "station_id", f.stationId));
        assertNoInventoryWrites(f);
    }

    @Test void realHttpProxyStockErrorsPreserveCodeAndStaffGuards() throws Exception
    {
        Fixture f = fixture("9.99");
        Fixture other = fixture("100");
        String bearer = tokens.issue(f.staff());
        String code = orders.memberToken(f.member()).getToken();
        long shift = shifts.startShift(f.staff()).getShiftId();
        String path = "/api/h5/s/proxy/order";
        Map<String, Object> input = Map.of("token", code, "shiftId", shift, "gunId", f.gunId, "orderAmount", "35");
        JsonNode rejected = post(path, bearer, input);
        assertNotEquals(0, rejected.path("code").asInt());
        assertTrue(rejected.path("msg").asText().contains("库存不足"), () -> safeError(rejected));
        assertNotEquals(0, post(path, tokens.issue(f.member()), input).path("code").asInt());
        assertNotEquals(0, post(path, tokens.issue(other.staff()), input).path("code").asInt());
        assertNotEquals(0, post(path, bearer, Map.of("token", code, "shiftId", shift, "gunId", other.gunId, "orderAmount", "35")).path("code").asInt());
        assertEquals(0, count("gas_order", "station_id", f.stationId));
        setAvailable(f, "10");
        JsonNode accepted = post(path, bearer, input);
        assertEquals(0, accepted.path("code").asInt(), () -> safeError(accepted));
        assertEquals("WAIT_CONFIRM", accepted.path("data").path("status").asText());
        assertDecimal("10", accepted.path("data").path("estVolume").decimalValue());
        assertNotEquals(0, post(path, bearer, input).path("code").asInt());
        assertEquals(1, count("gas_order", "station_id", f.stationId));
        assertNoInventoryWrites(f);
    }

    private JsonNode post(String path, String bearer, Object body) throws Exception
    {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json")
                .header("Accept", "application/json").header("X-Requested-With", "XMLHttpRequest")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        // Do not print bodies: they may contain authentication material.
        assertTrue(response.headers().firstValue("content-type").orElse("").contains("json"));
        return json.readTree(response.body());
    }

    private String safeError(JsonNode result)
    {
        return "code=" + result.path("code").asInt() + ", reason="
                + result.path("msg").asText().replaceAll("[^\\p{IsHan}]", "");
    }

    private void pay(Fixture f, GasOrder order)
    {
        orders.pay(f.member(), order.getOrderNo());
        GasPayTxn payment = payments.selectPayingByOrderId(order.getOrderId());
        String channel = "M2-" + UUID.randomUUID();
        assertEquals("success", orders.handleNotify(payment.getMerchantId(), payment.getOutTradeNo(), channel, "WECHAT", payment.getAmount().toPlainString(), "{}"));
        assertEquals("success", orders.handleNotify(payment.getMerchantId(), payment.getOutTradeNo(), channel, "WECHAT", payment.getAmount().toPlainString(), "{}"));
    }

    private long coupon(Fixture f)
    {
        Long template = tx.execute(status -> {
            jdbc.update("insert into gas_coupon_template(buyer_id,name,face_value,threshold_amount,valid_type,valid_days,total_qty,status) values(?,'M2 coupon',5,20,'DAYS',30,1,'0')", f.buyerId);
            return id();
        });
        return coupons.issue(template, f.memberId, null, "m2-test").getCouponId();
    }

    private Fixture fixture(String available)
    {
        Fixture f = new Fixture();
        fixtures.add(f);
        tx.executeWithoutResult(status -> {
            String tag = "M201-" + UUID.randomUUID().toString().substring(0, 8);
            f.openid = tag;
            jdbc.update("insert into gas_buyer(buyer_name,status) values(?,'0')", tag);
            f.buyerId = id();
            jdbc.update("insert into sys_dept(parent_id,ancestors,dept_name,order_num,status,del_flag) values(100,'0,100',?,99,'0','0')", tag);
            f.deptId = id();
            jdbc.update("insert into gas_station(buyer_id,dept_id,station_code,station_name,qr_token,status) values(?,?,?,?,?,'0')", f.buyerId, f.deptId, tag, tag, UUID.randomUUID().toString());
            f.stationId = id();
            jdbc.update("insert into gas_gun(station_id,gun_no,gas_type,status) values(?,1,'CNG','0')", f.stationId);
            f.gunId = id();
            jdbc.update("insert into gas_gun_price(gun_id,price,effective_from) values(?,3.5,date_sub(sysdate(),interval 1 minute))", f.gunId);
            jdbc.update("insert into gas_inventory_pool(station_id,buyer_id,gas_type,total_in) values(?,?,'CNG',?)", f.stationId, f.buyerId, bd(available));
            jdbc.update("insert into gas_buyer_merchant(buyer_id,channel,merchant_no,status) values(?,'LAKALA',?,'0')", f.buyerId, tag);
            jdbc.update("insert into gas_member(openid,phone,phone_bound_at,status) values(?,?,sysdate(),'0')", tag, "139" + String.format("%08d", ThreadLocalRandom.current().nextInt(100000000)));
            f.memberId = id();
            jdbc.update("insert into sys_user(login_name,user_name,password,status,del_flag,dept_id) values(?,?,'unused','0','0',?)", tag, tag, f.deptId);
            f.staffId = id();
            jdbc.update("insert into sys_user_role(user_id,role_id) values(?,103)", f.staffId);
            jdbc.update("insert into gas_staff_binding(user_id,openid,station_id,bound_at) values(?,?,?,sysdate())", f.staffId, tag + "-staff", f.stationId);
        });
        return f;
    }

    private Long id() { return jdbc.queryForObject("select last_insert_id()", Long.class); }
    private int count(String table, String field, Long id) { return jdbc.queryForObject("select count(*) from " + table + " where " + field + "=?", Integer.class, id); }
    private Map<String, Object> pool(Fixture f) { return jdbc.queryForMap("select * from gas_inventory_pool where station_id=? and gas_type='CNG'", f.stationId); }
    private void setAvailable(Fixture f, String qty) { jdbc.update("update gas_inventory_pool set total_in=? where station_id=? and gas_type='CNG'", bd(qty), f.stationId); }
    private void assertNoInventoryWrites(Fixture f) { assertEquals(0, jdbc.queryForObject("select count(*) from gas_inventory_ledger where pool_id in (select pool_id from gas_inventory_pool where station_id=?)", Integer.class, f.stationId)); }
    private static BigDecimal bd(String value) { return new BigDecimal(value); }
    private static void assertDecimal(String expected, BigDecimal actual) { assertNotNull(actual); assertEquals(0, bd(expected).compareTo(actual)); }

    @AfterEach void cleanup()
    {
        for (Fixture f : fixtures) {
            List<Long> createdOrders = jdbc.queryForList("select order_id from gas_order where station_id=?", Long.class, f.stationId);
            List<Long> createdPools = jdbc.queryForList("select pool_id from gas_inventory_pool where station_id=?", Long.class, f.stationId);
            tx.executeWithoutResult(status -> {
                String orderIds = "(select order_id from gas_order where station_id=?)";
                for (String table : List.of("gas_inventory_allocation", "gas_inventory_consumption", "gas_inventory_reservation", "gas_inventory_reserve_task"))
                    jdbc.update("delete from " + table + " where pool_id in (select pool_id from gas_inventory_pool where station_id=?)", f.stationId);
                jdbc.update("delete from gas_dynamic_token where token_type='REDEEM' and ref_id in " + orderIds, f.stationId);
                jdbc.update("delete from gas_dynamic_token where token_type='MEMBER' and ref_id=?", f.memberId);
                jdbc.update("delete from gas_coupon where member_id=?", f.memberId);
                jdbc.update("delete from gas_coupon_template where buyer_id=?", f.buyerId);
                jdbc.update("delete from gas_order_log where order_id in " + orderIds, f.stationId);
                jdbc.update("delete from gas_pay_txn where order_id in " + orderIds, f.stationId);
                jdbc.update("delete from gas_order where station_id=?", f.stationId);
                jdbc.update("delete from gas_inventory_ledger where pool_id in (select pool_id from gas_inventory_pool where station_id=?)", f.stationId);
                jdbc.update("delete from gas_inventory_pool where station_id=?", f.stationId);
                jdbc.update("delete from gas_shift where station_id=?", f.stationId);
                jdbc.update("delete from gas_gun_price where gun_id=?", f.gunId);
                jdbc.update("delete from gas_gun where station_id=?", f.stationId);
                jdbc.update("delete from gas_staff_binding where user_id=?", f.staffId);
                jdbc.update("delete from sys_user_role where user_id=?", f.staffId);
                jdbc.update("delete from sys_user where user_id=?", f.staffId);
                jdbc.update("delete from gas_buyer_merchant where buyer_id=?", f.buyerId);
                jdbc.update("delete from gas_station where station_id=?", f.stationId);
                jdbc.update("delete from sys_dept where dept_id=?", f.deptId);
                jdbc.update("delete from gas_member where member_id=?", f.memberId);
                jdbc.update("delete from gas_buyer where buyer_id=?", f.buyerId);
            });
            assertEquals(0, count("gas_station", "station_id", f.stationId));
            assertEquals(0, count("gas_order", "station_id", f.stationId));
            assertEquals(0, count("gas_inventory_pool", "station_id", f.stationId));
            assertEquals(0, count("gas_member", "member_id", f.memberId));
            assertEquals(0, count("sys_user", "user_id", f.staffId));
            assertEquals(0, count("gas_shift", "station_id", f.stationId));
            assertEquals(0, count("gas_coupon", "member_id", f.memberId));
            assertEquals(0, count("gas_buyer", "buyer_id", f.buyerId));
            for (Long orderId : createdOrders) {
                assertEquals(0, count("gas_order_log", "order_id", orderId));
                assertEquals(0, count("gas_pay_txn", "order_id", orderId));
            }
            for (Long poolId : createdPools) assertEquals(0, count("gas_inventory_ledger", "pool_id", poolId));
        }
    }

    private static final class Fixture
    {
        private Long buyerId, deptId, stationId, gunId, memberId, staffId;
        private String openid;
        private H5User member() { return H5User.member(openid, memberId, true); }
        private H5User staff() { return H5User.staff(openid + "-staff", staffId, stationId, H5User.ROLE_STAFF); }
    }
}
