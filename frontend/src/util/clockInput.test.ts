// Run with `npm test`.
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { readTime, typeDigit } from './clockInput.js';

test('typeDigit: two digits make the value, then move on', () => {
  assert.deepEqual(typeDigit('', 1, 23), { value: 1, buffer: '1', advance: false });
  assert.deepEqual(typeDigit('1', 4, 23), { value: 14, buffer: '14', advance: true });
});

test('typeDigit: a digit that cannot start two digits moves on at once', () => {
  assert.deepEqual(typeDigit('', 3, 23), { value: 3, buffer: '3', advance: true });
  assert.deepEqual(typeDigit('', 7, 59), { value: 7, buffer: '7', advance: true });
  assert.deepEqual(typeDigit('', 5, 59), { value: 5, buffer: '5', advance: false });
});

test('typeDigit: a second digit that does not fit starts over', () => {
  assert.deepEqual(typeDigit('2', 5, 23), { value: 5, buffer: '5', advance: true });
});

test('readTime: hours and minutes, with optional seconds', () => {
  assert.deepEqual(readTime('14:30'), { hour: 14, minute: 30, second: 0 });
  assert.deepEqual(readTime(' 9.05.07 '), { hour: 9, minute: 5, second: 7 });
  assert.equal(readTime('24:00'), null);
  assert.equal(readTime('12'), null);
});
