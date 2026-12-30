package com.villagov.ledger;

import com.villagov.ledger.LedgerDtos.JournalEntryResponse;
import com.villagov.ledger.LedgerDtos.TrialBalanceResponse;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @GetMapping("/trial-balance")
    public TrialBalanceResponse trialBalance() {
        return ledgerService.getTrialBalance();
    }

    @GetMapping("/entries")
    public List<JournalEntryResponse> listEntries(@RequestParam(defaultValue = "50") int limit) {
        return ledgerService.listRecentEntries(limit);
    }
}
