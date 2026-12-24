// Starts the page: loads the API description, looks after the key, and shows the view in the address.
import { ledgerView } from './ledger.js';
import { calm, el, state, store } from './lib.js';
import { monitoringView } from './monitoring.js';
import { operations, referenceView } from './reference.js';

const main = document.getElementById('main');
const keyButton = document.getElementById('key-button');
const keyPanel = document.getElementById('key-panel');
const keyInput = document.getElementById('key-input');
const demoButton = document.getElementById('key-demo');

let shown = new AbortController();   // ends the previous view's timers and requests

function show(moveFocus) {
  const [, view = 'ledger', rest] = location.hash.split('/');
  const name = ['api', 'monitoring'].includes(view) ? view : 'ledger';
  const title = { ledger: 'Live book', monitoring: 'Monitoring',
    api: operations().find((operation) => operation.slug === rest)?.title ?? 'How the API works' }[name];
  shown.abort();
  shown = new AbortController();
  const { signal } = shown;
  const draw = () => {
    if (signal.aborted) return;   // the visitor has already moved on
    document.querySelectorAll('[data-nav]').forEach((link) => {
      if (link.dataset.nav === name) link.setAttribute('aria-current', 'page');
      else link.removeAttribute('aria-current');
    });
    main.replaceChildren(name === 'api' ? referenceView(rest) : name === 'monitoring' ? monitoringView(signal) : ledgerView(rest, signal));
    document.title = `${title}: Payments Ledger`;
    if (!moveFocus) return;
    const heading = main.querySelector('h1');   // so that screen readers and the Tab key start here
    heading.tabIndex = -1;
    heading.focus({ preventScroll: true });
    scrollTo(0, 0);
  };
  if (moveFocus && document.startViewTransition && !calm()) document.startViewTransition(draw);
  else draw();
}

function useKey(key) {
  state.key = key;
  store.set('key', key);
  keyInput.value = key;
  keyButton.textContent = !key ? 'Enter API key' : key === state.demo?.key ? 'Using the demo key' : 'Using your key';
}

document.getElementById('key-form').addEventListener('submit', (event) => {
  event.preventDefault();
  useKey(keyInput.value.trim());
  keyPanel.hidePopover();
  show(false);
});
demoButton.addEventListener('click', () => { useKey(state.demo.key); keyPanel.hidePopover(); show(false); });

async function start() {
  main.replaceChildren(el('p', { class: 'container notice', role: 'status' }, 'Opening the book…'));
  try {
    const response = await fetch('/v3/api-docs');
    if (!response.ok) throw new Error(String(response.status));
    state.spec = await response.json();
  } catch {
    main.replaceChildren(el('div', { class: 'container notice', role: 'alert' }, el('p', {}, 'The API description could not be loaded. The server may still be waking up.'),
      el('button', { class: 'btn', type: 'button', onclick: start }, 'Try again')));
    return;
  }
  state.demo = state.spec.info['x-demo'] ?? null;   // only the live demo has it
  demoButton.hidden = !state.demo;
  state.accounts = JSON.parse(store.get('accounts') ?? 'null') ?? state.demo?.accounts.map(({ id, name }) => ({ id, name })) ?? [];
  useKey(store.get('key') ?? state.demo?.key ?? '');
  show(false);
  addEventListener('hashchange', () => show(true));
}

start();
