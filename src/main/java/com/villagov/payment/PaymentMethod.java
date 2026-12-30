package com.villagov.payment;

public enum PaymentMethod {
    IBAN,
    POS,
    CASH;

    public boolean isBankChannel() {
        return this == IBAN || this == POS;
    }
}
