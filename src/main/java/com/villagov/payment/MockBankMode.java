package com.villagov.payment;

public enum MockBankMode {
    SUCCESS,
    DECLINED,
    TIMEOUT_WITH_DEBIT,
    TIMEOUT_NO_DEBIT;

    public static MockBankMode fromHeader(String header) {
        if (header == null || header.isBlank()) {
            return SUCCESS;
        }
        return MockBankMode.valueOf(header.trim().toUpperCase());
    }
}
