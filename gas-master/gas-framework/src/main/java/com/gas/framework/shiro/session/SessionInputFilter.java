package com.gas.framework.shiro.session;

import java.io.ObjectInputFilter;
import java.util.Set;

/** Serialized descriptors used by the JDK 17 collections, Shiro principals and application session attributes. */
public final class SessionInputFilter {
    public static final int MAX_BYTES = 5_000_000;
    private SessionInputFilter() {}

    private static final Set<String> VALUES = Set.of(
            "java.lang.Object", "java.lang.String", "java.lang.Boolean", "java.lang.Enum", "java.lang.Number",
            "java.lang.Integer", "java.lang.Long", "java.util.Date", "java.sql.Timestamp", "java.sql.Date",
            "java.util.ArrayList", "java.util.Arrays$ArrayList", "java.util.LinkedList",
            "java.util.HashMap", "java.util.LinkedHashMap", "java.util.Map$Entry", "java.util.HashSet",
            "java.util.LinkedHashSet", "java.util.CollSer", "java.util.ImmutableCollections$Set12",
            "java.util.ImmutableCollections$SetN", "java.util.ImmutableCollections$List12", "java.util.ImmutableCollections$ListN",
            "java.util.ImmutableCollections$Map1", "java.util.ImmutableCollections$MapN",
            "java.util.Collections$EmptyList", "java.util.Collections$EmptySet", "java.util.Collections$EmptyMap",
            "java.util.Collections$SingletonList", "java.util.Collections$SingletonSet", "java.util.Collections$SingletonMap",
            "java.util.Collections$UnmodifiableCollection", "java.util.Collections$UnmodifiableSet",
            "java.util.Collections$UnmodifiableMap", "java.util.Collections$UnmodifiableList",
            "java.util.Collections$UnmodifiableRandomAccessList", "com.gas.common.core.domain.BaseEntity");

    private static final Set<String> SESSION = Set.of(
            "com.gas.common.core.session.OnlineSession", "com.gas.common.enums.OnlineStatus",
            "com.gas.common.core.domain.entity.SysUser", "com.gas.common.core.domain.entity.SysRole",
            "com.gas.common.core.domain.entity.SysDept", "com.gas.web.controller.gas.RefundAdminSessionGuard$Binding",
            "org.apache.shiro.session.mgt.SimpleSession", "org.apache.shiro.subject.ImmutablePrincipalCollection",
            "org.apache.shiro.web.util.SavedRequest",
            // SimpleSession writes a ConcurrentHashMap including its JDK 17 compatibility segment array.
            "java.util.concurrent.ConcurrentHashMap", "java.util.concurrent.ConcurrentHashMap$Segment",
            "java.util.concurrent.locks.ReentrantLock", "java.util.concurrent.locks.ReentrantLock$NonfairSync",
            "java.util.concurrent.locks.ReentrantLock$Sync", "java.util.concurrent.locks.AbstractQueuedSynchronizer",
            "java.util.concurrent.locks.AbstractOwnableSynchronizer");

    public static ObjectInputFilter.Status check(ObjectInputFilter.FilterInfo info) {
        return check(info, SESSION);
    }

    private static final Set<String> AUTHORIZATION = Set.of("org.apache.shiro.authz.SimpleAuthorizationInfo");
    private static final Set<String> DICTIONARY = Set.of("com.gas.common.core.domain.entity.SysDictData");

    public static ObjectInputFilter forCache(String name) {
        Set<String> types = switch (name) {
            case "shiro-activeSessionCache" -> SESSION;
            case "sys-authCache" -> AUTHORIZATION;
            case "sys-dict" -> DICTIONARY;
            default -> Set.of();
        };
        return info -> check(info, types);
    }

    private static ObjectInputFilter.Status check(ObjectInputFilter.FilterInfo info, Set<String> types) {
        if (info.depth() > 50 || info.references() > 100_000 || info.arrayLength() > 1_000_000
                || info.streamBytes() > MAX_BYTES) return ObjectInputFilter.Status.REJECTED;
        Class<?> type = info.serialClass();
        if (type == null) return ObjectInputFilter.Status.UNDECIDED;
        while (type.isArray()) type = type.getComponentType();
        return type.isPrimitive() || VALUES.contains(type.getName()) || types.contains(type.getName())
                ? ObjectInputFilter.Status.ALLOWED : ObjectInputFilter.Status.REJECTED;
    }
}
