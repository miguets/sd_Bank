package com.fintech.common.model;

public class UserRecord {
    public String curp;
    public String passwordHashB64;
    public String saltB64;
    public String role; // USER or ADMIN
    public long createdAtEpochMs;

    public UserRecord() {}
}
