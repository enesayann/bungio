package com.villagov.reconciliation;

public enum MismatchType {
    MISSING_IN_LEDGER,
    MISSING_IN_BANK,
    AMOUNT_MISMATCH,
    DIRECTION_MISMATCH,
    DUPLICATE_BANK_TX
}
