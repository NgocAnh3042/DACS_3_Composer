package com.example.backend.user;

import java.time.LocalDateTime;

public class UserAccount {
    private Long id;
    private String firebaseUid;
    private String role;
    private String status;
    private LocalDateTime deletedAt;

    protected UserAccount() { }

    public UserAccount(Long id, String firebaseUid, String role, String status, LocalDateTime deletedAt) {
        this.id = id;
        this.firebaseUid = firebaseUid;
        this.role = role;
        this.status = status;
        this.deletedAt = deletedAt;
    }

    public Long getId() { return id; }
    public String getFirebaseUid() { return firebaseUid; }
    public String getRole() { return role; }
    public String getStatus() { return status; }
    public LocalDateTime getDeletedAt() { return deletedAt; }
}
