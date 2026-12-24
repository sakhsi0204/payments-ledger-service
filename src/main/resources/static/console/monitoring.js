// Monitoring: the live charts, and what the same numbers look like in Grafana.
import { lineChart } from './charts.js';
import { el } from './lib.js';
import { sendSome, watch } from './live.js';

const perSecond = (value) => (value === 0 ? '0/s' : value < 10 ? `${value.toFixed(value < 0.1 ? 2 : 1)}/s` : `${Math.round(value)}/s`);
const duration = (ms) => (ms >= 1000 ? `${(ms / 1000).toFixed(ms < 10_000 ? 1 : 0)} s` : `${Math.round(ms)} ms`);

const CHARTS = {
  transfers: { title: 'Transfers', about: 'Per second, by result', format: perSecond, least: 1,
    lines: [{ key: 'posted', label: 'Posted', tone: 'main' }, { key: 'refused', label: 'Refused', tone: 'second' }, { key: 'failed', label: 'Failed', tone: 'quiet' }] },
  latency: { title: 'Transfer time', about: 'On the server, retries included', format: duration, least: 50,
    lines: [{ key: 'p95', label: '95% are faster than', tone: 'main' }, { key: 'p99', label: '99%', tone: 'second' }, { key: 'p50', label: 'Half', tone: 'quiet' }] },
  outbox: { title: 'Event delay', about: 'From the money moving to its event being sent', format: duration, least: 500,
    lines: [{ key: 'lagP95', label: '95% are faster than', tone: 'main' }] },
  repeats: { title: 'Repeats and retries', about: 'Requests answered from memory, and lock conflicts tried again', format: perSecond, least: 1,
    lines: [{ key: 'replays', label: 'Repeats', tone: 'main' }, { key: 'retries', label: 'Lock retries', tone: 'second' }] },
  requests: { title: 'API requests', about: 'Per second, all endpoints', format: perSecond, least: 1,
    lines: [{ key: 'requests', label: 'Requests', tone: 'main' }] },
};

export const chart = (name) => lineChart(CHARTS[name]);

/** Four figures: what matters first when something is wrong. */
export function health() {
  const figures = [
    ['Mismatches found', (now) => now.mismatches, 'in the last check of the books', (value) => value > 0],
    ['Events given up on', (now) => now.deadLetters, 'after 10 attempts', (value) => value > 0],
    ['Oldest waiting event', (now) => now.oldestUnsentSeconds, 'before it is sent', (value) => value > 30, (value) => `${Math.round(value)} s`],
    ['Transfers posted', (now) => now.posted, 'since the app started', () => false, (value) => value.toLocaleString('en-IN')],
  ].map(([label, read, about, bad, format = String]) => {
    const value = el('dd', { class: 'health__value' }, el('span', { class: 'skeleton' }));
    return { read, bad, format, value, node: el('div', {}, el('dt', {}, label), value, el('dd', { class: 'health__about' }, about)) };
  });
  return {
    node: el('dl', { class: 'health' }, figures.map((figure) => figure.node)),
    update(live) {
      if (!live.now) {
        if (live.status !== 'loading') figures.forEach((figure) => { figure.value.textContent = 'Not shown'; });
        return;
      }
      figures.forEach(({ read, bad, format, value }) => {
        const number = read(live.now);
        value.textContent = number === null ? 'Not checked yet' : format(number);
        value.classList.toggle('health__value--bad', number !== null && bad(number));
        value.classList.toggle('health__value--none', number === null);
      });
    },
  };
}

/** The button that gives the charts something to draw. */
export function trafficButton(signal) {
  const COUNT = 20;
  const message = el('p', { class: 'help', role: 'status' });
  const button = el('button', { class: 'btn btn--primary', type: 'button', onclick: async () => {
    button.disabled = true;
    button.setAttribute('aria-busy', 'true');
    message.textContent = '';
    const result = await sendSome(COUNT, (sent) => { button.textContent = `Sent ${sent} of ${COUNT}`; }, signal);
    button.disabled = false;
    button.removeAttribute('aria-busy');
    button.textContent = `Send ${COUNT} transfers`;
    message.textContent = result;
  } }, `Send ${COUNT} transfers`);
  return { button, message };
}

export function monitoringView(signal) {
  const figures = health();
  const charts = Object.keys(CHARTS).map(chart);
  const traffic = trafficButton(signal);
  const open = [0, 1].map(() => el('a', { class: 'btn', target: '_blank', rel: 'noopener' }, 'Open Grafana'));
  open.forEach((link) => { link.hidden = true; });

  watch((live) => {
    figures.update(live);
    charts.forEach((each) => each.update(live));
    open.forEach((link) => {
      link.hidden = !live.grafanaUrl;
      if (live.grafanaUrl) link.href = live.grafanaUrl;
    });
  }, signal);

  return el('div', {},
    el('section', { class: 'band' }, el('div', { class: 'container page' },
      el('div', { class: 'intro intro--row' }, el('div', {}, el('h1', { class: 'big' }, 'The ledger, right now'),
        el('p', { class: 'lead' }, 'Up to 15 minutes of this server, updated every 5 seconds.')),
        el('div', { class: 'row' }, traffic.button, open[0])),
      traffic.message, figures.node, el('div', { class: 'charts' }, charts.map((each) => each.node)))),
    el('section', { class: 'container page grafana' },
      el('div', { class: 'intro' }, el('h2', { class: 'big' }, 'The same numbers in Grafana'),
        el('p', { class: 'lead' }, 'Prometheus collects the metrics and Grafana draws them. The dashboard is a file in the project, and a test fails if it misses a metric.'),
        open[1]),
      el('figure', { class: 'shot' },
        el('img', { src: 'console/img/grafana.webp', width: '1600', height: '806', loading: 'lazy', decoding: 'async',
          alt: 'Grafana dashboard during a load test: app up, 0 reconciliation mismatches, 0 dead letters, and charts of transfers per second, transfer latency, outbox lag, and lock retries and repeated requests.' }),
        el('figcaption', { class: 'help' }, 'A real recording from a laptop, while k6 sent about 120 transfers a second.'))));
}
