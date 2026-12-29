// The API's load (ADR 0065): the mix of calls the apps, the command line and the console make, at a steady rate and then a
// peak, each person at most a few calls a minute, as the limits allow. k6 runs it, from a pinned image, with nothing else
// downloaded (scripts/load/run.sh). The budgets are the thresholds below; a run that misses one fails.
import { check } from 'k6';
import { SharedArray } from 'k6/data';
import exec from 'k6/execution';
import http from 'k6/http';
import { Counter } from 'k6/metrics';

const api = __ENV.API_URL;
// One copy for every virtual user (tokens.py).
const tokens = new SharedArray('tokens', () => JSON.parse(open('/fleet/tokens.json')));
const steady = Number(__ENV.STEADY_RPS);
const peak = Number(__ENV.PEAK_RPS);
const steadyFor = __ENV.STEADY_FOR || '5m';
const peakFor = __ENV.PEAK_FOR || '5m';
const warmFor = Number(__ENV.WARM_FOR || 90);
const limited = new Counter('deliberate_429s');
const failed = new Counter('failures');

const seconds = (text) => Number(text.slice(0, -1)) * (text.endsWith('m') ? 60 : 1);
const rate = (perSecond, duration, startTime) => ({
  executor: 'constant-arrival-rate',
  exec: 'mixed',
  rate: perSecond,
  timeUnit: '1s',
  duration,
  startTime,
  // Each virtual user waits for its answer, so this many answers may be outstanding; past it k6 drops calls and says so.
  preAllocatedVUs: Math.min(500, Math.ceil(perSecond / 2)),
  maxVUs: Math.min(1500, perSecond * 3),
});

// k6 keeps a figure apart only for what a threshold names: each route's own times at the peak, for the report. Never missed.
const routes = [
  '/v1/me', '/v1/availability', '/v1/templates', '/v1/sessions', '/v1/wallet', '/v1/notifications', '/v1/sessions?active',
  '/v1/sessions/{id}', '/v1/wallet/transactions', '/v1/hosts', '/v1/earnings', '/v1/public/availability', '/v1/session-quotes',
  '/v1/uploads', '/v1/uploads/{id}/part-urls', '/v1/uploads/{id} (delete)', '/v1/sessions (book)', '/v1/sessions/{id}/stop',
  '/admin/v1/users', '/admin/v1/hosts', '/admin/v1/sessions', '/admin/v1/payments',
];
const tag = (route) => route.replace(/[{}]/g, ':');
const eachRoute = Object.fromEntries(routes.map((route) => [`http_req_duration{name:${tag(route)},scenario:peak}`, ['max>=0']]));
// And what the failures were; 0 is no answer at all.
const eachFailure = Object.fromEntries(
  [0, 400, 401, 403, 404, 422, 500, 502, 503, 504].map((status) => [`failures{status:${status}}`, ['count>=0']]),
);

export const options = {
  discardResponseBodies: true,
  insecureSkipTLSVerify: true,
  scenarios: {
    // A server just started is still compiling its code, which no budget is for: up to the steady rate over this long.
    warm: {
      executor: 'ramping-arrival-rate',
      exec: 'mixed',
      startRate: 5,
      timeUnit: '1s',
      stages: [{ target: steady, duration: `${warmFor}s` }],
      preAllocatedVUs: 100,
      maxVUs: Math.min(1500, steady * 3),
    },
    steady: rate(steady, steadyFor, `${warmFor}s`),
    peak: rate(peak, peakFor, `${warmFor + seconds(steadyFor)}s`),
  },
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    'http_req_duration{kind:read,scenario:steady}': ['p(95)<150'],
    'http_req_duration{kind:write,scenario:steady}': ['p(95)<300'],
    'http_req_duration{kind:booking,scenario:steady}': ['p(95)<500'],
    'http_req_duration{kind:admin,scenario:steady}': ['p(95)<150'],
    'http_req_duration{kind:read,scenario:peak}': ['p(95)<150'],
    'http_req_duration{kind:write,scenario:peak}': ['p(95)<300'],
    'http_req_duration{kind:booking,scenario:peak}': ['p(95)<500'],
    'http_req_duration{kind:admin,scenario:peak}': ['p(95)<150'],
    failures: ['count==0'],
    'dropped_iterations{scenario:steady}': ['count==0'],
    'dropped_iterations{scenario:peak}': ['count==0'],
    ...eachRoute,
    ...eachFailure,
  },
};

// A browser of each person's own, as people have: the server knows one by its User-Agent, and with the same one for
// everyone its look for shared devices matches the whole table, and reads it whole.
function browser(token) {
  let n = 0;
  for (let i = token.length - 24; i < token.length; i++) n = (n * 31 + token.charCodeAt(i)) >>> 0;
  return `idleo-load/${n}`;
}

