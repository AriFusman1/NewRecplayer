// Run with `npm test`.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { archiveMessagesView, archivePacketsView, catalogMessagesView, serverOfSensor, tickedSensorLines } from './sensorViews.js';

const range = { fromUs: 0, toUs: 9, binUs: 1 };

test('archive packets: the ICD filter keeps the sensors whose remembered category has that ICD', () => {
  const line = (sensor: string, categoryId: string | null) => ({ server: sensor.split(':')[0], port: Number(sensor.split(':')[1]), sensor,
    categoryId, categoryName: categoryId, packets: 1, counts: [1] });
  const timeline = { ...range, servers: ['a', 'b'], files: 2, unreadable: 0, lines: [line('a:1', 'radar'), line('b:2', null)] };
  const icdOf = (categoryId: string | null) => (categoryId === 'radar' ? 'radar-v1' : null);

  assert.equal(archivePacketsView(timeline, '', icdOf).lines.length, 2);
  const filtered = archivePacketsView(timeline, 'radar-v1', icdOf);
  assert.deepEqual(filtered.lines.map((one) => one.sensor), ['a:1']);
  assert.deepEqual(filtered.summary, { key: 'stl.archiveSummary', params: { lines: 1, files: 2, servers: 2 } });
});

test('message types: each sensor is a group, each type a line that ticks its sensor', () => {
  const message = (opcode: number, name: string) => ({ categoryId: 'c', categoryName: 'Radar', port: 5100, icdId: 'v1', opcode, name,
    messages: 3, counts: [3] });
  const view = catalogMessagesView({ ...range, decoded: 1, withoutIcd: 2, lines: [message(1, 'Status'), message(2, 'Track')] });

  assert.deepEqual(view.lines.map((line) => [line.group, line.sensor, line.label]), [['c:5100', 'c:5100', 'Status'], ['c:5100', 'c:5100', 'Track']]);
  assert.equal(view.lines[0].groupLabel, 'Radar [5100]');
  assert.equal(view.withoutIcd, 2);
  assert.deepEqual(tickedSensorLines(view.lines, ['c:5100']).map((line) => line.label), ['Status'], 'one line per ticked sensor');
});

test('archive message types name the server, port and category', () => {
  const view = archiveMessagesView({ ...range, servers: ['paz-opr01'], files: 1, decoded: 1, withoutIcd: 0, lines: [{
    server: 'paz-opr01', port: 5100, sensor: 'paz-opr01:5100', categoryId: 'c', categoryName: 'Radar', icdId: 'v1', opcode: 1,
    name: 'Status', messages: 4, counts: [4] }] });
  assert.equal(view.lines[0].groupLabel, 'paz-opr01 [5100] · Radar');
  assert.equal(serverOfSensor('paz-opr01:5100'), 'paz-opr01');
});
