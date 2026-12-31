package com.villagov;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.villagov.block.BlockRepository.DateRange;
import com.villagov.ical.IcalSyncService;
import com.villagov.ledger.LedgerAccountCode;
import com.villagov.ledger.LedgerDtos.PostingLine;
import com.villagov.ledger.LedgerService;
import com.villagov.outbox.OutboxService.ClaimedEvent;
import com.villagov.outbox.WebhookSimulatorClient;
import com.villagov.payment.MockBankGateway;
import com.villagov.payment.MockBankGateway.BankTxState;
import com.villagov.payment.MockBankGateway.GatewayOutcome;
import com.villagov.payment.MockBankMode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DomainLogicUnitTest {

    @Test
    void mockBankGateway_modelsTimeoutWithAndWithoutDebitDeterministically() {
        MockBankGateway gw = new MockBankGateway();

        assertThat(gw.charge("tx-1", new BigDecimal("3000.00"), MockBankMode.TIMEOUT_WITH_DEBIT))
                .isEqualTo(GatewayOutcome.TIMEOUT);
        assertThat(gw.queryStatus("tx-1")).isEqualTo(BankTxState.SUCCEEDED);

        assertThat(gw.charge("tx-2", new BigDecimal("3000.00"), MockBankMode.TIMEOUT_NO_DEBIT))
                .isEqualTo(GatewayOutcome.TIMEOUT);
        assertThat(gw.queryStatus("tx-2")).isEqualTo(BankTxState.FAILED);

        assertThat(gw.charge("tx-3", new BigDecimal("3000.00"), MockBankMode.DECLINED))
                .isEqualTo(GatewayOutcome.DECLINED);
        assertThat(gw.queryStatus("tx-3")).isEqualTo(BankTxState.FAILED);
    }

    @Test
    void webhookSimulator_computesDeterministicHmacSha256Signatures() {
        WebhookSimulatorClient client = new WebhookSimulatorClient("test-secret");
        UUID id = UUID.randomUUID();
        ClaimedEvent event = new ClaimedEvent(id, "RESERVATION", UUID.randomUUID(), "RESERVATION_CONFIRMED", "{\"ok\":true}", 0);

        client.deliver(event);

        assertThat(client.getDelivered()).hasSize(1);
        String expectedSig = client.sign(id + ".{\"ok\":true}");
        assertThat(client.getDelivered().get(0).signature()).isEqualTo(expectedSig).hasSize(64);
    }

    @Test
    void ledgerService_rejectsUnbalancedPostingsBeforeTouchingDatabase() {
        LedgerService ledger = new LedgerService(null, Clock.systemUTC());
        assertThatThrownBy(() -> ledger.postEntry(
                "TEST",
                UUID.randomUUID(),
                "Unbalanced",
                List.of(
                        PostingLine.debit(LedgerAccountCode.BANK_CLEARING, new BigDecimal("100.00")),
                        PostingLine.credit(LedgerAccountCode.DEPOSIT_LIABILITY, new BigDecimal("99.00")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unbalanced");
    }

    @Test
    void icalSync_clampsFarFutureEndDateToTwoYearsAndSplitsCleanly() {
        LocalDate today = LocalDate.of(2026, 12, 31);
        LocalDate maxEnd = today.plusYears(2);
        LocalDate clamped = IcalSyncService.clampImportEnd(LocalDate.of(9999, 12, 31), maxEnd);
        assertThat(clamped).isEqualTo(maxEnd);

        List<DateRange> free = IcalSyncService.subtractOccupiedRanges(
                today,
                clamped,
                List.of(new DateRange(today.plusDays(10), today.plusDays(12))));
        assertThat(free).containsExactly(
                new DateRange(today, today.plusDays(10)),
                new DateRange(today.plusDays(12), maxEnd));
    }
}
