// Sends transfers and prints one row of the README's results table.
// Started by run.sh, which gives it an app with an empty database.
import http from 'k6/http';
import exec from 'k6/execution';
import { check, sleep } from 'k6';
import { Counter, Gauge, Trend } from 'k6/metrics';

const API = `${__ENV.APP}/api/v1`;
const LOAD = __ENV.LOAD;                       // steady, spread, hot or duplicates
const SECONDS = Number(__ENV.SECONDS);
const ACCOUNTS = 1000;
const COPIES = 10;                             // of each request, for "duplicates"
const DUPLICATED = 1000;                       // requests, for "duplicates"
const LONGEST_DRAIN_SECONDS = 900;

const posted = new Counter('posted');
const failed = new Counter('failed');
const latency = new Trend('latency', true);
const lockRetries = new Gauge('lock_retries');
const outboxLag = new Gauge('outbox_lag');
const mismatches = new Gauge('mismatches');
const movedOnce = new Gauge('moved_once');

export const options = {
  scenarios: {
    transfers: {
      // As fast as 100 users can, each waiting for its answer before sending the next transfer.
      spread: { executor: 'constant-vus', vus: 100, duration: `${SECONDS}s` },
      hot: { executor: 'constant-vus', vus: 100, duration: `${SECONDS}s` },
      // 500 a second, no matter how fast the answers come.
      steady: { executor: 'constant-arrival-rate', rate: 500, duration: `${SECONDS}s`, preAllocatedVUs: 100 },
      duplicates: { executor: 'shared-iterations', vus: 20, iterations: DUPLICATED, maxDuration: '5m', exec: 'duplicates' },
    }[LOAD],
  },
  setupTimeout: '3m',
  teardownTimeout: `${LONGEST_DRAIN_SECONDS + 60}s`,
  batch: COPIES,
  batchPerHost: COPIES,
  summaryTrendStats: ['med', 'p(95)', 'p(99)'],
};

function headers(key, idempotencyKey) {
  return { headers: { 'X-API-Key': key, 'Content-Type': 'application/json', 'Idempotency-Key': idempotencyKey } };
}

let sent = 0;
function newKey() {
  return `${__ENV.RUN}-${exec.vu.idInTest}-${sent++}`;
}

export function setup() {
  const accounts = [];
  for (let i = 0; i < ACCOUNTS; i++) {
    const account = http.post(`${API}/accounts`, JSON.stringify({ name: `Load ${i}` }), headers(__ENV.DEMO_API_KEY, ''))
      .json('accountId');
    const deposit = http.post(`${API}/deposits`, JSON.stringify({ accountId: account, amountPaise: 100000000 }),
      headers(__ENV.ADMIN_API_KEY, `${__ENV.RUN}-deposit-${i}`));
    if (deposit.status !== 201) {
      exec.test.abort(`Could not prepare the accounts: ${deposit.status} ${deposit.body}`);
    }
    accounts.push(account);
  }
  waitForEmptyOutbox();
  return { accounts, before: readMetrics() };
}

function randomTransfer(accounts) {
  // With "hot", account 0 is the sender or the receiver of every second transfer.
  const hot = LOAD === 'hot' && Math.random() < 0.5;
  const first = hot ? 0 : Math.floor(Math.random() * accounts.length);
  let second = Math.floor(Math.random() * (accounts.length - 1));
  second += second >= first ? 1 : 0;
  const [from, to] = Math.random() < 0.5 ? [first, second] : [second, first];
  return JSON.stringify({
    fromAccountId: accounts[from], toAccountId: accounts[to], amountPaise: 1 + Math.floor(Math.random() * 100),
  });
}

export default function ({ accounts }) {
  const response = http.post(`${API}/transfers`, randomTransfer(accounts), headers(__ENV.DEMO_API_KEY, newKey()));
  latency.add(response.timings.duration);
  (response.status === 201 ? posted : failed).add(1);
}

export function duplicates({ accounts }) {
  const copy = ['POST', `${API}/transfers`, randomTransfer(accounts), headers(__ENV.DEMO_API_KEY, newKey())];
  const responses = http.batch(Array(COPIES).fill(copy));
  const allTheSame = check(responses, {
    'every copy gets the same answer': (all) => all.every((r) => r.status === 201 && r.body === all[0].body),
    'only one copy is the original': (all) => all.filter((r) => !r.headers['Idempotent-Replayed']).length === 1,
  });
  (allTheSame ? posted : failed).add(1);
}

export function teardown({ before }) {
  waitForEmptyOutbox();   // so that the events still waiting count too
  const after = readMetrics();
  lockRetries.add(after.lockRetries - before.lockRetries);
  outboxLag.add(percentile(0.95, before.lag, after.lag));
  movedOnce.add(after.posted - before.posted);
  const report = http.post(`${API}/admin/reconciliation`, null, headers(__ENV.ADMIN_API_KEY, ''));
  mismatches.add(report.json('mismatches'));
}

function readMetrics() {
  const text = http.get(`${__ENV.APP}/actuator/prometheus`, headers(__ENV.ADMIN_API_KEY, '')).body;
  const value = (name) => Number(text.split('\n').find((line) => line.startsWith(`${name} `)).split(' ')[1]);
  const lag = [...text.matchAll(/^ledger_outbox_lag_seconds_bucket\{le="([^"]+)"\} (\S+)$/gm)]
    .map(([, limit, count]) => [limit === '+Inf' ? null : Number(limit), Number(count)]);
  return {
    lag,
    lockRetries: value('ledger_lock_retries_total'),
    posted: value('ledger_transfers_total{result="posted"}'),
    unsent: value('ledger_outbox_oldest_unsent_seconds'),
  };
}

/** The app measures the oldest unsent event every 5 seconds, so 0 must be seen for longer than that. */
function waitForEmptyOutbox() {
  let empty = 0;
  for (let i = 0; i < LONGEST_DRAIN_SECONDS && empty < 7; i++) {
    empty = readMetrics().unsent === 0 ? empty + 1 : 0;
    sleep(1);
  }
  if (empty < 7) {
    exec.test.abort('The outbox did not empty in time');
  }
}

/** From the histogram: the upper limit of the bucket, in seconds; null if it is above the last one. */
function percentile(share, before, after) {
  const counts = after.map(([limit, count], i) => [limit, count - before[i][1]]);
  const total = counts[counts.length - 1][1];
  return counts.find(([, count]) => count >= share * total)[0];
}

export function handleSummary({ metrics }) {
  const number = (name, key = 'count') => (metrics[name] ? metrics[name].values[key] : 0);
  const books = number('mismatches', 'value') === 0 ? 'the books balance' : 'THE BOOKS DO NOT BALANCE';
  if (LOAD === 'duplicates') {
    return { stdout: `duplicates, ${__ENV.STRATEGY}: ${DUPLICATED} requests sent ${COPIES} times each; `
      + `${number('moved_once', 'value')} transfers made, ${number('failed')} requests with wrong answers; ${books}\n` };
  }
  const ms = (key) => `${number('latency', key).toFixed(0)} ms`;
  const done = number('posted');
  const errors = number('failed');
  const lag = number('outbox_lag', 'value');
  return { stdout: `| ${LOAD} | ${__ENV.STRATEGY} | ${(done / SECONDS).toFixed(0)} | ${ms('med')} | ${ms('p(95)')} | ${ms('p(99)')} `
    + `| ${number('lock_retries', 'value')} | ${errors} (${(100 * errors / (done + errors)).toFixed(2)}%) `
    + `| ${lag === null ? 'over 5 min' : `${lag.toFixed(2)} s`} | ${books}\n` };
}
