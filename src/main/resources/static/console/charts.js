// Line charts of the live numbers, drawn as SVG without a library.
import { calm, el } from './lib.js';

const SVG = 'http://www.w3.org/2000/svg';
const MINUTE = 60_000;
const HEIGHT = 200;
const PAD = { top: 12, right: 8, bottom: 24, left: 52 };

const s = (tag, attributes = {}, ...children) => {
  const node = document.createElementNS(SVG, tag);
  Object.entries(attributes).forEach(([name, value]) => node.setAttribute(name, value));
  node.append(...children);
  return node;
};

const clock = (time) => new Date(time).toLocaleTimeString('en-IN', { hour: '2-digit', minute: '2-digit', hour12: false });

/** A round number at or above the largest value: 1, 2, 5, 10, 20, 50 and so on. */
export function ceiling(value) {
  const size = 10 ** Math.floor(Math.log10(value));
  return [1, 2, 5, 10].map((step) => step * size).find((step) => step >= value * 0.999);
}

/**
 * lines: [{ key, label, tone }], where the tone is main, second or quiet.
 * least: the smallest top of the scale, so that a single transfer doesn't look like a storm.
 */
export function lineChart({ title, about, lines, format, least }) {
  const plot = el('div', { class: 'chart__plot', tabindex: '0', role: 'group', 'aria-label': `${title}, last 15 minutes. Use the left and right arrow keys to read values.` });
  const note = el('p', { class: 'chart__note' });
  const tip = el('div', { class: 'chart__tip', role: 'status' });
  tip.hidden = true;
  const values = new Map(lines.map((line) => [line.key, el('span', { class: 'chart__value' }, '')]));
  const node = el('figure', { class: 'chart' },
    el('figcaption', {}, el('h3', {}, title), el('p', {}, about)),
    el('div', { class: 'chart__frame' }, plot, note, tip),
    el('ul', { class: 'legend' }, lines.map((line) => el('li', {}, el('span', { class: `legend__line tone-${line.tone}`, 'aria-hidden': 'true' }), line.label, values.get(line.key)))));

  let points = [];
  let width = 0;
  let picked = null;
  let drawn = false;
  let scale = null;

  function draw(slide = 0) {
    if (!width) return;
    const end = points.at(-1)?.time ?? Date.now();
    // A server that has just started fills the chart sooner: the scale grows from 3 to 15 minutes.
    const span = Math.max(3 * MINUTE, Math.min(15 * MINUTE, end - (points[0]?.time ?? end)));
    const every = span > 8 * MINUTE ? 5 * MINUTE : MINUTE;
    const top = ceiling(Math.max(least, ...points.flatMap((point) => lines.map((line) => point[line.key] ?? 0))));
    const x = (time) => PAD.left + (1 - (end - time) / span) * (width - PAD.left - PAD.right);
    const y = (value) => PAD.top + (1 - value / top) * (HEIGHT - PAD.top - PAD.bottom);
    scale = { x, y };
    const grid = s('g', { class: 'grid' });
    [0, 0.25, 0.5, 0.75, 1].forEach((part) => {
      grid.append(s('line', { x1: PAD.left, x2: width - PAD.right, y1: y(top * part), y2: y(top * part) }));
      if (part % 0.5 === 0) grid.append(s('text', { x: PAD.left - 8, y: y(top * part) + 4, 'text-anchor': 'end' }, format(top * part)));
    });
    for (let time = Math.ceil((end - span) / every) * every; time <= end; time += every) {
      const place = x(time);
      if (place > PAD.left + 16 && place < width - 24) grid.append(s('text', { x: place, y: HEIGHT - 6, 'text-anchor': 'middle' }, clock(time)));
    }
    const series = s('g', { class: 'series' });
    [...lines].reverse().forEach((line) => {
      let path = '';
      let area = '';
      let open = false;
      let from = 0;
      points.forEach((point, i) => {
        const value = point[line.key];
        if (value === null || value === undefined) { open = false; return; }
        const place = `${x(point.time).toFixed(1)} ${y(value).toFixed(1)}`;
        if (!open) from = x(point.time);
        path += `${open ? 'L' : 'M'}${place}`;
        area += open ? `L${place}` : `M${from.toFixed(1)} ${y(0)}L${place}`;
        open = true;
        if (points[i + 1]?.[line.key] === null || i === points.length - 1) area += `L${x(point.time).toFixed(1)} ${y(0)}Z`;
      });
      if (line.tone === 'main') series.append(s('path', { class: 'area', d: area || 'M0 0' }));
      series.append(s('path', { class: `path tone-${line.tone}`, d: path || 'M0 0' }));
    });
    const id = `clip-${title.replace(/\W/g, '')}`;
    const svg = s('svg', { viewBox: `0 0 ${width} ${HEIGHT}`, width, height: HEIGHT, 'aria-hidden': 'true' },
      s('defs', {}, s('clipPath', { id }, s('rect', { x: PAD.left, y: 0, width: width - PAD.left - PAD.right, height: HEIGHT }))),
      grid, s('g', { 'clip-path': `url(#${id})` }, series), s('g', { class: 'cursor' }));
    plot.replaceChildren(svg);
    if (!calm() && points.length) {
      if (!drawn) series.animate([{ clipPath: 'inset(0 100% 0 0)' }, { clipPath: 'inset(0 0 0 0)' }], { duration: 700, easing: 'cubic-bezier(0.16, 1, 0.3, 1)' });
      else if (slide) series.animate([{ transform: `translateX(${x(end) - x(end - slide)}px)` }, { transform: 'none' }], { duration: 600, easing: 'cubic-bezier(0.16, 1, 0.3, 1)' });
    }
    drawn ||= points.length > 0;
    mark();
  }

  function mark() {
    const cursor = plot.querySelector('.cursor');
    const point = picked === null ? null : points[Math.max(0, Math.min(points.length - 1, picked))];
    const shown = point ?? points.at(-1);
    values.forEach((value, key) => { value.textContent = shown?.[key] === null || shown?.[key] === undefined ? '' : format(shown[key]); });
    tip.hidden = !point;
    if (!cursor) return;
    cursor.replaceChildren();
    if (!point) return;
    const place = scale.x(point.time);
    cursor.append(s('line', { x1: place, x2: place, y1: PAD.top, y2: HEIGHT - PAD.bottom }));
    lines.forEach((line) => { if (point[line.key] !== null) cursor.append(s('circle', { class: `tone-${line.tone}`, cx: place, cy: scale.y(point[line.key]), r: 4 })); });
    tip.textContent = `${new Date(point.time).toLocaleTimeString('en-IN', { hour12: false })}: ${lines.map((line) => `${line.label} ${point[line.key] === null ? 'nothing measured' : format(point[line.key])}`).join(', ')}`;
  }

  const pick = (index) => { picked = index; mark(); };
  plot.addEventListener('pointermove', (event) => {
    if (!points.length || !scale) return;
    const place = event.clientX - plot.getBoundingClientRect().left;
    let best = 0;
    points.forEach((point, i) => { if (Math.abs(scale.x(point.time) - place) < Math.abs(scale.x(points[best].time) - place)) best = i; });
    pick(best);
  });
  plot.addEventListener('pointerleave', () => pick(null));
  plot.addEventListener('blur', () => pick(null));
  plot.addEventListener('keydown', (event) => {
    const step = { ArrowLeft: -1, ArrowRight: 1 }[event.key];
    if (event.key === 'Escape') pick(null);
    if (!step || !points.length) return;
    event.preventDefault();
    pick(Math.max(0, Math.min(points.length - 1, (picked ?? points.length) + step)));
  });
  new ResizeObserver(([entry]) => {
    if (Math.abs(entry.contentRect.width - width) < 1) return;
    width = entry.contentRect.width;
    draw();
  }).observe(plot);

  return {
    node,
    update(live) {
      const before = points.at(-1)?.time;
      points = live.points;
      const empty = !points.some((point) => lines.some((line) => point[line.key]));
      note.textContent = { loading: 'Loading the numbers…', off: 'This server keeps its numbers to itself.', failed: 'The numbers could not be loaded. Trying again.' }[live.status]
        ?? (empty ? 'Quiet so far. Send some transfers to see the line move.' : '');
      if (points.at(-1)?.time !== before || !drawn) draw(before && points.length ? points.at(-1).time - before : 0);
    },
  };
}
