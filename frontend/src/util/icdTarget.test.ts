// Run with `npm test`.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { Category, IcdSummary } from '../api/types';
import { effectiveIcdId, icdDefaultTarget } from './icdTarget.js';

const CATEGORIES = new Map<string, Category>([
  ['radar', { id: 'radar', name: 'Radar', mode: 'UDP_SERVER', createdAtMs: 0, icdId: 'radar-v1' }],
  ['plain', { id: 'plain', name: 'Plain', mode: 'UDP_SERVER', createdAtMs: 0, icdId: null }],
]);

function icd(id: string, defaultHost: string | null, defaultPort: number | null): IcdSummary {
  return { id, name: id, source: 'JSON', messageCount: 1, usedBy: [], recordCount: 0,
    settings: { icdId: id, defaultHost, defaultPort, keepAliveOpcodes: [], trackOpcode: null, trackIdPath: null } };
}

const ICDS = [icd('radar-v1', '10.0.0.5', 5100), icd('sensor-v1', '10.0.0.7', 6000), icd('bare-v1', null, null)];

test('a record\'s own ICD overrides its category\'s', () => {
  assert.equal(effectiveIcdId({ icdId: null, categoryId: 'radar' }, CATEGORIES), 'radar-v1');
  assert.equal(effectiveIcdId({ icdId: 'sensor-v1', categoryId: 'radar' }, CATEGORIES), 'sensor-v1');
  assert.equal(effectiveIcdId({ icdId: null, categoryId: 'plain' }, CATEGORIES), null);
});

test('the default target comes from the ICD settings', () => {
  assert.deepEqual(icdDefaultTarget({ icdId: null, categoryId: 'radar' }, 'UDP_SERVER', CATEGORIES, ICDS), { host: '10.0.0.5', port: 5100 });
  assert.deepEqual(icdDefaultTarget({ icdId: 'sensor-v1', categoryId: 'radar' }, 'TCP_SERVER', CATEGORIES, ICDS), { host: '10.0.0.7', port: 6000 });
  assert.deepEqual(icdDefaultTarget({ icdId: null, categoryId: 'radar' }, 'TCP_CLIENT', CATEGORIES, ICDS), { host: null, port: 5100 },
    'a TCP client only listens');
  assert.equal(icdDefaultTarget({ icdId: 'bare-v1', categoryId: 'radar' }, 'UDP_SERVER', CATEGORIES, ICDS), null, 'no default port');
  assert.equal(icdDefaultTarget({ icdId: null, categoryId: 'plain' }, 'UDP_SERVER', CATEGORIES, ICDS), null, 'no ICD');
});
