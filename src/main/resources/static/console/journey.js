// The way a transfer takes through the ledger, with the money moving along it. How far it gets is
// decided by the server's answer, never by the animation.
import { calm, el, money } from './lib.js';

/** The steps of one database transaction, in the order the app does them. */
const STEPS = [
  ['Key', 'Seen this request before?'],
  ['Lock', 'Hold both accounts still'],
  ['Balance', 'Is there enough money?'],
  ['Entries', 'Write out and in together'],
  ['Event', 'Queue the notification'],
];

const STOPS_AT = { INSUFFICIENT_FUNDS: 2, ACCOUNT_NOT_ACTIVE: 2, CONCURRENT_UPDATE: 1, IDEMPOTENCY_KEY_REUSED: 0 };
const SVG = 'http://www.w3.org/2000/svg';
const LEG = 230;   // ms from one step to the next

const wait = (ms) => new Promise((done) => { setTimeout(done, ms); });

/** Rolls a balance from its old value to the new one. */
function roll(node, from, to) {
  if (from === to || from === undefined || calm()) { node.textContent = money(to); return; }
  const start = performance.now();
  const frame = (now) => {
    const part = Math.min(1, (now - start) / 600);
    node.textContent = money(part === 1 ? to : Math.round(from + (to - from) * (1 - (1 - part) ** 4)));
    if (part < 1 && node.isConnected) requestAnimationFrame(frame);
  };
  requestAnimationFrame(frame);
}

