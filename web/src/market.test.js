import { test } from 'node:test'
import assert from 'node:assert/strict'
import { yuanToFen, orderKey, clearOrderKey, formatTime } from './market.js'
test('money converts decimal text to integer fen without floating point drift', () => {
  assert.equal(yuanToFen('0.29'), 29); assert.equal(yuanToFen('1234.5'), 123450); assert.equal(yuanToFen('1000000.00'), 100000000)
  for (const value of ['0', '-1', '1.001', 'NaN', '1e2', '1000000.01', '']) assert.throws(() => yuanToFen(value))
})
test('order key survives network retries and is isolated by account and listing', () => {
  const values = new Map(); const storage = {getItem: key => values.get(key), setItem: (key, value) => values.set(key, value), removeItem: key => values.delete(key)}
  const key = orderKey(storage, 'a', 'phone')
  assert.equal(orderKey(storage, 'a', 'phone'), key)
  assert.notEqual(orderKey(storage, 'b', 'phone'), key); assert.notEqual(orderKey(storage, 'a', 'laptop'), key)
  clearOrderKey(storage, 'a', 'phone'); assert.notEqual(orderKey(storage, 'a', 'phone'), key)
})
test('formatTime handles empty/invalid inputs and formats timezone ISO strings locally', () => {
  for (const empty of [null, undefined, '', 'not-a-date']) assert.equal(formatTime(empty), '')
  const utc = formatTime('2026-12-07T11:25:13Z')
  const offset = formatTime('2026-12-07T19:25:13+08:00')
  assert.match(utc, /^\d{4}\/\d{2}\/\d{2} \d{2}:\d{2}$/)
  assert.equal(utc, offset)
  const midnight = formatTime(new Date(2026, 11, 7, 0, 5, 0).toISOString())
  assert.ok(midnight.endsWith(' 00:05'), `expected 00:05, got ${midnight}`)
})
