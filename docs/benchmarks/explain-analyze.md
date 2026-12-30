# PostgreSQL 16 `EXPLAIN (ANALYZE, BUFFERS)` Benchmark Report

Measured directly against PostgreSQL 16.16 (`postgres:16-alpine`) via `ExplainAnalyzeBenchmarkTest` (`mvn verify`).

## 1. Transactional Outbox Partial Index (`idx_outbox_pending_due`)

**Dataset:** 5,020 rows (`5,000 SENT` + `20 due PENDING`), `ANALYZE outbox_events`.  
**Index:** `CREATE INDEX idx_outbox_pending_due ON outbox_events (next_attempt_at) WHERE status IN ('PENDING', 'PROCESSING');`

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id FROM outbox_events
 WHERE status = 'PENDING' AND next_attempt_at <= now()
 ORDER BY next_attempt_at ASC
 LIMIT 50;
```

**Observed Plan:**
```text
Limit  (cost=0.14..12.54 rows=20 width=24) (actual time=0.012..0.016 rows=20 loops=1)
  Buffers: shared hit=2
  ->  Index Scan using idx_outbox_pending_due on outbox_events  (cost=0.14..12.54 rows=20 width=24) (actual time=0.011..0.014 rows=20 loops=1)
        Index Cond: (next_attempt_at <= now())
        Filter: ((status)::text = 'PENDING'::text)
        Buffers: shared hit=2
Planning:
  Buffers: shared hit=94
Planning Time: 0.580 ms
Execution Time: 0.033 ms
```

**Takeaway:** Scanning 20 due events out of 5,020 total rows touches only **2 shared buffer pages** in **0.033 ms** because historical `SENT` rows are excluded from the partial index.

---

## 2. Reservation GiST Date-Range Overlap Index (`idx_reservations_property_active_period`)

**Dataset:** 10,200 active `CONFIRMED` reservations across 51 properties (`ANALYZE reservations`).  
**Index:** `CREATE INDEX idx_reservations_property_active_period ON reservations USING gist (property_id, stay_period) WHERE status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL');`

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id FROM reservations
 WHERE property_id = :pid
   AND status IN ('HOLD', 'CONFIRMED', 'PAID_IN_FULL')
   AND stay_period && daterange('2030-06-01'::date, '2030-06-10'::date, '[)');
```

**Observed Plan:**
```text
Bitmap Heap Scan on reservations  (cost=4.32..18.73 rows=4 width=16) (actual time=0.075..0.075 rows=4 loops=1)
  Recheck Cond: ((property_id = '<uuid>') AND (stay_period && '[2030-06-01,2030-06-10)'::daterange) AND ((status)::text = ANY ('{HOLD,CONFIRMED,PAID_IN_FULL}'::text[])))
  Heap Blocks: exact=1
  Buffers: shared hit=3
  ->  Bitmap Index Scan on idx_reservations_property_active_period  (cost=0.00..4.32 rows=4 width=0) (actual time=0.070..0.070 rows=4 loops=1)
        Index Cond: ((property_id = '<uuid>') AND (stay_period && '[2030-06-01,2030-06-10)'::daterange))
        Buffers: shared hit=2
Planning:
  Buffers: shared hit=43 read=1
Planning Time: 0.613 ms
Execution Time: 0.098 ms
```

**Takeaway:** Range overlap lookup over 10,200 active reservations touches only **3 shared buffer pages** (1 heap block) in **0.098 ms**.

---

## 3. End-of-Day Reconciliation Throughput

**Test:** `OutboxAndReconciliationIntegrationTest#reconciliation_tenThousandRecords_detectsAllInjectedMismatchesQuickly`  
**Result:** 10,000 bank-settled ledger records reconciled against 10,001 bank statement rows with 5 injected anomalies (`MISSING_IN_BANK`, `MISSING_IN_LEDGER`, `AMOUNT_MISMATCH`, `DIRECTION_MISMATCH`, `DUPLICATE_BANK_TX`):
- **Matched:** `9,997`
- **Detected Mismatches:** `5 / 5` (100%)
- **Measured Duration:** `49 ms`
