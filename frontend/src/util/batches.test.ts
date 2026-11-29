import assert from 'node:assert/strict';
import { test } from 'node:test';
import { batchOf, duplicatesInBatches, spreadPorts } from './batches.js';

const udp = (host: string, port: number) => ({ mode: 'UDP_SERVER' as const, host, port });
const listen = (port: number) => ({ mode: 'TCP_CLIENT' as const, host: null, port });

test('batches are consecutive groups of the size', () => {
  assert.deepEqual([0, 1, 2, 3, 4].map((index) => batchOf(index, 2)), [0, 0, 1, 1, 2]);
  assert.equal(batchOf(3, 0), 3, 'a size below 1 counts as 1');
});

test('a target may repeat across batches but not inside one', () => {
  const targets = [udp('h', 5000), udp('h', 5000), udp('h', 5000), udp('H ', 5000)];
  assert.deepEqual([...duplicatesInBatches(targets, 2)], [0, 1, 2, 3]);
  assert.deepEqual([...duplicatesInBatches(targets, 1)], []);
  assert.deepEqual([...duplicatesInBatches([udp('h', 5000), udp('', 5000)], 2)], [], 'incomplete targets do not count');
});

test('spreading moves repeated targets to the next free port of their batch', () => {
  const spread = spreadPorts([udp('h', 5000), udp('h', 5000), udp('h', 5001), udp('g', 5000), udp('h', 5000), udp('h', 5000)], 4);
  assert.deepEqual(spread.map((target) => target.port), [5000, 5001, 5002, 5000, 5000, 5001], 'the second batch starts over');
  assert.deepEqual(spreadPorts([listen(7000), listen(7000)], 2).map((target) => target.port), [7000, 7001]);
});

test('spreading keeps unchanged rows as they are', () => {
  const first = { ...udp('h', 5000), id: 'a' };
  const spread = spreadPorts([first, { ...udp('h', 5000), id: 'b' }], 2);
  assert.equal(spread[0], first);
  assert.equal(spread[1].id, 'b');
});