export function journey() {
  const plate = (word) => {
    const name = el('p', { class: 'plate__name' }, word);
    const balance = el('p', { class: 'plate__balance' }, el('span', { class: 'skeleton' }));
    return { name, balance, paise: undefined, node: el('div', { class: 'plate' }, name, balance) };
  };
  const plates = [plate('From'), plate('To')];
  const steps = STEPS.map(([name, meaning]) => el('li', { class: 'step' }, el('span', { class: 'step__mark', 'aria-hidden': 'true' }),
    el('span', { class: 'step__name' }, name), el('span', { class: 'step__meaning' }, meaning)));
  const coin = el('span', { class: 'coin', 'aria-hidden': 'true' });
  const outcome = el('p', { class: 'journey__outcome', role: 'status' });
  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('class', 'journey__line');
  svg.setAttribute('aria-hidden', 'true');
  const [line, trail] = ['line', 'trail'].map((name) => {
    const path = document.createElementNS(SVG, 'path');
    path.setAttribute('class', name);
    path.setAttribute('pathLength', '1');
    svg.append(path);
    return path;
  });
  const node = el('div', { class: 'journey' }, svg, el('div', { class: 'plates' }, plates.map((each) => each.node)),
    el('ol', { class: 'steps', 'aria-label': 'What happens to a transfer' }, steps), coin, outcome);

  let stops = [];    // the coin's places: the sender, each step, the receiver
  let lengths = [];  // how much of the line lies before each place
  let at = 0;
  let run = 0;

  function measure() {
    const box = node.getBoundingClientRect();
    if (!box.width) return;
    const marks = steps.map((step) => {
      const mark = step.firstChild.getBoundingClientRect();
      return [mark.left - box.left + mark.width / 2, mark.top - box.top + mark.height / 2];
    });
    const upright = Math.abs(marks[0][0] - marks[1][0]) < 2;   // phones: the steps stand below each other
    const [sender, receiver] = plates.map((each) => each.node.getBoundingClientRect());
    const start = [marks[0][0], sender.bottom - box.top];
    const end = [upright ? receiver.right - box.left - 40 : marks.at(-1)[0], receiver.bottom - box.top];
    stops = [start, ...marks, end];
    const corners = upright ? [start, ...marks, [end[0], marks.at(-1)[1]], end] : stops;
    const path = `M${corners.map((corner) => corner.map((n) => n.toFixed(1)).join(' ')).join('L')}`;
    [line, trail].forEach((each) => each.setAttribute('d', path));
    const between = corners.slice(1).map(([x, y], i) => Math.hypot(x - corners[i][0], y - corners[i][1]));
    const total = between.reduce((sum, part) => sum + part, 0);
    const before = (corner) => between.slice(0, corner).reduce((sum, part) => sum + part, 0) / total;
    lengths = [0, ...marks.map((_, i) => before(i + 1)), 1];
    place(at);
  }

  const spot = (stop) => `translate(${stops[stop][0].toFixed(1)}px, ${stops[stop][1].toFixed(1)}px) translate(-50%, -50%)`;

  function place(stop) {
    at = stop;
    if (!stops.length) return;
    coin.style.transform = spot(stop);
    trail.style.strokeDashoffset = String(1 - lengths[stop]);
  }

  async function move(stop, duration = LEG) {
    if (!stops.length || calm()) { place(stop); return; }
    const from = at;
    const [x, y] = stops[stop];
    const rise = `translate(${x.toFixed(1)}px, ${stops[from][1].toFixed(1)}px) translate(-50%, -50%)`;
    const bends = Math.abs(x - stops[from][0]) > 2 && Math.abs(y - stops[from][1]) > 2;
    const path = bends && stop > from ? [spot(from), rise, spot(stop)] : [spot(from), spot(stop)];   // phones: around the last corner
    const timing = { duration, easing: 'cubic-bezier(0.65, 0, 0.35, 1)' };
    trail.animate([{ strokeDashoffset: 1 - lengths[from] }, { strokeDashoffset: 1 - lengths[stop] }], timing);
    const animation = coin.animate(path.map((transform) => ({ transform })), timing);
    place(stop);
    await animation.finished.catch(() => {});
  }

  function clear() {
    run += 1;
    [coin, trail].forEach((each) => each.getAnimations().forEach((animation) => animation.cancel()));
    steps.forEach((step) => { step.dataset.state = ''; });
    node.dataset.result = '';
    outcome.textContent = '';
    place(0);
  }

  new ResizeObserver(measure).observe(node);
  document.fonts?.ready.then(measure);

  return {
    node,
    clear,
    amount(paise) { coin.textContent = paise ? money(paise).replace(/\.00$/, '') : '₹'; },

    accounts(...accounts) {
      accounts.forEach((account, i) => {
        plates[i].name.textContent = account.name;
        if (account.paise === undefined) plates[i].balance.textContent = 'No balance yet';
        else roll(plates[i].balance, plates[i].id === account.id ? plates[i].paise : undefined, account.paise);
        Object.assign(plates[i], account.paise === undefined ? { id: account.id, paise: undefined } : { id: account.id, paise: account.paise });
      });
    },

    /** Plays the server's answer. onPosted runs when the money arrives. */
    async play(exchange, onPosted) {
      clear();
      const mine = run;
      const code = exchange.json?.code;
      const stop = exchange.replayed ? 0 : exchange.ok ? STEPS.length : STOPS_AT[code] ?? -1;
      for (let i = 0; i < Math.min(stop + 1, STEPS.length); i++) {
        await move(i + 1);
        if (mine !== run) return;
        steps[i].dataset.state = i === stop ? (exchange.replayed ? 'known' : 'refused') : 'passed';
      }
      if (exchange.ok && !exchange.replayed) {
        await move(STEPS.length + 1, LEG * 1.4);
        if (mine !== run) return;
        node.dataset.result = 'posted';
        outcome.textContent = `Done in ${exchange.ms} ms, there and back.`;
        onPosted();
        return;
      }
      if (!calm()) await wait(180);
      if (mine !== run) return;
      node.dataset.result = exchange.replayed ? 'known' : 'refused';
      outcome.textContent = exchange.replayed ? 'Seen before: the first answer was sent again and no money moved.'
        : stop < 0 ? 'Turned away before it started. No money moved.' : `Stopped at “${STEPS[stop][0]}”. No money moved.`;
      await move(0, LEG * 1.4);
      if (exchange.replayed && mine === run) onPosted();
    },
  };
}
