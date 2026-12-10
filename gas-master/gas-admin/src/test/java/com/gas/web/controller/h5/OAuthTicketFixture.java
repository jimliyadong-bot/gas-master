package com.gas.web.controller.h5;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;
import static org.mockito.Mockito.*;

public class OAuthTicketFixture {
    private record Ticket(String value, long expires) {}
    private final AtomicLong clock = new AtomicLong();
    public void expireAll() { clock.addAndGet(Duration.ofDays(1).toMillis()); }

    @SuppressWarnings("unchecked")
    public OAuthTicketFixture(H5WxController controller) {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String,String> values = mock(ValueOperations.class);
        var stored = new ConcurrentHashMap<String,Ticket>();
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(),anyString(),any(Duration.class))).thenAnswer(call -> {
            Duration ttl = call.getArgument(2);
            return stored.putIfAbsent(call.getArgument(0), new Ticket(call.getArgument(1), clock.get()+ttl.toMillis())) == null;
        });
        when(redis.execute(any(org.springframework.data.redis.core.script.RedisScript.class),anyList())).thenAnswer(call -> {
            List<String> keys = call.getArgument(1);
            var ticket = stored.remove(keys.get(0));
            return ticket == null || ticket.expires() <= clock.get() ? null : ticket.value();
        });
        ReflectionTestUtils.setField(controller, "tickets", new H5OAuthStore(redis,"fixture"));
    }
}
