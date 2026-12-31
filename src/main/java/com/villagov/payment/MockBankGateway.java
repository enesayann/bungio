package com.villagov.payment;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Deterministic fault-injecting Mock Bank / POS Gateway.
 * Simulates SUCCESS, DECLINED, TIMEOUT_WITH_DEBIT, and TIMEOUT_NO_DEBIT
 * and supports status polling via queryStatus(providerTxId) to resolve UNKNOWN intents.
 */
@Component
public class MockBankGateway {

    public enum GatewayOutcome {
        SUCCEEDED,
        DECLINED,
        TIMEOUT
    }

    public enum BankTxState {
        SUCCEEDED,
        FAILED,
        NOT_FOUND
    }

    private record BankRecord(String providerTxId, BigDecimal amountTry, String direction, BankTxState state) {}

    private final Map<String, BankRecord> store = new ConcurrentHashMap<>();

    public GatewayOutcome charge(String providerTxId, BigDecimal amountTry, MockBankMode mode) {
        return execute(providerTxId, amountTry, "CREDIT", mode);
    }

    public GatewayOutcome refund(String providerTxId, BigDecimal amountTry, MockBankMode mode) {
        return execute(providerTxId, amountTry, "DEBIT", mode);
    }

    private GatewayOutcome execute(
            String providerTxId, BigDecimal amountTry, String direction, MockBankMode mode) {
        BankRecord existing = store.get(providerTxId);
        if (existing != null) {
            if (existing.state() == BankTxState.SUCCEEDED) {
                return GatewayOutcome.SUCCEEDED;
            }
            // Allow transient declined bank refunds to succeed on subsequent retry attempts
            // while keeping the original providerTxId intact for reconciliation matching.
            if ("DEBIT".equals(direction) && mode == MockBankMode.SUCCESS) {
                store.put(providerTxId, new BankRecord(providerTxId, amountTry, direction, BankTxState.SUCCEEDED));
                return GatewayOutcome.SUCCEEDED;
            }
            return GatewayOutcome.DECLINED;
        }
        return switch (mode) {
            case SUCCESS -> {
                store.put(providerTxId, new BankRecord(providerTxId, amountTry, direction, BankTxState.SUCCEEDED));
                yield GatewayOutcome.SUCCEEDED;
            }
            case DECLINED -> {
                store.put(providerTxId, new BankRecord(providerTxId, amountTry, direction, BankTxState.FAILED));
                yield GatewayOutcome.DECLINED;
            }
            case TIMEOUT_WITH_DEBIT -> {
                // Bank actually processed the transaction, but response timed out before reaching caller
                store.put(providerTxId, new BankRecord(providerTxId, amountTry, direction, BankTxState.SUCCEEDED));
                yield GatewayOutcome.TIMEOUT;
            }
            case TIMEOUT_NO_DEBIT -> {
                // Request timed out before bank processed it
                store.put(providerTxId, new BankRecord(providerTxId, amountTry, direction, BankTxState.FAILED));
                yield GatewayOutcome.TIMEOUT;
            }
        };
    }

    public BankTxState queryStatus(String providerTxId) {
        BankRecord rec = store.get(providerTxId);
        return rec != null ? rec.state() : BankTxState.NOT_FOUND;
    }

    public void clear() {
        store.clear();
    }
}
