// The API reference, built from the app's own OpenAPI description, with a form to try each endpoint.
import { ERRORS } from './errors.js';
import { copyButton, curl, el, exchangeView, explain, remember, rememberAccount, send, state } from './lib.js';

const GROUPS = ['Transfers and deposits', 'Accounts', 'Holds', 'Reconciliation'];

const resolve = (schema) => (schema?.$ref ? state.spec.components.schemas[schema.$ref.split('/').pop()] : schema);

export function operations() {
  const all = Object.entries(state.spec.paths).flatMap(([path, methods]) => Object.entries(methods).map(([method, operation]) => ({
    ...operation, path, method: method.toUpperCase(),
    slug: `${method}${path.replace('/api/v1', '').replace(/[{}]/g, '').replaceAll('/', '-')}`,
    group: operation.tags?.[0] ?? 'Other',
    admin: /\(admin\)$/.test(operation.summary),
    title: operation.summary.replace(/ \(admin\)$/, ''),
  })));
  const rank = (operation) => (GROUPS.indexOf(operation.group) + GROUPS.length + 1) % (GROUPS.length + 1);
  return all.sort((a, b) => rank(a) - rank(b) || a.path.localeCompare(b.path) || a.method.localeCompare(b.method));
}

const shortPath = (path) => path.replace('/api/v1', '');

// Describing fields

function typeOf(schema) {
  const type = resolve(schema);
  if (type.type === 'array') return `list of ${typeOf(type.items)}`;
  return { uuid: 'UUID', 'date-time': 'date and time', date: 'date', int64: 'whole number', int32: 'whole number' }[type.format]
    ?? { string: 'text', integer: 'whole number', object: 'object' }[type.type] ?? type.type;
}

function rulesOf(field) {
  const schema = resolve(field.schema);
  const rules = [];
  if (schema.description) rules.push(schema.description);
  if (field.name.endsWith('Paise')) rules.push('In paise: 100 is ₹1');
  if (schema.enum) rules.push(`One of ${schema.enum.join(', ')}`);
  if (schema.exclusiveMinimum !== undefined) rules.push(`More than ${schema.exclusiveMinimum}`);
  if (schema.minimum !== undefined && schema.maximum !== undefined) rules.push(`From ${schema.minimum} to ${schema.maximum}`);
  if (schema.default !== undefined) rules.push(`${schema.default} if left out`);
  if (schema.maxLength) rules.push(`At most ${schema.maxLength} characters`);
  if (schema.pattern === '\\P{Cntrl}*') rules.push('No control characters');
  else if (schema.pattern) rules.push(`Must match ${schema.pattern}`);
  if (schema.format === 'date') rules.push('Such as 2026-01-31');
  if (field.name === 'Idempotency-Key') rules.push('Any text up to 255 characters, new for each new action');
  if (field.name === 'cursor') rules.push('nextCursor from the page before');
  return rules.join('. ');
}

/** Nested fields come out as entries[].accountId. */
function fieldsOf(schema, prefix = '') {
  const object = resolve(schema);
  return Object.entries(object?.properties ?? {}).flatMap(([name, property]) => {
    const field = { name: prefix + name, schema: property, required: object.required?.includes(name) ?? false };
    const inner = resolve(property);
    return [field, ...(inner.type === 'array' ? fieldsOf(inner.items, `${field.name}[].`) : inner.type === 'object' ? fieldsOf(inner, `${field.name}.`) : [])];
  });
}

function fieldTable(caption, fields, showRequired) {
  return el('section', { class: 'block' }, el('h2', {}, caption),
    el('table', { class: 'table table--fields' },
      el('thead', {}, el('tr', {}, ['Name', 'Type', 'Details'].map((name) => el('th', { scope: 'col' }, name)))),
      el('tbody', {}, fields.map((field) => el('tr', {},
        el('th', { scope: 'row' }, el('code', {}, field.name), field.in ? el('span', { class: 'note' }, `in the ${field.in}`) : null),
        el('td', {}, typeOf(field.schema), showRequired ? el('span', { class: 'note' }, field.required ? 'required' : 'optional') : null),
        el('td', {}, rulesOf(field)))))));
}

