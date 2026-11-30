// Run with `npm test`.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { badOpcodes, configOf, draftFromSaved, EMPTY_DRAFT, guessHeader, parseOpcode } from './icdSources.js';

test('parseOpcode reads hex and decimal', () => {
  assert.equal(parseOpcode('0x1F'), 31);
  assert.equal(parseOpcode(' 17 '), 17);
  assert.equal(parseOpcode('1F'), null);
  assert.equal(parseOpcode('-1'), null);
});

test('badOpcodes flags invalid and repeated opcodes', () => {
  assert.deepEqual([...badOpcodes({ A: '0x01', B: '1', C: 'x', D: '', E: '2' })].sort(), ['A', 'B', 'C']);
});

test('guessHeader picks a @BinaryData class named like header', () => {
  const one = (name: string, binaryData = true) => ({ name, isEnum: false, binaryData, description: null, fields: [] });
  assert.equal(guessHeader([one('Msg'), one('GwHeader')]), 'GwHeader');
  assert.equal(guessHeader([one('Header', false)]), '');
});

test('configOf writes the messages in opcode order and leaves out the header and empty opcodes', () => {
  const config = configOf({ ...EMPTY_DRAFT, id: ' gw ', name: 'GW', headerClass: 'Header', opcodeField: 'msgType', lengthField: '',
    opcodes: { Second: '0x02', First: '1', Header: '9', Unused: '' }, messageExtra: { First: { name: 'Hello' } } });
  assert.equal(config.id, 'gw');
  assert.deepEqual(config.header, { class: 'Header', opcodeField: 'msgType', lengthIncludesHeader: true });
  assert.deepEqual(config.messages, [{ opcode: '1', class: 'First', name: 'Hello' }, { opcode: '0x02', class: 'Second' }]);
});

test('draftFromSaved keeps a saved ICD\'s choices for the classes the jar still has', () => {
  const saved = {
    format: 'annotations', id: 'gw-v1', name: 'GW v1', description: 'kept', classes: {},
    header: { class: 'Header', opcodeField: 'msgType', lengthField: 'msgLength', lengthIncludesHeader: false, lengthUnit: 'WORDS' },
    messages: [{ opcode: '0x01', class: 'Msg', name: 'Status' }, { opcode: '0x02', class: 'Gone' }],
  };
  const { draft, missing } = draftFromSaved(saved, ['Header', 'Msg']);
  assert.deepEqual(missing, ['Gone']);
  assert.deepEqual(draft.opcodes, { Msg: '0x01' });
  assert.equal(draft.lengthIncludesHeader, false);
  assert.deepEqual(draft.extra, { description: 'kept' });
  assert.deepEqual(configOf(draft).header, { lengthUnit: 'WORDS', class: 'Header', opcodeField: 'msgType', lengthIncludesHeader: false,
    lengthField: 'msgLength' });
  assert.deepEqual(configOf(draft).messages, [{ opcode: '0x01', class: 'Msg', name: 'Status' }]);
});
