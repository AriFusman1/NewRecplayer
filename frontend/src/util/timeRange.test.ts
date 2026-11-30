// Run with `npm test`.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { parseBoundUs } from './time.js';
import { pickRangeDay, quickRangeOf, resolveBound, resolveOpenRange, resolveRange, shiftRange, zoomOutRange } from './timeRange.js';

// 15/07/2026 14:30:00 Israel time (UTC+3)
const NOW_MS = Date.UTC(2026, 6, 15, 11, 30, 0);
const us = (text: string, isEnd = false) => parseBoundUs(text, isEnd)!;

test('resolveBound: now and now minus a duration', () => {
  assert.equal(resolveBound('now', true, NOW_MS), NOW_MS * 1000);
  assert.equal(resolveBound('now-6h', false, NOW_MS), us('15/07/2026 08:30:00'));
  assert.equal(resolveBound(' now-2d ', false, NOW_MS), us('13/07/2026 14:30:00'));
});

test('resolveBound: rounding to the start, or for an end bound to the end, of the unit in Israel time', () => {
  assert.equal(resolveBound('now/d', false, NOW_MS), us('15/07/2026'));
  assert.equal(resolveBound('now/d', true, NOW_MS), us('15/07/2026', true));
  assert.equal(resolveBound('now-1d/d', false, NOW_MS), us('14/07/2026'));
  assert.equal(resolveBound('now/w', false, NOW_MS), us('12/07/2026')); // weeks start on Sunday
  assert.equal(resolveBound('now-1M/M', true, NOW_MS), us('30/06/2026', true));
});

test('resolveBound: absolute text as before, garbage is null', () => {
  assert.equal(resolveBound('15/07/2026 10:00', false, NOW_MS), us('15/07/2026 10:00'));
  assert.equal(resolveBound('now-6x', false, NOW_MS), null);
  assert.equal(resolveRange({ from: 'now', to: 'now-1h' }, NOW_MS), null);
});

test('shift and zoom out turn a range into absolute bounds', () => {
  assert.deepEqual(shiftRange({ from: '15/07/2026 10:00:00', to: '15/07/2026 10:59:59' }, -1, NOW_MS),
    { from: '15/07/2026 09:00:00', to: '15/07/2026 09:59:59' });
  assert.deepEqual(zoomOutRange({ from: 'now-1h', to: 'now' }, NOW_MS),
    { from: '15/07/2026 13:00:00', to: '15/07/2026 15:00:00' });
});

test('quickRangeOf finds the quick range by its bounds', () => {
  assert.equal(quickRangeOf({ from: 'now-6h', to: 'now' })?.n, 6);
  assert.equal(quickRangeOf({ from: 'now-1d/d', to: 'now-1d/d' })?.label, 'tr.yesterday');
  assert.equal(quickRangeOf({ from: 'now-7h', to: 'now' }), undefined);
});

test('pickRangeDay: first click starts on that day, second click ends it', () => {
  const day = (d: number) => ({ year: 2026, month: 11, day: d, time: null });
  const first = pickRangeDay({ from: 'now-6h', to: 'now' }, day(10), false);
  assert.deepEqual(first, { range: { from: '10/11/2026 00:00:00', to: '10/11/2026 23:59:59' }, pickingEnd: true });
  assert.deepEqual(pickRangeDay(first.range, day(14), true),
    { range: { from: '10/11/2026 00:00:00', to: '14/11/2026 23:59:59' }, pickingEnd: false });
});

test('pickRangeDay: a second day before the start becomes the start; typed times are kept', () => {
  const day = (d: number) => ({ year: 2026, month: 11, day: d, time: null });
  assert.deepEqual(pickRangeDay({ from: '10/11/2026 08:00:00', to: '10/11/2026 17:30:00' }, day(7), true),
    { range: { from: '07/11/2026 08:00:00', to: '10/11/2026 17:30:00' }, pickingEnd: false });
});

test('resolveOpenRange: empty bounds are no limit; invalid or reversed bounds are null', () => {
  assert.deepEqual(resolveOpenRange({ from: '', to: '' }, NOW_MS), { fromUs: null, toUs: null });
  assert.deepEqual(resolveOpenRange({ from: 'now-1h', to: '' }, NOW_MS), { fromUs: us('15/07/2026 13:30:00'), toUs: null });
  assert.equal(resolveOpenRange({ from: 'x', to: '' }, NOW_MS), null);
  assert.equal(resolveOpenRange({ from: 'now', to: '15/07/2026 10:00' }, NOW_MS), null);
});
