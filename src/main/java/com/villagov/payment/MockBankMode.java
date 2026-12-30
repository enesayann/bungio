package com.villagov.payment;

import com.villagov.common.ApiException;
import org.springframework.http.HttpStatus;

public enum MockBankMode {
    SUCCESS,
    DECLINED,
    TIMEOUT_WITH_DEBIT,
    TIMEOUT_NO_DEBIT;

    public static MockBankMode fromHeader(String header) {
        if (header == null || header.isBlank()) {
            return SUCCESS;
        }
        try {
            return MockBankMode.valueOf(header.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_MOCK_BANK_MODE",
                    "Invalid X-Mock-Bank-Mode '" + header + "'. Allowed: SUCCESS, DECLINED, TIMEOUT_WITH_DEBIT, TIMEOUT_NO_DEBIT.");
        }
    }
}