function call(method, path, name, kind, token, body, extra) {
  const params = {
    tags: { name: tag(name), kind },
    headers: {
      ...(token ? { Authorization: `Bearer ${token}`, 'User-Agent': browser(token) } : {}),
      'Content-Type': 'application/json',
      ...(extra || {}),
    },
    responseType: 'text',
  };
  const answer = http.request(method, `${api}${path}`, body ? JSON.stringify(body) : null, params);
  // A 429 is the limits doing their work, and a 409 an answer (too many sessions at once, one that has just ended). Anything
  // else that isn't a success is a failure, a 404 too: a refused call is fast, and would flatter the times.
  if (answer.status === 429) limited.add(1, { name });
  else if (!check(answer, { answered: (r) => (r.status >= 200 && r.status < 300) || r.status === 409 })) {
    failed.add(1, { name, status: String(answer.status) });
  }
  return answer;
}

const read = (path, name, token) => call('GET', path, name, 'read', token);
const key = () => `"${exec.vu.idInTest}-${exec.scenario.iterationInTest}-${exec.scenario.name}"`;
const booking = { templateId: 'long-run', maxPricePaisePerMin: 60, maxSpendPaise: 2000 };
// The sessions this virtual user has booked, each with who booked it: followed for a while, then stopped.
const booked = [];

export function mixed() {
  // Each call is someone else's, so no one person reaches their limit at the target rates.
  const token = tokens[exec.scenario.iterationInTest % tokens.length];
  const dice = Math.random() * 100;
  if (dice < 18) read('/v1/me', '/v1/me', token);
  else if (dice < 26) read('/v1/availability', '/v1/availability', token);
  else if (dice < 32) read('/v1/templates', '/v1/templates', token);
  else if (dice < 42) read('/v1/sessions?limit=20', '/v1/sessions', token);
  else if (dice < 50) read('/v1/wallet', '/v1/wallet', token);
  else if (dice < 62) read('/v1/notifications?limit=20', '/v1/notifications', token);
  else if (dice < 80) follow(token);
  else if (dice < 83) read('/v1/wallet/transactions?limit=20', '/v1/wallet/transactions', token);
  else if (dice < 86) read('/v1/hosts', '/v1/hosts', token);
  else if (dice < 88) read('/v1/earnings', '/v1/earnings', token);
  else if (dice < 90) read('/v1/public/availability', '/v1/public/availability', null);
  else if (dice < 93) call('POST', '/v1/session-quotes', '/v1/session-quotes', 'write', token, booking);
  else if (dice < 95) upload(token);
  else if (dice < 98) book(token);
  else admin(tokens[0]);
}

function follow(token) {
  const session = booked[booked.length - 1];
  if (session) read(`/v1/sessions/${session.id}`, '/v1/sessions/{id}', session.token);
  else read('/v1/sessions?active=true&limit=20', '/v1/sessions?active', token);
}

function book(token) {
  const answer = call('POST', '/v1/sessions', '/v1/sessions (book)', 'booking', token, booking, { 'Idempotency-Key': key() });
  if (answer.status === 201) booked.push({ id: answer.json('id'), token });
  // Each virtual user keeps a few going: the oldest is stopped, so sessions begin and end at the same rate.
  if (booked.length > Number(__ENV.KEEP || 3)) {
    const oldest = booked.shift();
    call('POST', `/v1/sessions/${oldest.id}/stop`, '/v1/sessions/{id}/stop', 'write', oldest.token, { checkpointFirst: false });
  }
}

function upload(token) {
  const files = [{ path: 'data.jsonl', sizeBytes: 1048576 }];
  const opened = call('POST', '/v1/uploads', '/v1/uploads', 'write', token, { name: 'load', files }, { 'Idempotency-Key': key() });
  if (opened.status !== 201) return;
  const id = opened.json('upload.id');
  call('POST', `/v1/uploads/${id}/part-urls`, '/v1/uploads/{id}/part-urls', 'write', token, {
    path: 'data.jsonl',
    partNumbers: [1],
  });
  call('DELETE', `/v1/uploads/${id}`, '/v1/uploads/{id} (delete)', 'write', token);
}

const lists = ['/admin/v1/users', '/admin/v1/hosts', '/admin/v1/sessions', '/admin/v1/payments'];

function admin(token) {
  const path = lists[exec.scenario.iterationInTest % lists.length];
  call('GET', `${path}?limit=50`, path, 'admin', token, null, {
    'Admin-Session': __ENV.ADMIN_TOKEN,
    Origin: __ENV.ADMIN_ORIGIN,
  });
}
