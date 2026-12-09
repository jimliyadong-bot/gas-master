package com.gas.web.controller.h5;

import java.sql.ResultSet;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.util.ReflectionTestUtils;

import com.gas.common.exception.ServiceException;
import com.gas.gas.h5.H5TokenService;
import com.gas.gas.identity.H5Identity.Principal;
import com.gas.gas.identity.H5IdentitySessions;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalPhoneLoginTest {
    private static final String PHONE = "13800000001";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final H5IdentitySessions identities = mock(H5IdentitySessions.class);

    private void matchingRows(int count) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong(1)).thenReturn(17L);
        when(row.getLong(2)).thenReturn(3L);
        doAnswer(call -> {
            RowMapper<?> mapper = call.getArgument(1);
            return Collections.nCopies(count, mapper.mapRow(row, 0));
        }).when(db).query(contains("phone=? and phone_bound_at is not null and status='0'"),
                any(RowMapper.class), eq(PHONE));
    }

    @Test void rejectsInvalidInputBeforeLookup() {
        assertThrows(ServiceException.class, () -> LocalPhoneLogin.findUser("123", db, identities));
        verifyNoInteractions(db, identities);
    }

    @Test void requiresOneVerifiedEnabledAccount() throws Exception {
        for (int count : List.of(0, 2)) {
            matchingRows(count);
            assertThrows(ServiceException.class, () -> LocalPhoneLogin.findUser(PHONE, db, identities));
        }
        verifyNoInteractions(identities);
    }

    @Test void propagatesChangedIdentityAndChecksPhoneAgain() throws Exception {
        matchingRows(1);
        when(identities.refresh(17, 3)).thenThrow(new ServiceException("身份已变更"))
                .thenReturn(new Principal(17, 3, null, null, "MEMBER", false, ""));
        assertThrows(ServiceException.class, () -> LocalPhoneLogin.findUser(PHONE, db, identities));
        assertThrows(ServiceException.class, () -> LocalPhoneLogin.findUser(PHONE, db, identities));
    }

    @Test void usesStoredWorkIdentityAndNormalSingleUseExchange() throws Exception {
        matchingRows(1);
        when(identities.refresh(17, 3)).thenReturn(new Principal(17, 3, 9L, 4L, "STAFF", true, ""));
        var user = LocalPhoneLogin.findUser(PHONE, db, identities);
        assertEquals("STAFF", user.getRole());
        assertEquals(4L, user.getStationId());
        var controller = new H5WxController();
        var tokens = mock(H5TokenService.class);
        ReflectionTestUtils.setField(controller, "tokenService", tokens);
        when(tokens.issue(user)).thenReturn("fixture-token");
        String code = controller.issueLoginCode(user);
        assertTrue(code.matches("[0-9a-f]{32}"));
        assertEquals("fixture-token", controller.exchange(code).get("data"));
        assertNotEquals(0, controller.exchange(code).get("code"));
    }
}
