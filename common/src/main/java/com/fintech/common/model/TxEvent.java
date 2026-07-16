package com.fintech.common.model;

public class TxEvent {
    public String txId;
    public String type; // TRANSFER
    public String fromCurp;
    public String toCurp;
    public long amountCents;
    public long createdAtEpochMs;

    public TxEvent() {}
}
