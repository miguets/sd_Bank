package com.fintech.common.http;

public class AuthContext {
    public String curp;
    public String role;

    public AuthContext() {}
    public AuthContext(String curp, String role){
        this.curp = curp;
        this.role = role;
    }
}