function answerTable(operation) {
  return el('section', { class: 'block' }, el('h2', {}, 'Answers'),
    el('table', { class: 'table table--answers' },
      el('thead', {}, el('tr', {}, ['Status', 'Code', 'Meaning'].map((name) => el('th', { scope: 'col' }, name)))),
      el('tbody', {}, Object.entries(operation.responses).flatMap(([status, response]) => (status < 400
        ? [el('tr', {}, el('th', { scope: 'row' }, el('span', { class: 'tag tag--good' }, status)), el('td', {}, 'Success'), el('td', {}, 'Returns the fields below.'))]
        : response.description.split(', ').map((code) => el('tr', {}, el('th', { scope: 'row' }, el('span', { class: 'tag tag--bad' }, status)),
          el('td', {}, el('code', {}, code)), el('td', {}, ERRORS[code]?.[1] ?? ''))))))));
}

// Trying an endpoint

function firstValue(operation, name) {
  if (name === 'Idempotency-Key') return crypto.randomUUID();
  if (name === 'id') {
    if (operation.path.includes('/transfers/')) return state.last.transfer ?? '';
    if (operation.path.includes('/holds/')) return state.last.hold ?? '';
  }
  if (['id', 'accountId', 'fromAccountId'].includes(name)) return state.accounts[0]?.id ?? '';
  if (['toAccountId', 'destinationAccountId'].includes(name)) return state.accounts[1]?.id ?? '';
  if (name === 'amountPaise' && operation.path !== '/api/v1/holds/{id}/capture') return '5000';
  if (name === 'name') return 'My account';
  return '';
}

function tryForm(operation) {
  const parameters = operation.parameters ?? [];
  const bodySchema = operation.requestBody?.content['application/json'].schema;
  const bodyFields = bodySchema ? fieldsOf(bodySchema) : [];
  const inputs = new Map();
  const answer = el('div', { class: 'answer' });
  const help = el('p', { class: 'help', role: 'status' });
  const button = el('button', { class: 'btn btn--primary', type: 'submit' }, 'Send request');
  let asJson = false;

  const input = (field) => {
    const id = `try-${field.name}`;
    const control = el('input', { class: 'input mono', id, name: field.name, autocomplete: 'off', spellcheck: 'false',
      value: firstValue(operation, field.name), 'aria-describedby': `${id}-help`, list: /accountId$/i.test(field.name) || (field.name === 'id' && operation.path.includes('/accounts/')) ? 'known-accounts' : null });
    const note = el('span', { class: 'help', id: `${id}-help` });
    // Sample IDs look alike, so say whose account it is.
    const owner = () => { note.textContent = state.accounts.find((account) => account.id === control.value.trim())?.name ?? ''; note.classList.remove('help--error'); };
    control.addEventListener('input', owner);
    owner();
    inputs.set(field.name, { control, note, owner });
    return el('div', { class: 'field' },
      el('label', { class: 'field__label', for: id }, el('code', {}, field.name), field.required ? ' required' : ' optional'),
      field.name === 'Idempotency-Key'
        ? el('div', { class: 'joined' }, control, el('button', { class: 'btn', type: 'button', onclick: () => { control.value = crypto.randomUUID(); } }, 'New key')) : control,
      note);
  };

  // Sent as typed, even when it is wrong: seeing how the API refuses it is part of trying it.
  const bodyFromFields = () => Object.fromEntries(bodyFields.map((field) => [field, inputs.get(field.name).control.value]).filter(([, value]) => value !== '')
    .map(([field, value]) => [field.name, resolve(field.schema).type === 'integer' && /^-?\d{1,15}$/.test(value) ? Number(value) : value]));

  const parameterInputs = parameters.map((parameter) => input(parameter));
  const bodyInputs = el('div', { class: 'stack' }, bodyFields.map(input));
  const raw = el('textarea', { class: 'input mono', name: 'json-body', rows: '9', spellcheck: 'false', 'aria-label': 'Request body as JSON' });
  raw.hidden = true;
  const toggle = el('button', { class: 'btn btn--small', type: 'button', 'aria-pressed': 'false', onclick: () => {
    asJson = !asJson;
    raw.hidden = !asJson;
    bodyInputs.hidden = asJson;
    toggle.setAttribute('aria-pressed', String(asJson));
    toggle.textContent = asJson ? 'Back to fields' : 'Edit as JSON';
    if (asJson) raw.value = JSON.stringify(bodyFromFields(), null, 2);
  } }, 'Edit as JSON');

  async function submit(event) {
    event.preventDefault();
    inputs.forEach(({ control, owner }) => { control.removeAttribute('aria-invalid'); owner(); });
    help.textContent = '';
    help.classList.remove('help--error');
    const value = (name) => inputs.get(name).control.value.trim();
    const missing = parameters.find((parameter) => parameter.in === 'path' && !value(parameter.name));
    if (missing) { wrong(missing.name, 'is part of the address, so it can’t be empty'); inputs.get(missing.name).control.focus(); return; }

    const path = operation.path.replace(/\{(\w+)\}/g, (_, name) => encodeURIComponent(value(name)));
    const query = new URLSearchParams(parameters.filter((p) => p.in === 'query' && value(p.name)).map((p) => [p.name, value(p.name)])).toString();
    const headers = Object.fromEntries(parameters.filter((p) => p.in === 'header' && value(p.name)).map((p) => [p.name, value(p.name)]));
    if (Object.values(headers).some((header) => /[^\x20-\x7e]/.test(header))) { wrong('Idempotency-Key', 'can only have plain letters, digits and signs in a browser'); return; }

    button.disabled = true;
    button.setAttribute('aria-busy', 'true');
    const exchange = await send(operation.method, path + (query && `?${query}`), { headers, body: bodySchema ? (asJson ? raw.value : JSON.stringify(bodyFromFields())) : undefined });
    button.disabled = false;
    button.removeAttribute('aria-busy');

    (exchange.json?.errors ?? []).forEach((error) => inputs.has(error.field) && wrong(error.field, error.message));
    help.textContent = exchange.ok ? (exchange.replayed ? 'The same answer as before: this key was already used, so nothing was done again.' : '') : explain(exchange);
    help.classList.toggle('help--error', !exchange.ok);
    if (exchange.ok && exchange.json) {
      if (exchange.json.transferId) remember('transfer', exchange.json.transferId);
      if (exchange.json.holdId) remember('hold', exchange.json.holdId);
      if (exchange.json.accountId && exchange.json.name) rememberAccount(exchange.json.accountId, exchange.json.name);
    }
    answer.replaceChildren(exchangeView(exchange));
  }

  function wrong(name, message) {
    const { control, note } = inputs.get(name);
    control.setAttribute('aria-invalid', 'true');
    note.textContent = `${name} ${message}`;
    note.classList.add('help--error');
  }

  return el('div', { class: 'try' },
    el('form', { class: 'try__form', novalidate: true, onsubmit: submit },
      el('h2', {}, 'Try it'),
      operation.admin && state.key === state.demo?.key ? el('p', { class: 'help' }, 'This needs an admin key. With the demo key, the answer is 403 FORBIDDEN.') : null,
      parameterInputs,
      bodyFields.length ? el('div', { class: 'body-head' }, el('h3', {}, 'Body'), toggle) : null,
      bodyFields.length ? [bodyInputs, raw] : null,
      help, button),
    el('datalist', { id: 'known-accounts' }, state.accounts.map((account) => el('option', { value: account.id }, account.name))),
    answer);
}

