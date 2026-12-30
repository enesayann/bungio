const KEY_PREFIX = "villagov_expected_deposit_";

/**
 * Remembers the operator-entered expected deposit amount for a newly created HOLD
 * inside the current browser session so the DepositPaymentDrawer pre-fills it immediately
 * without requiring a separate backend column.
 */
export function saveExpectedDeposit(reservationId: string, amountTry: number): void {
  if (typeof window === "undefined" || !Number.isFinite(amountTry) || amountTry <= 0) return;
  try {
    window.sessionStorage.setItem(`${KEY_PREFIX}${reservationId}`, amountTry.toFixed(2));
  } catch {
    // Ignore storage quota errors
  }
}

export function readExpectedDeposit(reservationId: string): number | null {
  if (typeof window === "undefined") return null;
  try {
    const raw = window.sessionStorage.getItem(`${KEY_PREFIX}${reservationId}`);
    if (!raw) return null;
    const parsed = Number(raw);
    return Number.isFinite(parsed) && parsed > 0 ? parsed : null;
  } catch {
    return null;
  }
}

export function clearExpectedDeposit(reservationId: string): void {
  if (typeof window === "undefined") return;
  try {
    window.sessionStorage.removeItem(`${KEY_PREFIX}${reservationId}`);
  } catch {
    // Ignore
  }
}
