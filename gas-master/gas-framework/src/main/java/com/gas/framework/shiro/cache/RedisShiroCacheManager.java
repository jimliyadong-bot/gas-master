package com.gas.framework.shiro.cache;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.shiro.cache.Cache;
import org.apache.shiro.cache.CacheException;
import org.apache.shiro.session.Session;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gas.common.core.cache.NamedCacheManager;
import com.gas.common.core.cache.SessionRegistry;
import com.gas.common.core.session.OnlineSession;
import org.apache.shiro.session.UnknownSessionException;

/** Shiro cache backed by Redis; no local fallback on connection failure. */
public class RedisShiroCacheManager implements NamedCacheManager, SessionRegistry
{
    private static final String LOGIN = "loginRecordCache";
    private static final String USERS = "sys-userCache";
    private static final String SESSIONS = "shiro-activeSessionCache";
    private static final String REVOKED = "session-revoked";
    private static final DefaultRedisScript<String> RESTORE_SESSION = new DefaultRedisScript<>(
            "if redis.call('EXISTS',KEYS[2])==1 then return '' end; "
            + "local old=redis.call('GET',KEYS[1]); if old then return old end; "
            + "redis.call('SET',KEYS[1],ARGV[1]); if tonumber(ARGV[2])>0 then "
            + "redis.call('PEXPIRE',KEYS[1],ARGV[2]) end; return ARGV[1]", String.class);
    private static final DefaultRedisScript<Long> UPDATE_SESSION = new DefaultRedisScript<>(
            "local old=redis.call('GET',KEYS[1]); if not old or redis.call('EXISTS',KEYS[2])==1 then return -1 end; "
            + "if string.sub(old,1,32)~=ARGV[1] then return 0 end; redis.call('SET',KEYS[1],ARGV[2]); "
            + "if tonumber(ARGV[3])>0 then redis.call('PEXPIRE',KEYS[1],ARGV[3]) end; return 1", Long.class);
    private static final DefaultRedisScript<Long> REVOKE_SESSION = new DefaultRedisScript<>(
            "redis.call('DEL',KEYS[1]); redis.call('SET',KEYS[2],'1'); "
            + "if tonumber(ARGV[1])>0 then redis.call('PEXPIRE',KEYS[2],ARGV[1]) end; return 1", Long.class);
    private static final Set<String> NAMES = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            "sys-cache", "sys-config", "sys-dict", "sys-authCache", USERS, LOGIN, "shiro-activeSessionCache")));
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DefaultRedisScript<String> PUT = new DefaultRedisScript<>(
            "local old=redis.call('GET',KEYS[1]); redis.call('SET',KEYS[1],ARGV[1]); "
            + "if tonumber(ARGV[2])>0 then redis.call('PEXPIRE',KEYS[1],ARGV[2]) end; return old", String.class);
    private static final DefaultRedisScript<String> REMOVE = new DefaultRedisScript<>(
            "local old=redis.call('GET',KEYS[1]); redis.call('DEL',KEYS[1]); return old", String.class);
    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>(
            "local n=redis.call('INCR',KEYS[1]); redis.call('PEXPIRE',KEYS[1],ARGV[1]); return n", Long.class);
    private static final DefaultRedisScript<List> REGISTER = new DefaultRedisScript<>(
            "local raw=redis.call('GET',KEYS[1]); local q=raw and cjson.decode(raw) or {}; "
            + "local found=false; for _,v in ipairs(q) do if v==ARGV[1] then found=true end end; "
            + "if not found then table.insert(q,1,ARGV[1]) end; local kicked={}; "
            + "while #q>tonumber(ARGV[2]) do local pos=ARGV[3]=='true' and 1 or #q; "
            + "table.insert(kicked,table.remove(q,pos)) end; redis.call('SET',KEYS[1],cjson.encode(q)); "
            + "if tonumber(ARGV[4])>0 then redis.call('PEXPIRE',KEYS[1],ARGV[4]) end; return kicked", List.class);
    private static final DefaultRedisScript<Long> REMOVE_SESSION = new DefaultRedisScript<>(
            "local raw=redis.call('GET',KEYS[1]); if not raw then return 0 end; "
            + "local q=cjson.decode(raw); for i=#q,1,-1 do if q[i]==ARGV[1] then table.remove(q,i) end end; "
            + "if #q==0 then redis.call('DEL',KEYS[1]) else local ttl=redis.call('PTTL',KEYS[1]); "
            + "redis.call('SET',KEYS[1],cjson.encode(q)); if ttl>0 then redis.call('PEXPIRE',KEYS[1],ttl) end end; return 1", Long.class);

    private final StringRedisTemplate redis;
    private final String namespace;
    private final long sessionMillis;
    private final Duration defaultTtl;
    private final Duration authorizationTtl;
    private final Duration loginTtl;
    private final Map<String, Cache<?, ?>> caches = new ConcurrentHashMap<>();

    public RedisShiroCacheManager(StringRedisTemplate redis, String namespace, long sessionMillis,
            Duration defaultTtl, Duration authorizationTtl, Duration loginTtl)
    {
        if (namespace == null || !namespace.matches("[A-Za-z0-9:_-]{1,120}"))
            throw new IllegalArgumentException("Invalid Redis cache namespace");
        for (Duration ttl : List.of(defaultTtl, authorizationTtl, loginTtl))
            if (ttl.toMillis() <= 0) throw new IllegalArgumentException("Redis cache TTL must be positive");
        this.redis = redis;
        this.namespace = namespace + ":";
        this.sessionMillis = sessionMillis;
        this.defaultTtl = defaultTtl;
        this.authorizationTtl = authorizationTtl;
        this.loginTtl = loginTtl;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <K, V> Cache<K, V> getCache(String name)
    {
        if (!NAMES.contains(name)) throw new CacheException("Unknown cache group: " + name);
        return (Cache<K, V>) caches.computeIfAbsent(name, RedisCache::new);
    }

    @Override
    public String[] getCacheNames()
    {
        return NAMES.toArray(String[]::new);
    }

    private String key(String name, Object key)
    {
        if (!(key instanceof String) && !(key instanceof Number))
            throw new CacheException("Cache keys must be stable strings or numbers");
        return namespace + name + ":" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(key.toString().getBytes(StandardCharsets.UTF_8));
    }

    public long incrementLoginAttempts(String loginName)
    {
        return redis.execute(INCREMENT, List.of(key(LOGIN, loginName)), String.valueOf(loginTtl.toMillis()));
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> registerSession(String loginName, String sessionId, int limit, boolean kickoutAfter)
    {
        if (limit < 1) throw new IllegalArgumentException("Session limit must be positive");
        return redis.execute(REGISTER, List.of(key(USERS, loginName)), sessionId,
                String.valueOf(limit), String.valueOf(kickoutAfter), String.valueOf(sessionMillis));
    }

    @Override
    public void removeSession(String loginName, String sessionId)
    {
        // Anonymous sessions have no per-user queue. Do not fabricate a cache key
        // (e.g. "null") or weaken the key validation used by other caches.
        if (loginName == null || loginName.isBlank()) return;
        redis.execute(REMOVE_SESSION, List.of(key(USERS, loginName)), sessionId);
    }

    private List<String> sessionKeys(Object id)
    {
        return List.of(key(SESSIONS, id), key(REVOKED, id));
    }

    private String sessionValue(OnlineSession session, String token)
    {
        return token + ":" + encode(SESSIONS, session);
    }

    private OnlineSession sessionValue(String value)
    {
        if (value == null || value.isEmpty()) return null;
        if (value.length() < 34 || value.charAt(32) != ':')
            throw new CacheException("Incompatible Redis session format; change the cache namespace");
        OnlineSession session = (OnlineSession) decode(SESSIONS, value.substring(33));
        session.setCacheToken(value.substring(0, 32));
        return session;
    }

    /** Called only for a fresh ID or while holding its MySQL row lock during recovery. */
    public OnlineSession restoreSession(OnlineSession session)
    {
        String token = UUID.randomUUID().toString().replace("-", "");
        OnlineSession restored = sessionValue(redis.execute(RESTORE_SESSION, sessionKeys(session.getId()),
                sessionValue(session, token), String.valueOf(session.getTimeout())));
        if (restored == null) throw new UnknownSessionException("Session has been revoked");
        return restored;
    }

    public void createSession(OnlineSession session)
    {
        OnlineSession stored = restoreSession(session);
        session.setCacheToken(stored.getCacheToken());
    }

    /** No missing-key insert and no whole-object replay after a version conflict. */
    public void updateSession(OnlineSession session)
    {
        if (session.getCacheToken() == null) throw new SessionUpdateConflictException();
        String token = UUID.randomUUID().toString().replace("-", "");
        Long result = redis.execute(UPDATE_SESSION, sessionKeys(session.getId()), session.getCacheToken(),
                sessionValue(session, token), String.valueOf(session.getTimeout()));
        if (Long.valueOf(-1).equals(result)) throw new UnknownSessionException("Session no longer exists");
        if (!Long.valueOf(1).equals(result)) throw new SessionUpdateConflictException();
        session.setCacheToken(token);
    }

    /** The marker also fails closed if the subsequent database deletion rolls back. */
    public void revokeSession(OnlineSession session)
    {
        long ttl = session.getTimeout() < 0 || sessionMillis < 0 ? -1 : Math.max(session.getTimeout(), sessionMillis);
        redis.execute(REVOKE_SESSION, sessionKeys(session.getId()), String.valueOf(ttl));
    }

    private String encode(String name, Object value)
    {
        try
        {
            if (LOGIN.equals(name)) return value.toString();
            if (USERS.equals(name)) return JSON.writeValueAsString(value);
            var bytes = new ByteArrayOutputStream();
            try (var stream = new ObjectOutputStream(bytes)) { stream.writeObject(value); }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        }
        catch (IOException e) { throw new CacheException("Cannot serialize Redis cache value", e); }
    }

    private Object decode(String name, String value)
    {
        if (value == null) return null;
        try
        {
            if (LOGIN.equals(name)) return new AtomicInteger(Integer.parseInt(value));
            if (USERS.equals(name)) return new ArrayDeque<>(JSON.readValue(value, new TypeReference<List<String>>() {}));
            byte[] bytes = Base64.getDecoder().decode(value);
            try (var stream = new ObjectInputStream(new ByteArrayInputStream(bytes)))
            {
                stream.setObjectInputFilter(info -> {
                    if (info.depth() > 50 || info.references() > 100000 || info.arrayLength() > 1000000
                            || info.streamBytes() > 5_000_000) return ObjectInputFilter.Status.REJECTED;
                    Class<?> type = info.serialClass();
                    if (type == null) return ObjectInputFilter.Status.UNDECIDED;
                    while (type.isArray()) type = type.getComponentType();
                    String typeName = type.getName();
                    return type.isPrimitive() || typeName.startsWith("java.lang.") || typeName.startsWith("java.util.")
                            || typeName.equals("java.sql.Date") || typeName.equals("java.sql.Time") || typeName.equals("java.sql.Timestamp")
                            || typeName.startsWith("java.time.") || typeName.startsWith("java.math.")
                            || typeName.startsWith("com.gas.") || typeName.startsWith("org.apache.shiro.")
                            ? ObjectInputFilter.Status.ALLOWED : ObjectInputFilter.Status.REJECTED;
                });
                return stream.readObject();
            }
        }
        catch (IOException | ClassNotFoundException | IllegalArgumentException e)
        {
            throw new CacheException("Incompatible Redis cache value; check the cache namespace/version", e);
        }
    }

    private class RedisCache implements Cache<Object, Object>
    {
        private final String name;
        RedisCache(String name) { this.name = name; }

        @Override public Object get(Object key)
        {
            String value = redis.opsForValue().get(key(name, key));
            return SESSIONS.equals(name) ? sessionValue(value) : decode(name, value);
        }

        @Override public Object put(Object key, Object value)
        {
            if (SESSIONS.equals(name)) throw new CacheException("Use the guarded session lifecycle operations");
            if (value == null) return remove(key);
            long ttl = value instanceof Session ? ((Session) value).getTimeout()
                    : LOGIN.equals(name) ? loginTtl.toMillis()
                    : USERS.equals(name) ? sessionMillis
                    : "sys-authCache".equals(name) ? authorizationTtl.toMillis() : defaultTtl.toMillis();
            return decode(name, redis.execute(PUT, List.of(key(name, key)), encode(name, value), String.valueOf(ttl)));
        }

        @Override public Object remove(Object key)
        {
            String value = redis.execute(REMOVE, List.of(key(name, key)));
            return SESSIONS.equals(name) ? sessionValue(value) : decode(name, value);
        }

        @Override public void clear()
        {
            // Only scan/delete this application's exact cache group; never KEYS/FLUSHDB.
            try (var cursor = redis.scan(ScanOptions.scanOptions().match(namespace + name + ":*").count(200).build()))
            {
                while (cursor.hasNext()) redis.delete(cursor.next());
            }
        }

        @Override public int size() { return keys().size(); }

        @Override public Set<Object> keys()
        {
            var keys = new LinkedHashSet<Object>();
            String prefix = namespace + name + ":";
            try (var cursor = redis.scan(ScanOptions.scanOptions().match(prefix + "*").count(200).build()))
            {
                while (cursor.hasNext()) keys.add(new String(Base64.getUrlDecoder()
                        .decode(cursor.next().substring(prefix.length())), StandardCharsets.UTF_8));
            }
            return keys;
        }

        @Override public Collection<Object> values()
        {
            var values = new ArrayList<Object>();
            for (Object key : keys()) { Object value = get(key); if (value != null) values.add(value); }
            return values;
        }
    }
}
