package com.gas.web.controller.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import com.gas.common.exception.ServiceException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gas.system.domain.SysUserOnline;
import com.gas.system.domain.SysNotice;

class AdminWriteRequestsTest {
    static final String ID = "1234567890abcdef1234567890abcdef";

    /** Single-key model of the primary-key insert lock held through transaction completion. */
    static class ReceiptJdbc extends JdbcTemplate {
        final ReentrantLock lock = new ReentrantLock();
        final CountDownLatch contender = new CountDownLatch(1);
        String hash;
        Long result;

        long transaction(Supplier<Long> work) {
            try { return work.get(); }
            finally { if (lock.isHeldByCurrentThread()) lock.unlock(); }
        }
        @Override public int update(String sql, Object... args) {
            if (sql.contains("on duplicate key update")) {
                if (lock.isLocked()) contender.countDown();
                lock.lock();
                if (hash == null) hash = (String) args[3];
                return 1;
            }
            assertTrue(sql.contains("result_id is null") && lock.isHeldByCurrentThread());
            if (result != null) return 0;
            result = (Long) args[0];
            return 1;
        }
        @Override public <T> T queryForObject(String sql, RowMapper<T> mapper, Object... args) {
            assertTrue(sql.contains("for update") && lock.isHeldByCurrentThread());
            try {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getString(1)).thenReturn(hash);
                when(rs.getObject(2, Long.class)).thenReturn(result);
                return mapper.mapRow(rs, 0);
            } catch (SQLException failure) { throw new AssertionError(failure); }
        }
    }

    @Test void twoConcurrentAttemptsAndLostResponseReplayOneResult() throws Exception {
        var jdbc = new ReceiptJdbc();
        var commands = new AdminWriteRequests(jdbc);
        var count = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> jdbc.transaction(() -> commands.execute(7, "PAYMENT", ID, () -> {
                count.incrementAndGet();
                entered.countDown();
                try { assertTrue(jdbc.contender.await(5, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return 42L;
            }, new BigDecimal("2.30"))));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var second = executor.submit(() -> jdbc.transaction(() -> commands.execute(7, "PAYMENT", ID,
                    () -> { count.incrementAndGet(); return 43L; }, new BigDecimal("2.3"))));
            assertEquals(42L, first.get(10, TimeUnit.SECONDS));
            assertEquals(42L, second.get(10, TimeUnit.SECONDS));
            assertEquals(1, count.get());
            assertThrows(ServiceException.class, () -> jdbc.transaction(() -> commands.execute(7, "PAYMENT", ID,
                    () -> fail("changed input must never run"), new BigDecimal("2.4"))));
        } finally { executor.shutdownNow(); }
    }

    @Test void invalidIdsNeverOpenAReceiptAndFieldBoundariesAreUnambiguous() {
        var jdbc = mock(JdbcTemplate.class);
        var commands = new AdminWriteRequests(jdbc);
        assertThrows(ServiceException.class, () -> commands.execute(7, "RECEIPT", "", () -> 1L));
        verifyNoInteractions(jdbc);
        assertNotEquals(AdminWriteRequests.fingerprint("a", "bc"), AdminWriteRequests.fingerprint("ab", "c"));
        assertNotEquals(AdminWriteRequests.fingerprint((Object) null), AdminWriteRequests.fingerprint(""));
    }

    @Test void monitorJsonExposesOnlyTheManagementIdentifier() throws Exception {
        SysUserOnline online = new SysUserOnline();
        online.setManagementId("management-id");
        online.setSessionId("private-test-value");
        online.setSessionData(new byte[]{1});
        var json = new ObjectMapper().valueToTree(online);
        assertEquals("management-id", json.path("managementId").asText());
        assertFalse(json.has("sessionId") || json.has("sessionData") || json.has("session"));
    }

    @Test void noticeReadAndEditRetainAllowedFormattingAndDropUnsupportedAttributes() {
        var notice = new SysNotice();
        notice.setNoticeContent("<p id='legacy-id'><strong>公告</strong><img src='/profile/photo.png'></p>");
        String html = notice.getNoticeContent();
        assertTrue(html.contains("<strong>公告</strong>") && html.contains("/profile/photo.png"));
        assertFalse(html.contains("legacy-id"));
        notice.setNoticeContent(html);
        assertEquals(html, notice.getNoticeContent());
    }
}
