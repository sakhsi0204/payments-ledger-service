// Shared by both views: building elements, money, the API key, and sending requests.

/** Builds an element. Text is always added as text, so nothing from a response can become markup. */
export function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [name, value] of Object.entries(props)) {
    if (value === undefined || value === null || value === false) continue;
    if (name.startsWith('on')) node.addEventListener(name.slice(2), value);
    else if (name === 'class') node.className = value;
    else if (name === 'value') node.value = value;
    else node.setAttribute(name, value === true ? '' : value);
  }
  node.append(...children.flat(Infinity).filter((child) => child !== null && child !== undefined && child !== false));
  return node;
}

const rupees = new Intl.NumberFormat('en-IN');

/** 5000000 becomes ₹50,000.00. Whole numbers all the way, as in the ledger itself. */
export function money(paise, signed = false) {
  const size = Math.abs(paise);
  const sign = paise < 0 ? '\u2212' : signed && paise > 0 ? '+' : '';
  return `${sign}₹${rupees.format(Math.trunc(size / 100))}.${String(size % 100).padStart(2, '0')}`;
}

/** Reads "1,250.50" as 125050, without floating point; null if it isn't an amount. */
export function toPaise(text) {
  const match = /^(\d{1,12})(?:\.(\d{1,2}))?$/.exec(text.replace(/[,\s₹]/g, ''));
  return match ? Number(match[1]) * 100 + Number((match[2] ?? '').padEnd(2, '0')) : null;
}

export const time = (iso) => new Date(iso).toLocaleString('en-IN',
  { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false });

export const store = {
  get(name) { try { return sessionStorage.getItem(name); } catch { return null; } },
  set(name, value) { try { sessionStorage.setItem(name, value); } catch { /* private mode: only lasts until reload */ } },
};

/** What the page knows: the API description, the key in use, and the accounts seen so far. */
export const state = { spec: null, demo: null, key: '', accounts: [], last: JSON.parse(store.get('last') ?? '{}') };

export function remember(name, id) {
  state.last[name] = id;
  store.set('last', JSON.stringify(state.last));
}

export function rememberAccount(id, name) {
  if (state.accounts.some((account) => account.id === id)) return;
  state.accounts.push({ id, name });
  store.set('accounts', JSON.stringify(state.accounts));
}

/** True when the visitor asked their system for less motion. */
export const calm = () => matchMedia('(prefers-reduced-motion: reduce)').matches;

const SHOWN_HEADERS = ['content-type', 'x-request-id', 'idempotent-replayed', 'retry-after'];

/** Sends one request and returns everything about the exchange, also when it fails. */
export async function send(method, path, { headers = {}, body } = {}) {
  const request = { method, path, headers: { ...headers }, body };
  if (body !== undefined) request.headers['Content-Type'] = 'application/json';
  const start = performance.now();
  try {
    const response = await fetch(path, {
      method, body, headers: { ...request.headers, ...(state.key ? { 'X-API-Key': state.key } : {}) },
    });
    const text = await response.text();
    let json = null;
    try { json = JSON.parse(text); } catch { /* not JSON: shown as text */ }
    return { request, status: response.status, ok: response.ok, ms: Math.round(performance.now() - start), text, json,
      replayed: response.headers.get('Idempotent-Replayed') === 'true',
      headers: SHOWN_HEADERS.filter((name) => response.headers.has(name)).map((name) => [name, response.headers.get(name)]) };
  } catch {
    return { request, status: 0, ok: false, ms: Math.round(performance.now() - start), text: '', json: null, headers: [] };
  }
}

/** A failed exchange in one sentence, with what to do about it. */
export function explain(exchange) {
  if (exchange.status === 0) return 'The server could not be reached. Check your connection and try again.';
  if (exchange.status === 401) return state.key ? 'The server does not know this API key. Change it at the top right.' : 'Enter an API key at the top right first.';
  const fields = (exchange.json?.errors ?? []).map((error) => `${error.field} ${error.message}`).join(', ');
  const detail = exchange.json?.detail?.replace(/Account ([\da-f-]{36})/g, (text, id) => state.accounts.find((account) => account.id === id)?.name ?? text);
  return `${detail ?? `The server answered ${exchange.status}`}${fields ? `: ${fields}` : ''}.`;
}

const quote = (text) => `'${text.replaceAll("'", `'\\''`)}'`;

export function curl({ method, path, headers, body }) {
  return [`curl -X ${method} ${quote(location.origin + path)}`, '-H "X-API-Key: $API_KEY"',
    ...Object.entries(headers).map(([name, value]) => `-H ${quote(`${name}: ${value}`)}`),
    ...(body === undefined ? [] : [`-d ${quote(body)}`])].join(' \\\n  ');
}

export function copyButton(label, text) {
  const button = el('button', { class: 'btn btn--small', type: 'button', onclick: async () => {
    try {
      await navigator.clipboard.writeText(typeof text === 'function' ? text() : text);
      button.textContent = 'Copied';
    } catch {
      button.textContent = 'Copying is blocked';
    }
    setTimeout(() => { button.textContent = label; }, 1500);
  } }, label);
  return button;
}

/** The request and the answer, exactly as they went over the network. */
export function exchangeView(exchange) {
  const body = exchange.json ? JSON.stringify(exchange.json, null, 2) : exchange.text;
  return el('div', { class: 'exchange' }, el('div', { class: 'exchange__side' },
    el('div', { class: 'exchange__head' }, el('h3', {}, 'Request'), copyButton('Copy as curl', () => curl(exchange.request))),
    el('pre', { tabindex: '0', 'aria-label': 'Request as curl' }, curl(exchange.request))), el('div', { class: 'exchange__side' },
    el('div', { class: 'exchange__head' }, el('h3', {}, 'Response'),
      el('p', { class: 'exchange__status', role: 'status' }, el('span', { class: `tag ${exchange.ok ? 'tag--good' : 'tag--bad'}` },
        exchange.status ? String(exchange.status) : 'No answer'), el('span', { class: 'mono' }, `${exchange.ms} ms`))),
    el('pre', { tabindex: '0', 'aria-label': 'Response' },
      [...exchange.headers.map(([name, value]) => `${name}: ${value}`), '', body || '(empty)'].join('\n'))));
}
