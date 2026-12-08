package com.gas.gas;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.shiro.session.InvalidSessionException;
import org.apache.shiro.session.mgt.DefaultSessionKey;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.gas.common.core.session.OnlineSession;
import com.gas.common.utils.spring.SpringUtils;
import com.gas.framework.shiro.service.SysShiroService;
import com.gas.framework.shiro.session.OnlineSessionDAO;
import com.gas.framework.shiro.session.OnlineSessionFactory;
import com.gas.framework.shiro.web.session.OnlineWebSessionManager;
import com.gas.system.domain.SysUserOnline;
import com.gas.system.service.ISysUserOnlineService;

/** Offline regression: use synthetic sessions, never connect to the application database. */
class GasOnlineSessionRestoreTest
{
    private static final String ID = "session-restore-test";
    private final OnlineSessionFactory factory = new OnlineSessionFactory();

    private byte[] serialize(Object value) throws Exception
    {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new ObjectOutputStream(bytes))
        {
            stream.writeObject(value);
        }
        return bytes.toByteArray();
    }

    private SysUserOnline row(byte[] data)
    {
        var row = new SysUserOnline();
        row.setSessionId(ID);
        row.setLoginName("session-test-user");
        row.setSessionData(data);
        return row;
    }

    private byte[] oldPackageSession() throws Exception
    {
        byte[] data = serialize(new OnlineSession());
        byte[] name = OnlineSession.class.getName().getBytes(StandardCharsets.UTF_8);
        // Rewrite only the serialized class descriptor, including its UTF length.
        int offset = -1;
        for (int i = 2; i <= data.length - name.length; i++)
        {
            if (Arrays.equals(name, Arrays.copyOfRange(data, i, i + name.length)))
            {
                offset = i;
                break;
            }
        }
        assertTrue(offset >= 2);
        var bytes = new ByteArrayOutputStream();
        bytes.write(data, 0, offset - 2);
        new DataOutputStream(bytes).writeUTF("com.ruoyi.common.core.session.OnlineSession");
        bytes.write(data, offset + name.length, data.length - offset - name.length);
        return bytes.toByteArray();
    }

    private void assertStopped(SysUserOnline row)
    {
        var restored = (OnlineSession) factory.createSession(row);
        assertEquals(ID, restored.getId());
        assertNotNull(restored.getStopTimestamp());
        assertThrows(InvalidSessionException.class, restored::validate);
        assertNull(restored.getUserId());
        assertTrue(restored.getAttributeKeys().isEmpty());
    }

    @Test void currentSessionRestoresAttributesAndMissingId() throws Exception
    {
        var source = new OnlineSession();
        source.setUserId(123L);
        source.setAttribute("synthetic-auth", "test-only");
        var restored = (OnlineSession) factory.createSession(row(serialize(source)));
        assertEquals(ID, restored.getId());
        assertEquals(123L, restored.getUserId());
        assertEquals("test-only", restored.getAttribute("synthetic-auth"));
        assertDoesNotThrow(restored::validate);
    }

    @Test void oldPackageSessionIsStoppedWithoutRecoveringFallbackAuthentication() throws Exception
    {
        var row = row(oldPackageSession());
        try (var stream = new ObjectInputStream(new ByteArrayInputStream(row.getSessionData())))
        {
            assertThrows(ClassNotFoundException.class, stream::readObject);
        }
        var fallback = new OnlineSession();
        fallback.setUserId(456L);
        fallback.setAttribute("synthetic-auth", "must-not-recover");
        row.setSession(fallback);
        assertStopped(row);
    }

    @Test void corruptedDataIsStopped()
    {
        assertStopped(row(new byte[] { 1, 2, 3, 4 }));
    }

    @Test void unexpectedSerializedTypeIsStopped() throws Exception
    {
        assertStopped(row(serialize("not a session")));
    }

    @Test void serializedNullIsStopped() throws Exception
    {
        assertStopped(row(serialize(null)));
    }

    @Test void metadataOnlyFallbackRemainsSupported()
    {
        var row = row(null);
        assertNull(factory.createSession(row));
        var fallback = new OnlineSession();
        row.setSession(fallback);
        assertSame(fallback, factory.createSession(row));
        assertEquals(ID, fallback.getId());
    }

    private OnlineWebSessionManager manager(ISysUserOnlineService onlineService)
    {
        var service = new SysShiroService();
        ReflectionTestUtils.setField(service, "onlineService", onlineService);
        ReflectionTestUtils.setField(service, "onlineSessionFactory", factory);
        var dao = new OnlineSessionDAO();
        ReflectionTestUtils.setField(dao, "sysShiroService", service);
        var manager = new OnlineWebSessionManager();
        manager.setSessionDAO(dao);
        manager.setSessionValidationSchedulerEnabled(false);
        return manager;
    }

    @Test void requestRejectsAndDeletesIncompatibleSession() throws Exception
    {
        var online = mock(ISysUserOnlineService.class);
        var stored = new AtomicReference<>(row(oldPackageSession()));
        when(online.selectOnlineById(ID)).thenAnswer(call -> stored.get());
        doAnswer(call -> { stored.set(null); return null; }).when(online).deleteOnlineById(ID);
        var manager = manager(online);
        assertThrows(InvalidSessionException.class, () -> manager.getSession(new DefaultSessionKey(ID)));
        assertNull(stored.get());
        verify(online).deleteOnlineById(ID);
        assertThrows(InvalidSessionException.class, () -> manager.getSession(new DefaultSessionKey(ID)));
    }

    @Test void validationSchedulerClearsIncompatibleRowAndDoesNotReadItAgain() throws Exception
    {
        var online = mock(ISysUserOnlineService.class);
        var row = row(oldPackageSession());
        when(online.selectOnlineByExpired(any())).thenReturn(List.of(row), List.of());
        when(online.selectOnlineById(ID)).thenReturn(row);
        var manager = manager(online);
        try (var spring = mockStatic(SpringUtils.class))
        {
            spring.when(() -> SpringUtils.getBean(ISysUserOnlineService.class)).thenReturn(online);
            manager.validateSessions();
            manager.validateSessions();
        }
        verify(online).batchDeleteOnline(List.of(ID));
        verify(online).removeUserCache("session-test-user", ID);
        verify(online, times(1)).selectOnlineById(ID);
    }
}
