// Run with `npm test`.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { binAt, byCategory, groupLines, sensorKey, windowOf } from './sensorTimeline.js';

const TIMELINE = { fromUs: 1_000_000, toUs: 1_999_999, binUs: 100_000 };

test('a span of bins is the window from the first bin start to the last bin end', () => {
  assert.deepEqual(windowOf(TIMELINE, { fromBin: 2, toBin: 4 }), { fromUs: 1_200_000, toUs: 1_499_999 });
  assert.deepEqual(windowOf(TIMELINE, { fromBin: 4, toBin: 2 }), { fromUs: 1_200_000, toUs: 1_499_999 }, 'dragged backwards');
});

test('the last bin stops at the end of the range', () => {
  assert.deepEqual(windowOf({ fromUs: 0, toUs: 950, binUs: 100 }, { fromBin: 9, toBin: 9 }), { fromUs: 900, toUs: 950 });
});

test('binAt keeps the pointer inside the graph', () => {
  assert.equal(binAt(0.55, 10), 5);
  assert.equal(binAt(-0.2, 10), 0);
  assert.equal(binAt(1.3, 10), 9);
});

test('lines are grouped by category in order', () => {
  const lines = [
    { categoryId: 'a', categoryName: 'Radar', port: 5000 },
    { categoryId: 'a', categoryName: 'Radar', port: 5001 },
    { categoryId: 'b', categoryName: 'Sonar', port: 6000 },
  ];
  assert.deepEqual(byCategory(lines).map((group) => [group.name, group.lines.length]), [['Radar', 2], ['Sonar', 1]]);
  assert.equal(sensorKey(lines[1]), 'a:5001');
});

test('archive lines are grouped by server', () => {
  const line = (server: string, port: number) => ({ key: `${server}:${port}`, sensor: `${server}:${port}`, label: String(port), group: server, groupLabel: server, port, packets: 1,
    counts: [1], categoryId: null, categoryName: null });
  const groups = groupLines([line('paz-opr01', 5000), line('paz-opr01', 5001), line('paz-opr02', 6000)]);
  assert.deepEqual(groups.map((group) => [group.label, group.lines.map((one) => one.port)]), [['paz-opr01', [5000, 5001]], ['paz-opr02', [6000]]]);
});
