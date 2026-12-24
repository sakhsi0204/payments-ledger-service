// The app's own numbers, fetched every few seconds while someone is looking at them.
import { explain, send, state } from './lib.js';

const KEPT_MS = 15 * 60 * 1000;
const live = { points: [], now: null, grafanaUrl: '', status: 'loading' };   // loading, ready, off or failed
const listeners = new Set();
let timer = null;
let pending = false;

async function refresh() {
  if (pending) return;
  pending = true;
  try {
    const response = await fetch(`/console/metrics?after=${live.points.at(-1)?.time ?? 0}`);
    if (response.status === 404) { live.status = 'off'; stop(); }
    else if (!response.ok) throw new Error(String(response.status));
    else {
      const answer = await response.json();
      const points = [...live.points, ...answer.points];
      const newest = points.at(-1)?.time ?? 0;
      Object.assign(live, { now: answer.now, status: 'ready', points: points.filter((point) => point.time > newest - KEPT_MS),
        grafanaUrl: /^https?:\/\//.test(answer.grafanaUrl) ? answer.grafanaUrl : '' });
    }
  } catch {
    live.status = live.points.length ? 'ready' : 'failed';
  }
  pending = false;
  listeners.forEach((listener) => listener(live));
}

function start() {
  if (timer === null && listeners.size && !document.hidden && live.status !== 'off') {
    refresh();
    timer = setInterval(refresh, 5000);
  }
}

function stop() {
  clearInterval(timer);
  timer = null;
}

document.addEventListener('visibilitychange', () => (document.hidden ? stop() : start()));

/** Calls the listener with every update until the view is left. */
export function watch(listener, signal) {
  listeners.add(listener);
  signal.addEventListener('abort', () => { listeners.delete(listener); if (!listeners.size) stop(); });
  listener(live);
  start();
}

/** Sends real transfers of ₹1 back and forth, so the charts have something to show. */
export async function sendSome(count, onProgress, signal) {
  const [first, second] = state.accounts;
  if (!state.key) return 'Enter an API key at the top right first.';
  if (!second) return 'This needs two accounts. Create them in the live book.';
  let sent = 0;
  let next = 0;
  let problem = null;
  const lane = async () => {
    while (next < count && !problem && !signal.aborted) {
      const [from, to] = next++ % 2 ? [second, first] : [first, second];
      const exchange = await send('POST', '/api/v1/transfers', { headers: { 'Idempotency-Key': crypto.randomUUID() },
        body: JSON.stringify({ fromAccountId: from.id, toAccountId: to.id, amountPaise: 100, reference: 'Chart test' }) });
      if (exchange.ok) onProgress(++sent);
      else problem = exchange;
    }
  };
  await Promise.all([lane(), lane()]);
  if (!problem) return `${sent} transfers sent. They show up in the charts within 5 seconds.`;
  if (problem.status === 429) {
    const seconds = problem.headers.find(([name]) => name === 'retry-after')?.[1] ?? '60';
    return `${sent} sent, then the rate limit stepped in. Try again in ${seconds} seconds.`;
  }
  return `${sent} sent. ${explain(problem)}`;
}

