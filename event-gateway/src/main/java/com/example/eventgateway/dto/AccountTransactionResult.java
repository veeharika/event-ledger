package com.example.eventgateway.dto;

import java.math.BigDecimal;

/** Mirrors the response body returned by Account Service's transaction endpoint. */
public class AccountTransactionResult {
    private String eventId;
    private String accountId;
    private BigDecimal resultingBalance;
    private boolean duplicate;

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }
    public String getAccountId() { return accountId; }
    public void setAccountId(String accountId) { this.accountId = accountId; }
    public BigDecimal getResultingBalance() { return resultingBalance; }
    public void setResultingBalance(BigDecimal resultingBalance) { this.resultingBalance = resultingBalance; }
    public boolean isDuplicate() { return duplicate; }
    public void setDuplicate(boolean duplicate) { this.duplicate = duplicate; }
}
