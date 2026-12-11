package com.example.backend.user;

import java.util.Optional;

public interface UserAccountRepository {
    Optional<UserAccount> findByFirebaseUid(String firebaseUid);

    UserAccount save(UserAccount account);

    boolean existsById(Long id);

    void deleteAll();

    default void evictByFirebaseUid(String firebaseUid) { }

    default void evictAll() { }
}
