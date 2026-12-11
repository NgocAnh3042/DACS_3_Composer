package com.example.backend.user;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Triển khai UserAccountRepository bằng JdbcTemplate kèm cache trong bộ nhớ (TTL 30 giây, tối đa 1000 mục).
 */
@Repository
public class JdbcUserAccountRepository implements UserAccountRepository {
    private static final long CACHE_TTL_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final int MAX_CACHE_ENTRIES = 1000;

    private static final String FIND_BY_FIREBASE_UID_SQL = """
            SELECT id, firebase_uid, role, status, deleted_at
            FROM users
            WHERE firebase_uid = ?
            LIMIT 1
            """;

    private final JdbcTemplate jdbc;
    private final ConcurrentHashMap<String, CachedAccount> cache = new ConcurrentHashMap<>();

    public JdbcUserAccountRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<UserAccount> findByFirebaseUid(String firebaseUid) {
        if (firebaseUid == null || firebaseUid.isBlank()) {
            return Optional.empty();
        }
        long now = System.nanoTime();
        CachedAccount cached = cache.get(firebaseUid);
        if (cached != null) {
            if (now < cached.expiresAtNanos()) {
                return Optional.of(cached.account());
            }
            cache.remove(firebaseUid, cached);
        }

        List<UserAccount> rows = jdbc.query(FIND_BY_FIREBASE_UID_SQL, (rs, rowNum) -> {
            Timestamp deletedTs = rs.getTimestamp("deleted_at");
            LocalDateTime deletedAt = deletedTs == null ? null : deletedTs.toLocalDateTime();
            return new UserAccount(
                    rs.getLong("id"),
                    rs.getString("firebase_uid"),
                    rs.getString("role"),
                    rs.getString("status"),
                    deletedAt);
        }, firebaseUid);

        Optional<UserAccount> result = rows.stream().findFirst();
        result.ifPresent(account -> putInCache(firebaseUid, account, now));
        return result;
    }

    @Override
    public UserAccount save(UserAccount account) {
        Timestamp deletedAt = account.getDeletedAt() == null
                ? null
                : Timestamp.valueOf(account.getDeletedAt());
        if (account.getId() != null && existsById(account.getId())) {
            jdbc.update("""
                    UPDATE users
                    SET firebase_uid = ?, role = ?, status = ?, deleted_at = ?
                    WHERE id = ?
                    """,
                    account.getFirebaseUid(),
                    account.getRole(),
                    account.getStatus(),
                    deletedAt,
                    account.getId());
        } else {
            jdbc.update("""
                    INSERT INTO users (id, firebase_uid, role, status, deleted_at)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    account.getId(),
                    account.getFirebaseUid(),
                    account.getRole(),
                    account.getStatus(),
                    deletedAt);
        }
        evictByFirebaseUid(account.getFirebaseUid());
        return account;
    }

    @Override
    public boolean existsById(Long id) {
        if (id == null) {
            return false;
        }
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Integer.class, id);
        return count != null && count > 0;
    }

    @Override
    public void deleteAll() {
        jdbc.update("DELETE FROM users");
        evictAll();
    }

    @Override
    public void evictByFirebaseUid(String firebaseUid) {
        if (firebaseUid != null) {
            cache.remove(firebaseUid);
        }
    }

    @Override
    public void evictAll() {
        cache.clear();
    }

    private void putInCache(String firebaseUid, UserAccount account, long nowNanos) {
        if (cache.size() >= MAX_CACHE_ENTRIES) {
            cache.entrySet().removeIf(entry -> nowNanos >= entry.getValue().expiresAtNanos());
            if (cache.size() >= MAX_CACHE_ENTRIES) {
                String oldestKey = null;
                long earliestExpiry = Long.MAX_VALUE;
                for (Map.Entry<String, CachedAccount> entry : cache.entrySet()) {
                    long expiry = entry.getValue().expiresAtNanos();
                    if (expiry < earliestExpiry) {
                        earliestExpiry = expiry;
                        oldestKey = entry.getKey();
                    }
                }
                if (oldestKey != null) {
                    cache.remove(oldestKey);
                }
            }
        }
        cache.put(firebaseUid, new CachedAccount(account, nowNanos + CACHE_TTL_NANOS));
    }

    private record CachedAccount(UserAccount account, long expiresAtNanos) { }
}
