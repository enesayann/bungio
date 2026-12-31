export type BookingChannel = "WHATSAPP" | "INSTAGRAM" | "WEB" | "PHONE" | "AGENCY";
export type ReservationStatus = "HOLD" | "CONFIRMED" | "PAID_IN_FULL" | "EXPIRED" | "CANCELLED";
export type PaymentMethod = "IBAN" | "POS" | "CASH";
export type PaymentStatus = "PENDING" | "UNKNOWN" | "SUCCEEDED" | "FAILED";
export type HousekeepingStatus = "READY" | "NEEDS_CLEANING" | "IN_PROGRESS";
export type ExpenseCategory = "CLEANING" | "UTILITIES" | "MAINTENANCE" | "SUPPLIES" | "OTHER";

export interface UserProfile {
  id: string;
  tenantId: string;
  email: string;
  fullName: string;
  role: "OPERATOR" | "OWNER";
}

export interface TenantProfile {
  id: string;
  name: string;
  slug: string;
  whatsappPhone: string | null;
  ibanInfo: string | null;
  accountHolder: string | null;
  createdAt: string;
}

export interface AuthMeResponse {
  user: UserProfile;
  tenant: TenantProfile;
}

export interface Business {
  id: string;
  name: string;
  whatsappPhone: string | null;
  ibanInfo: string | null;
  accountHolder: string | null;
  createdAt: string;
}

export interface Property {
  id: string;
  businessId: string;
  businessName: string;
  code: string;
  slug: string;
  name: string;
  district: string;
  maxGuests: number;
  nightlyRateTry: number;
  weekendRateTry?: number | null;
  depositRatio: number;
  active: boolean;
  description: string | null;
  coverImageUrl: string | null;
  housekeepingStatus?: HousekeepingStatus;
  icalToken?: string | null;
  createdAt: string;
}

export interface PropertyBlock {
  id: string;
  propertyId: string;
  startDate: string;
  endDate: string;
  reason: string;
  source: "MANUAL" | "ICAL";
  feedId: string | null;
  externalUid: string | null;
  createdAt: string;
}

export interface PriceOverride {
  id: string;
  propertyId: string;
  startDate: string;
  endDate: string;
  nightlyRateTry: number;
  label: string;
  createdAt: string;
}

export interface PriceQuote {
  propertyId: string;
  checkIn: string;
  checkOut: string;
  nights: number;
  totalAmountTry: number;
  usesDynamicPricing: boolean;
}

export interface IcalFeed {
  id: string;
  propertyId: string;
  name: string;
  feedUrl: string;
  lastSyncedAt: string | null;
  lastStatus: "PENDING" | "OK" | "ERROR";
  lastError: string | null;
  importedCount: number;
  skippedConflicts?: number;
  createdAt: string;
}

export interface IcalSyncResult {
  feed: IcalFeed;
  importedCount: number;
  skippedConflicts: number;
}

export interface Expense {
  id: string;
  businessId: string;
  propertyId: string | null;
  propertyName: string | null;
  expenseDate: string;
  category: ExpenseCategory;
  amountTry: number;
  description: string;
  createdAt: string;
}

export interface PropertyFinanceBreakdown {
  propertyId: string;
  propertyName: string;
  confirmedBookings: number;
  occupiedNights: number;
  collectedTry: number;
  expensesTry: number;
}

export interface FinanceSummary {
  month: string;
  businessId: string | null;
  totalCollectedTry: number;
  bankCollectedTry: number;
  cashCollectedTry: number;
  totalExpensesTry: number;
  netCashflowTry: number;
  confirmedBookings: number;
  occupiedNights: number;
  availableNights: number;
  occupancyPercent: number;
  byProperty: PropertyFinanceBreakdown[];
  expenses: Expense[];
}

export interface Reservation {
  id: string;
  propertyId: string;
  publicToken: string;
  guestName: string;
  guestPhone: string;
  channel: BookingChannel;
  agencyCommissionRatio: number;
  checkIn: string;
  checkOut: string;
  status: ReservationStatus;
  totalAmountTry: number;
  paidAmountTry: number;
  remainingAmountTry: number;
  cancelDepositRatio: number;
  notes: string | null;
  holdExpiresAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface PaymentIntentSummary {
  id: string;
  kind: "PAYMENT" | "DEPOSIT" | "REMAINDER" | "REFUND" | "REVERSAL";
  amountTry: number;
  method: PaymentMethod;
  providerTxId: string | null;
  status: PaymentStatus;
  settledAt: string | null;
  failureReason: string | null;
  reversedIntentId?: string | null;
}

export interface PaymentResponse {
  paymentIntentId: string;
  reservationId: string;
  kind: "PAYMENT" | "DEPOSIT" | "REMAINDER" | "REFUND" | "REVERSAL";
  method: PaymentMethod;
  amountTry: number;
  providerTxId: string | null;
  status: PaymentStatus;
  reservationStatus: ReservationStatus;
  settledAt: string | null;
  message: string;
}

export interface ReservationDetail {
  reservation: Reservation;
  payments: PaymentIntentSummary[];
}

export interface CalendarResponse {
  from: string;
  to: string;
  businessId: string | null;
  properties: Property[];
  reservations: Reservation[];
  blocks?: PropertyBlock[];
}

export interface AvailablePropertyOption {
  id: string;
  code: string;
  name: string;
  district: string;
  businessId: string;
  businessName: string;
  maxGuests: number;
  nightlyRateTry: number;
  suggestedTotalTry: number;
}

export interface AvailablePropertiesResponse {
  checkIn: string;
  checkOut: string;
  nights: number;
  properties: AvailablePropertyOption[];
}

export interface MoveTargetOption {
  propertyId: string;
  code: string;
  name: string;
  district: string;
  maxGuests: number;
  lowerCapacity: boolean;
  differentOwner: boolean;
}

export interface MoveOptionsResponse {
  reservationId: string;
  currentPropertyId: string;
  currentPropertyName: string;
  currentMaxGuests: number;
  businessId: string;
  checkIn: string;
  checkOut: string;
  options: MoveTargetOption[];
}

export interface CancelPreviewResponse {
  reservationId: string;
  daysBeforeCheckIn: number;
  paidTry: number;
  suggestedRetainedTry: number;
  suggestedRefundTry: number;
}

export interface CancelReservationResponse {
  reservationId: string;
  reservationStatus: string;
  daysBeforeCheckIn: number;
  refundAmountTry: number;
  retainedFeeTry: number;
  refundIntentId: string | null;
  refundStatus: string;
}

export interface TodayDashboardResponse {
  businessDate: string;
  todayCheckInCount: number;
  todayCheckOutCount: number;
  activeHoldCount: number;
  unknownBankPaymentsCount: number;
  monthNetCollectedTry: number;
  monthBankCollectedTry: number;
  monthCashCollectedTry: number;
  todayCheckIns: Reservation[];
  todayCheckOuts: Reservation[];
  activeHolds: Reservation[];
}

export interface PublicReservationView {
  publicToken: string;
  status: ReservationStatus;
  propertySlug: string;
  propertyName: string;
  district: string;
  guestName: string;
  checkIn: string;
  checkOut: string;
  totalAmountTry: number;
  paidAmountTry: number;
  remainingAmountTry: number;
  holdExpiresAt: string | null;
  businessName: string;
  businessWhatsappPhone: string | null;
  ibanInfo: string | null;
  accountHolder: string | null;
  cancellationPolicy: string;
}
