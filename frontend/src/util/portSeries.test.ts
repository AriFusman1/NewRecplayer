// Run with `npm test`.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { CaptureSummary, Endpoint } from '../api/types';
import { MAX_BARS, portSeries } from './portSeries.js';

const START = 1_000_000_000;

function endpoint(port: number, binFrom: number, counts: number[], protocol: 'UDP' | 'TCP' = 'UDP'): Endpoint {
  return { protocol, role: 'dst', port, packets: 0, bytes: 0, ips: [], binFrom, counts };
}

function summary(endpoints: Endpoint[], bins = 10): CaptureSummary {
  return { startUs: START, endUs: START + bins * 1000, binUs: 1000, endpoints, timeline: new Array(bins).fill(0) } as unknown as CaptureSummary;
}

test('each port gets its own packets, cut to the record range', () => {
  const record = { ports: [5000, 5001], startUs: START + 2000, endUs: START + 5999 };
  const series = portSeries(summary([endpoint(5000, 0, [9, 9, 1, 2, 3, 4, 9]), endpoint(5001, 4, [7, 8])]), record, 'UDP_SERVER');

  assert.deepEqual(series, [
    { port: 5000, packets: 10, bars: [1, 2, 3, 4] },
    { port: 5001, packets: 15, bars: [0, 0, 7, 8] },
  ]);
});

test('only the side the mode plays is counted', () => {
  const record = { ports: [5000, 5001], startUs: START, endUs: START + 999 };
  const series = portSeries(summary([endpoint(5000, 0, [4], 'TCP'), endpoint(5001, 0, [6])]), record, 'UDP_SERVER');

  assert.deepEqual(series.map((one) => one.packets), [0, 6], 'the TCP endpoint does not belong to a UDP server record');
});

test('long ranges are merged down to the bar limit', () => {
  const bins = MAX_BARS * 3;
  const record = { ports: [5000, 5001], startUs: START, endUs: START + bins * 1000 - 1 };
  const series = portSeries(summary([endpoint(5000, 0, new Array(bins).fill(1))], bins), record, 'UDP_SERVER');

  assert.equal(series[0].bars.length, MAX_BARS);
  assert.ok(series[0].bars.every((count) => count === 3));
  assert.equal(series[0].packets, bins);
});