// Pages

function operationPage(operation) {
  const success = Object.entries(operation.responses).find(([status]) => status < 400)[1];
  const schema = Object.values(success.content ?? {})[0]?.schema;
  const body = operation.requestBody?.content['application/json'].schema;
  return [
    el('article', { class: 'doc' },
      el('div', { class: 'intro' }, el('h1', {}, operation.title),
        el('p', { class: 'address' }, el('code', {}, el('b', {}, operation.method), ` ${operation.path}`), operation.admin ? el('span', { class: 'tag' }, 'Admin key') : null,
          el('button', { class: 'btn btn--small jump', type: 'button', onclick: () => document.querySelector('.try').scrollIntoView() }, 'Try it'))),
      operation.parameters?.length ? fieldTable('Parameters', operation.parameters, true) : null,
      body ? fieldTable(`Body${operation.requestBody.required ? '' : ' (may be left out)'}`, fieldsOf(body), true) : null,
      answerTable(operation),
      schema ? fieldTable('Returned fields', fieldsOf(schema), false) : null),
    tryForm(operation),
  ];
}

const example = { method: 'POST', path: '/api/v1/transfers', headers: { 'Idempotency-Key': 'first-transfer', 'Content-Type': 'application/json' } };

function basicsPage() {
  const body = JSON.stringify({ fromAccountId: state.accounts[0]?.id ?? 'FROM', toAccountId: state.accounts[1]?.id ?? 'TO', amountPaise: 5000 });
  const command = curl({ ...example, body });
  const fact = (term, ...text) => el('div', {}, el('dt', {}, term), el('dd', {}, ...text));
  const code = (text) => el('code', {}, text);
  return [el('article', { class: 'doc doc--wide' },
    el('div', { class: 'intro' }, el('h1', {}, 'How the API works'), el('p', { class: 'lead' }, 'Read this once; it holds for every endpoint. Then pick one from the list to see its fields and try it.')),
    el('section', { class: 'block' }, el('h2', {}, 'The rules'),
      el('dl', { class: 'facts' },
        fact('Address', code(`${location.origin}/api/v1`), ', with JSON in both directions.'),
        fact('API key', 'Send it as ', code('X-API-Key'), '. A client key reaches only its own accounts. An admin key can also deposit, freeze, unfreeze, close, reverse and reconcile.'),
        fact('Amounts', 'Whole paise, so ', code('5000'), ' is ₹50. Decimals and numbers written as text are refused.'),
        fact('Idempotency-Key', 'Required wherever money moves. Repeating a request with the same key within 24 hours returns the first answer, with the header ', code('Idempotent-Replayed: true'), ', and moves nothing.'),
        fact('Holds', 'Reserve money now and charge all or part of it later. A hold that is not captured is released when it expires.'),
        fact('Pages', 'A statement returns the newest entries first and a ', code('nextCursor'), '. Send it as ', code('cursor'), ' for the next page; when it is missing there are no more.'),
        fact('Rate limit', 'Counted per API key, by default 100 requests a minute. Over it the answer is 429, and ', code('Retry-After'), ' says how many seconds to wait.'),
        fact('Tracing', 'Every answer carries an ', code('X-Request-Id'), '. Send your own to find a request in the logs.'))),
    el('section', { class: 'block' }, el('div', { class: 'exchange__head' }, el('h2', {}, 'A first request'), copyButton('Copy', command)),
      el('pre', { tabindex: '0', 'aria-label': 'Example request' }, command)),
    el('section', { class: 'block' }, el('h2', {}, 'Errors'),
      el('p', { class: 'help' }, 'Every error is problem JSON (RFC 9457) with a stable ', code('code'), '. Build on the code, not on the text.'),
      el('table', { class: 'table table--answers' },
        el('thead', {}, el('tr', {}, ['Status', 'Code', 'Meaning'].map((name) => el('th', { scope: 'col' }, name)))),
        el('tbody', {}, state.spec.components.schemas.Problem.properties.code.enum.map((name) => el('tr', {},
          el('th', { scope: 'row' }, el('span', { class: 'tag tag--bad' }, String(ERRORS[name]?.[0] ?? ''))), el('td', {}, el('code', {}, name)), el('td', {}, ERRORS[name]?.[1] ?? '')))))))];
}

