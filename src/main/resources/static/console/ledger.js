// The live book: accounts, a transfer, the double entry it writes, and an account's statement.
import { evidence } from './evidence.js';
import { journey } from './journey.js';
import { el, exchangeView, explain, money, remember, rememberAccount, send, state, time, toPaise } from './lib.js';
import { watch } from './live.js';
import { chart, health, trafficButton } from './monitoring.js';
import { operations } from './reference.js';

const accountPath = (id) => `/api/v1/accounts/${encodeURIComponent(id)}`;

export function ledgerView(selectedId, signal) {
  const loaded = new Map();        // account ID to the server's latest answer
  let selected = selectedId;
  let sent = null;                 // the last transfer: its body, key and answer

  const rows = el('tbody');
  const accountError = el('p', { class: 'help help--error', role: 'alert' });
  const statement = el('section', { class: 'block', 'aria-labelledby': 'statement-title' });
  const entry = el('div', { class: 'entry' });
  const wire = el('section', { class: 'wire', 'aria-label': 'Over the network' });
  const route = journey();
  const from = el('select', { class: 'input', name: 'from', onchange: changed });
  const to = el('select', { class: 'input', name: 'to', onchange: changed });
  const amount = el('input', { class: 'input mono', name: 'amount', inputmode: 'decimal', autocomplete: 'off', value: '50.00', oninput: changed, 'aria-describedby': 'form-help' });
  const reference = el('input', { class: 'input', name: 'reference', maxlength: '140', autocomplete: 'off', placeholder: 'Lunch', oninput: changed });
  const help = el('p', { class: 'help', id: 'form-help', role: 'status' });
  const submit = el('button', { class: 'btn btn--primary', type: 'submit' }, 'Send money');
  const again = el('button', { class: 'btn', type: 'button', onclick: () => post(true) }, 'Send the same request again');
  again.hidden = true;

  const nameOf = (id) => loaded.get(id)?.name ?? state.accounts.find((account) => account.id === id)?.name ?? 'Account';

  // Accounts

  async function loadAccount(id) {
    const exchange = await send('GET', accountPath(id));
    if (exchange.ok) loaded.set(id, exchange.json);
    return exchange;
  }

  async function loadAccounts() {
    fillSelects();
    drawRoute();
    drawAccounts(true);
    const exchanges = await Promise.all(state.accounts.map((account) => loadAccount(account.id)));
    const failed = exchanges.find((exchange) => !exchange.ok);
    accountError.textContent = failed ? explain(failed) : '';
    drawAccounts(false);
    fillSelects();
    drawEntry();
    drawRoute();
    if (selected && loaded.has(selected)) loadStatement();
    else drawStatement(state.accounts.length && !loaded.size ? 'unavailable' : 'empty');
  }

  function drawAccounts(loading, moved = []) {
    if (!state.accounts.length) {
      rows.replaceChildren(el('tr', {}, el('td', { colspan: '3' }, state.key
        ? 'No accounts yet. Create two below, then send money between them.'
        : 'Enter an API key at the top right, then create two accounts below.')));
      return;
    }
    rows.replaceChildren(...state.accounts.map(({ id }) => {
      const account = loaded.get(id);
      const figure = (paise) => (account ? money(paise) : loading ? el('span', { class: 'skeleton' }) : 'Not available');
      return el('tr', { class: moved.includes(id) ? 'moved' : '', 'aria-current': id === selected ? 'true' : null },
        el('th', { scope: 'row' },
          el('button', { class: 'pick', type: 'button', 'aria-pressed': String(id === selected), onclick: () => choose(id) }, nameOf(id)),
          el('span', { class: 'id mono' }, id),
          account && account.status !== 'ACTIVE' ? el('span', { class: 'tag tag--bad' }, account.status.toLowerCase()) : null),
        el('td', { class: 'num', 'data-label': 'Available' }, figure(account?.availablePaise)),
        el('td', { class: 'num', 'data-label': 'Balance' }, figure(account?.balancePaise)));
    }));
  }

  function choose(id) {
    selected = id;
    history.replaceState(null, '', `#/ledger/${id}`);
    drawAccounts(false);
    loadStatement();
  }

  function fillSelects() {
    const chosen = [from.value || state.accounts[0]?.id, to.value || state.accounts[1]?.id];
    [from, to].forEach((select, i) => {
      select.replaceChildren(...state.accounts.map(({ id }) => el('option', { value: id }, nameOf(id))));
      if (chosen[i]) select.value = chosen[i];
      select.disabled = !state.accounts.length;
    });
    submit.disabled = state.accounts.length < 2;
  }

  // The transfer and its entry

  function drawRoute() {
    route.accounts(...[from.value, to.value].map((id) => ({ id, name: id ? nameOf(id) : 'No account yet', paise: loaded.get(id)?.balancePaise })));
    route.amount(toPaise(amount.value));
  }

  function changed() {
    if (sent) { sent = null; wire.replaceChildren(); }
    again.hidden = true;
    route.clear();
    drawRoute();
    help.textContent = '';
    help.classList.remove('help--error');
    amount.removeAttribute('aria-invalid');
    drawEntry();
  }

  function drawEntry() {
    const paise = toPaise(amount.value) ?? 0;
    const posted = sent?.ok ? sent.json : null;
    const lines = posted ? posted.entries : [{ accountId: from.value, amountPaise: -paise }, { accountId: to.value, amountPaise: paise }];
    const sum = lines.reduce((total, line) => total + line.amountPaise, 0);
    const line = ({ accountId, amountPaise }) => el('tr', {}, el('th', { scope: 'row' }, accountId ? nameOf(accountId) : 'Account'),
      el('td', { class: 'num' }, amountPaise < 0 ? money(-amountPaise) : ''), el('td', { class: 'num' }, amountPaise > 0 ? money(amountPaise) : ''));
    entry.classList.toggle('entry--posted', Boolean(posted));
    entry.replaceChildren(
      el('div', { class: 'entry__head' },
        el('h2', {}, posted ? 'Written in the book' : 'What this will write'),
        el('p', { role: 'status' }, posted ? time(posted.createdAt) : 'Not sent yet')),
      el('table', { class: 'book' },
        el('thead', {}, el('tr', {}, el('th', { scope: 'col' }, 'Account'), el('th', { scope: 'col', class: 'num' }, 'Out'), el('th', { scope: 'col', class: 'num' }, 'In'))),
        el('tbody', {}, lines.map(line)),
        el('tfoot', {}, el('tr', {}, el('th', { scope: 'row' }, 'Both sides together'), el('td', { class: 'num', colspan: '2' }, money(sum))))),
      posted && sent.replayed ? el('p', { class: 'entry__foot' }, 'The same request came twice and is written only once.') : '');
  }

  async function transfer(event) {
    event.preventDefault();
    const paise = toPaise(amount.value);
    if (paise === null || paise === 0) {
      help.textContent = 'Enter an amount in rupees, such as 50 or 1250.50.';
      help.classList.add('help--error');
      amount.setAttribute('aria-invalid', 'true');
      amount.focus();
      return;
    }
    // No answer means it may have gone through: the same key makes trying again safe.
    await post(sent !== null && (sent.status === 0 || sent.status >= 500));
  }

  async function post(repeat) {
    const request = repeat ? sent.request : {
      headers: { 'Idempotency-Key': crypto.randomUUID() },
      body: JSON.stringify({ fromAccountId: from.value, toAccountId: to.value, amountPaise: toPaise(amount.value),
        ...(reference.value ? { reference: reference.value } : {}) }),
    };
    const controls = [submit, again, from, to, amount, reference];
    controls.forEach((control) => { control.disabled = true; });
    submit.setAttribute('aria-busy', 'true');
    help.textContent = '';
    const exchange = await send('POST', '/api/v1/transfers', { headers: { 'Idempotency-Key': request.headers['Idempotency-Key'] }, body: request.body });
    if (signal.aborted) return;
    if (exchange.ok || !repeat) sent = exchange;

    wire.replaceChildren(el('h2', {}, 'Over the network'), exchangeView(exchange));
    help.textContent = exchange.ok ? '' : explain(exchange);
    help.classList.toggle('help--error', !exchange.ok);
    const { fromAccountId, toAccountId } = JSON.parse(request.body);
    if (exchange.ok) {
      remember('transfer', exchange.json.transferId);
      await Promise.all([fromAccountId, toAccountId].map(loadAccount));
      if (signal.aborted) return;
    }
    controls.forEach((control) => { control.disabled = false; });
    submit.removeAttribute('aria-busy');
    again.hidden = !exchange.ok;

    // The book changes when the money arrives, so that the eye can follow it.
    route.play(exchange, () => {
      drawEntry();
      drawRoute();
      if (!selected) selected = fromAccountId;
      drawAccounts(false, exchange.replayed ? [] : [fromAccountId, toAccountId]);
      loadStatement();
    });
    if (!exchange.ok) drawEntry();
  }

  // The statement

  function drawStatement(kind, entries = [], nextCursor = null, message = '') {
    const heading = el('h2', { id: 'statement-title' }, selected ? `Statement of ${nameOf(selected)}` : 'Statement');
    if (kind !== 'full') {
      statement.replaceChildren(heading, el('p', { class: kind === 'error' ? 'help help--error' : 'help', role: 'status' }, {
        empty: 'Choose an account above to see every entry and the balance after it.',
        unavailable: 'The statement appears once the accounts can be loaded.',
        none: 'No entries yet. Send money to or from this account.',
        loading: 'Loading the entries…',
        error: message,
      }[kind]));
      return;
    }
    statement.replaceChildren(heading,
      el('table', { class: 'table table--statement' },
        el('thead', {}, el('tr', {}, ['When', 'What', 'Amount', 'Balance after'].map((name, i) => el('th', { scope: 'col', class: i > 1 ? 'num' : '' }, name)))),
        el('tbody', {}, entries.map((line) => el('tr', {},
          el('td', { class: 'mono' }, time(line.createdAt)),
          el('td', {}, line.type.charAt(0) + line.type.slice(1).toLowerCase(), line.reference ? el('span', { class: 'note' }, line.reference) : null),
          el('td', { class: 'num', 'data-label': 'Amount' }, money(line.amountPaise, true)),
          el('td', { class: 'num', 'data-label': 'Balance after' }, money(line.balanceAfterPaise)))))),
      nextCursor ? el('button', { class: 'btn', type: 'button', onclick: (event) => { event.target.disabled = true; loadStatement(entries, nextCursor); } }, 'Older entries') : '');
  }

  async function loadStatement(earlier = [], cursor = null) {
    const id = selected;
    if (!earlier.length && !statement.querySelector('table')) drawStatement('loading');
    const exchange = await send('GET', `${accountPath(id)}/statement?limit=5${cursor ? `&cursor=${cursor}` : ''}`);
    if (id !== selected) return;   // another account was chosen meanwhile
    if (!exchange.ok) { drawStatement('error', [], null, explain(exchange)); return; }
    const entries = [...earlier, ...exchange.json.entries];
    drawStatement(entries.length ? 'full' : 'none', entries, exchange.json.nextCursor);
  }

  // Adding accounts

  function addForm(label, buttonText, submitTo, props) {
    const input = el('input', { class: 'input', autocomplete: 'off', required: true, ...props });
    const button = el('button', { class: 'btn', type: 'submit' }, buttonText);
    return el('form', { class: 'add', onsubmit: async (event) => {
      event.preventDefault();
      button.disabled = true;
      const exchange = await submitTo(input.value.trim());
      button.disabled = false;
      accountError.textContent = exchange.ok ? '' : explain(exchange);
      if (!exchange.ok) return;
      input.value = '';
      loaded.set(exchange.json.accountId, exchange.json);
      rememberAccount(exchange.json.accountId, exchange.json.name);
      drawAccounts(false, [exchange.json.accountId]);
      fillSelects();
      drawEntry();
      drawRoute();
    } }, el('label', { class: 'field' }, el('span', { class: 'field__label' }, label), input), button);
  }

  // The live numbers

  const figures = health();
  const charts = ['transfers', 'latency'].map(chart);
  const traffic = trafficButton(signal);
  watch((live) => { figures.update(live); charts.forEach((each) => each.update(live)); }, signal);

  const count = operations().length;
  const view = el('div', {},
    el('section', { class: 'band hero' }, el('div', { class: 'container hero__grid' },
      el('div', { class: 'hero__left' },
        el('h1', {}, 'Every rupee is written twice'),
        el('p', { class: 'lead' }, 'Send pretend money and follow it through a real ledger.'),
        el('form', { class: 'transfer', 'aria-label': 'Send money', novalidate: true, onsubmit: transfer },
          el('div', { class: 'pair' },
            el('label', { class: 'field' }, el('span', { class: 'field__label' }, 'From'), from),
            el('label', { class: 'field' }, el('span', { class: 'field__label' }, 'To'), to)),
          el('div', { class: 'pair' },
            el('label', { class: 'field' }, el('span', { class: 'field__label' }, 'Amount in rupees'), amount),
            el('label', { class: 'field' }, el('span', { class: 'field__label' }, 'Reference (optional)'), reference)),
          help, el('div', { class: 'row' }, submit, again))),
      route.node)),
    el('div', { class: 'container page ledger' },
      el('section', { class: 'ledger__accounts', 'aria-labelledby': 'accounts-title' }, el('h2', { class: 'big', id: 'accounts-title' }, 'The book'),
        el('table', { class: 'table table--accounts' },
          el('thead', {}, el('tr', {}, el('th', { scope: 'col' }, 'Account'), el('th', { scope: 'col', class: 'num' }, 'Available'), el('th', { scope: 'col', class: 'num' }, 'Balance'))), rows),
        accountError,
        el('details', { class: 'more', open: !state.accounts.length }, el('summary', {}, 'Add an account'),
          addForm('Name of a new account', 'Create account', (name) => send('POST', '/api/v1/accounts', { body: JSON.stringify({ name }) }), { name: 'account-name', maxlength: '100' }),
          addForm('ID of an existing account', 'Open account', loadAccount, { name: 'account-id', spellcheck: 'false' }))),
      entry, statement, wire),
    el('section', { class: 'band', 'aria-labelledby': 'live-title' }, el('div', { class: 'container page' },
      el('div', { class: 'intro intro--row' }, el('div', {}, el('h2', { class: 'big', id: 'live-title' }, 'Watch it run'),
        el('p', { class: 'lead' }, 'Live from this server, every 5 seconds.')),
        el('div', { class: 'row' }, traffic.button, el('a', { class: 'btn', href: '#/monitoring' }, 'All charts'))),
      traffic.message, figures.node, el('div', { class: 'charts' }, charts.map((each) => each.node)))),
    evidence(),
    el('section', { class: 'container page closing', 'aria-labelledby': 'api-title' },
      el('h2', { class: 'big', id: 'api-title' }, `${count} endpoints, each ready to try`),
      el('a', { class: 'btn', href: '#/api' }, 'Open the API reference')));
  drawEntry();
  loadAccounts();
  return view;
}
