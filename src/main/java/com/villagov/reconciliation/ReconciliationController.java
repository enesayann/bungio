package com.villagov.reconciliation;

import com.villagov.reconciliation.ReconciliationDtos.ReconciliationRunResponse;
import com.villagov.reconciliation.ReconciliationDtos.ReconciliationRunSummary;
import com.villagov.reconciliation.ReconciliationDtos.RunReconciliationRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reconciliation/runs")
public class ReconciliationController {

    private final ReconciliationService reconciliationService;

    public ReconciliationController(ReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @GetMapping
    public List<ReconciliationRunSummary> listRuns(@RequestParam(defaultValue = "50") int limit) {
        return reconciliationService.listRuns(limit);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReconciliationRunResponse> runJson(
            @Valid @RequestBody RunReconciliationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(reconciliationService.runJson(request));
    }

    @PostMapping(consumes = {"text/csv", MediaType.TEXT_PLAIN_VALUE})
    public ResponseEntity<ReconciliationRunResponse> runCsv(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestBody String csvContent) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(reconciliationService.runCsv(businessDate, csvContent));
    }

    @GetMapping("/{runId}")
    public ReconciliationRunResponse getRun(@PathVariable UUID runId) {
        return reconciliationService.getRun(runId);
    }
}
