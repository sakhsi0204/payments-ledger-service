// What the tests measured. These are the numbers in the README's Results section; a test compares them.
import { el } from './lib.js';

export const PROOF = [
  ['1,000,000', 'random transfers from 64 threads', 'Not one paisa missing, and 0 mismatches when the books were checked.'],
  ['1,000', 'transfers, each sent 10 times at once', 'Exactly 1,000 went through. Every copy got the same answer.'],
  ['1,500', 'events waiting when the app was killed', 'After the restart, exactly 1,500 notifications: none lost, none doubled.'],
];

export const SPEED = [
  ['500 sent per second', 496, 476],
  ['Full speed, many accounts', 652, 569],
  ['Full speed, half on one account', 404, 242],
];

export function evidence() {
  const most = Math.max(...SPEED.flatMap(([, row, optimistic]) => [row, optimistic]));
  const bar = (label, value, tone) => el('div', { class: 'bar-row' }, el('span', { class: 'bar-row__label' }, label),
    el('span', { class: 'bar-row__track', 'aria-hidden': 'true' }, el('span', { class: `bar-row__fill tone-${tone}`, style: `--part: ${(value / most).toFixed(3)}` })),
    el('span', { class: 'bar-row__value' }, String(value)));
  return el('section', { class: 'container page evidence', 'aria-labelledby': 'evidence-title' },
    el('h2', { class: 'big', id: 'evidence-title' }, 'Tested until the books balanced'),
    el('ol', { class: 'proof' }, PROOF.map(([figure, what, result]) => el('li', {}, el('p', { class: 'proof__figure' }, figure),
      el('div', {}, el('h3', {}, what), el('p', {}, result))))),
    el('figure', { class: 'speed' },
      el('figcaption', {}, el('h3', {}, 'Transfers per second'), el('p', { class: 'help' }, 'Two ways to stop transfers from colliding. Measured with k6 on an M1 laptop, 5 minutes each.')),
      SPEED.map(([load, row, optimistic]) => el('div', { class: 'speed__group' }, el('h4', {}, load),
        bar('Row locks', row, 'main'), bar('Optimistic', optimistic, 'quiet')))));
}
