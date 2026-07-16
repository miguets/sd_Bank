package com.fintech.common.model;

public class TxResult {
    public String txId;
    public String status; // CONFIRMED / REJECTED / PENDING
    public String reason;

    public String fromCurp;
    public String toCurp;
    public long amountCents;
    public long processedAtEpochMs;

    public TxResult() {}
}
