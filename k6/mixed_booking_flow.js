import http from 'k6/http';
import { check } from 'k6';

/**
 * Mixed Multi-Property Booking & Deposit Flow Load Test:
 * Creates non-overlapping holds across 10 bungalows, settles deposits, and verifies trial balance.
 */
export const options = {
  scenarios: {
    mixed_bookings: {
      executor: 'ramping-vus',
      startVUs: 5,
      stages: [
        { duration: '10s', target: 20 },
        { duration: '20s', target: 20 },
        { duration: '5s', target: 0 },
      ],
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<400'],
    http_req_failed: ['rate<0.01'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export function setup() {
  const stamp = Date.now().toString();
  const reg = http.post(
    `${BASE_URL}/api/v1/auth/register`,
    JSON.stringify({
      businessName: `k6 Mixed Flow ${stamp}`,
      fullName: 'k6 Mixed Operator',
      email: `k6-mix-${stamp}@villagov.local`,
      password: 'K6LoadTestPassword1!',
    }),
    { headers: { 'Content-Type': 'application/json', 'X-Client-Id': 'k6-mix-auth' } }
  );
  check(reg, { 'setup operator registered': (r) => r.status === 201 });
  const token = reg.json('accessToken');

  const properties = [];
  for (let i = 0; i < 10; i++) {
    const code = `MIX-${stamp.slice(-5)}-${i}`;
    const res = http.post(
      `${BASE_URL}/api/v1/properties`,
      JSON.stringify({
        code,
        name: `Sapanca Villa ${i + 1}`,
        district: 'Kirkpinar',
        maxGuests: 6,
        nightlyRateTry: 10000.0,
        depositRatio: 0.3,
      }),
      {
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
          'X-Client-Id': 'k6-mix-setup',
        },
      }
    );
    if (res.status === 201) {
      properties.push(res.json('id'));
    }
  }
  return { properties, token };
}

function addDays(baseIso, offset) {
  const d = new Date(baseIso + 'T00:00:00Z');
  d.setUTCDate(d.getUTCDate() + offset);
  return d.toISOString().slice(0, 10);
}

export default function (data) {
  const propIdx = (__VU - 1) % data.properties.length;
  const propId = data.properties[propIdx];
  const vuLaneOnProperty = Math.floor((__VU - 1) / data.properties.length);
  const dayOffset = vuLaneOnProperty * 5000 + __ITER * 3;
  const checkIn = addDays('2027-01-01', dayOffset);
  const checkOut = addDays('2027-01-01', dayOffset + 2);

  const holdRes = http.post(
    `${BASE_URL}/api/v1/reservations/holds`,
    JSON.stringify({
      propertyId: propId,
      guestName: `Musteri ${__VU}-${__ITER}`,
      guestPhone: '+905551112233',
      channel: 'WEB',
      checkIn,
      checkOut,
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${data.token}`,
        'Idempotency-Key': `mix-hold-${__VU}-${__ITER}-${Date.now()}`,
        'X-Client-Id': `mix-vu-${__VU}-${__ITER}`,
      },
    }
  );

  check(holdRes, { 'hold created': (r) => r.status === 201 });
  if (holdRes.status !== 201) {
    return;
  }

  const resId = holdRes.json('id');
  const payRes = http.post(
    `${BASE_URL}/api/v1/reservations/${resId}/payments`,
    JSON.stringify({ kind: 'DEPOSIT', method: 'IBAN' }),
    {
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${data.token}`,
        'Idempotency-Key': `mix-pay-${__VU}-${__ITER}-${Date.now()}`,
        'X-Client-Id': `mix-vu-${__VU}-${__ITER}`,
      },
    }
  );
  check(payRes, { 'deposit settled': (r) => r.status === 200 });
}

export function teardown(data) {
  const tb = http.get(`${BASE_URL}/api/v1/ledger/trial-balance`, {
    headers: { Authorization: `Bearer ${data.token}` },
  });
  check(tb, { 'trial balance globally balanced': (r) => r.status === 200 && r.json('balanced') === true });
}
