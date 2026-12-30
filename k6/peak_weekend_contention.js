import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

/**
 * Peak Weekend Contention Test:
 * 100 virtual users hammer the exact same Sapanca bungalow for the exact same weekend.
 * Invariant: createdCount MUST equal 1; all other valid attempts MUST return 409 DATE_RANGE_UNAVAILABLE.
 */
const createdHolds = new Counter('villagov_holds_created');
const conflicts = new Counter('villagov_holds_conflict');

http.setResponseCallback(http.expectedStatuses(201, 409));

export const options = {
  scenarios: {
    peak_weekend_rush: {
      executor: 'per-vu-iterations',
      vus: 100,
      iterations: 1,
      maxDuration: '30s',
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<500'],
    http_req_failed: ['rate==0'],
    villagov_holds_created: ['count==1'],
    villagov_holds_conflict: ['count==99'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export function setup() {
  const stamp = Date.now().toString();
  const reg = http.post(
    `${BASE_URL}/api/v1/auth/register`,
    JSON.stringify({
      businessName: `k6 Peak Rush ${stamp}`,
      fullName: 'k6 Operator',
      email: `k6-rush-${stamp}@villagov.local`,
      password: 'K6LoadTestPassword1!',
    }),
    { headers: { 'Content-Type': 'application/json', 'X-Client-Id': 'k6-setup-auth' } }
  );
  check(reg, { 'setup operator registered': (r) => r.status === 201 });
  const token = reg.json('accessToken');

  const code = `SAP-${stamp.slice(-6)}`;
  const res = http.post(
    `${BASE_URL}/api/v1/properties`,
    JSON.stringify({
      code,
      name: 'Sapanca Gol Manzarali Bungalov',
      district: 'Sapanca',
      maxGuests: 4,
      nightlyRateTry: 8500.0,
      depositRatio: 0.3,
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
        'X-Client-Id': 'k6-setup',
      },
    }
  );
  check(res, { 'setup property created': (r) => r.status === 201 });
  return { propertyId: res.json('id'), token };
}

export default function (data) {
  const key = `k6-rush-${__VU}-${Date.now()}`;
  const res = http.post(
    `${BASE_URL}/api/v1/reservations/holds`,
    JSON.stringify({
      propertyId: data.propertyId,
      guestName: `Misafir ${__VU}`,
      guestPhone: `+90555000${String(__VU).padStart(4, '0')}`,
      channel: 'WHATSAPP',
      checkIn: '2027-07-10',
      checkOut: '2027-07-12',
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${data.token}`,
        'Idempotency-Key': key,
        'X-Client-Id': `vu-${__VU}`,
      },
    }
  );
  if (res.status === 201) {
    createdHolds.add(1);
  } else if (res.status === 409) {
    conflicts.add(1);
  }
  check(res, {
    'status is 201 or 409': (r) => r.status === 201 || r.status === 409,
  });
}