export function referenceView(slug) {
  const all = operations();
  const current = all.find((operation) => operation.slug === slug);
  const lists = el('div', { class: 'side__lists' });
  const search = el('input', { class: 'input', type: 'search', name: 'filter', autocomplete: 'off', placeholder: 'freeze, /holds, POST', oninput: draw });

  function draw() {
    const words = search.value.toLowerCase().split(/\s+/).filter(Boolean);
    const found = all.filter((operation) => words.every((word) => `${operation.method} ${operation.path} ${operation.title}`.toLowerCase().includes(word)));
    const link = (operation) => el('li', {}, el('a', { href: `#/api/${operation.slug}`, 'aria-current': operation === current ? 'page' : null },
      el('span', {}, operation.title), el('code', {}, `${operation.method} ${shortPath(operation.path)}`)));
    lists.replaceChildren(...(found.length ? [...new Set(found.map((operation) => operation.group))].map((group) => el('section', {}, el('h2', {}, group),
      el('ul', {}, found.filter((operation) => operation.group === group).map(link))))
      : [el('p', { class: 'help' }, 'No endpoint matches. Clear the filter to see all of them.')]));
  }
  draw();

  const wide = matchMedia('(min-width: 60rem)').matches;
  return el('div', { class: 'container page reference' },
    el('details', { class: 'side', open: wide }, el('summary', {}, 'All endpoints'),
      el('nav', { 'aria-label': 'Endpoints' },
        el('a', { class: 'side__basics', href: '#/api', 'aria-current': current ? null : 'page' }, 'How the API works'),
        el('label', { class: 'field' }, el('span', { class: 'field__label' }, 'Filter the endpoints'), search), lists)),
    ...(current ? operationPage(current) : basicsPage()));
}
