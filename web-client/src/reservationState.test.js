import { test } from 'node:test'
import assert from 'node:assert/strict'
import process from 'node:process'
import { canStart, hourlySlots, isActive, overlaps, parseLocal, validateInterval } from './reservationState.js'

process.env.TZ = 'Europe/Bucharest'
const instant = Date.parse
const booking = { status: 'CREATED', startTime: '2026-12-10T09:00:00Z', endTime: '2026-12-10T10:00:00Z' }
const start = instant(booking.startTime)
const end = instant(booking.endTime)

test('allows adjoining slots and detects overlapping or enclosing intervals', () => {
  assert.equal(overlaps([booking], start - 1000, start), false)
  assert.equal(overlaps([booking], end, end + 1000), false)
  assert.equal(overlaps([booking], start, end), true)
  assert.equal(overlaps([booking], start - 1000, end + 1000), true)
})

test('rejects invalid intervals, earlier starts, reversed dates and conflicts', () => {
  assert.match(validateInterval(NaN, end, [], start - 1000), /valide/)
  assert.match(validateInterval(start, end, [], start), /viitor/)
  assert.match(validateInterval(end, start, [], start - 1000), /sfârșit/)
  assert.match(validateInterval(start, end, [booking], start - 1000), /suprapune/)
  assert.equal(validateInterval(end, end + 1000, [booking], start - 1000), '')
})

test('keeps the Core status when moving an ended booking into history', () => {
  assert.equal(isActive(booking, end - 1), true)
  assert.equal(isActive(booking, end), false)
  assert.equal(isActive({ ...booking, status: 'CANCELLED' }, start - 1), false)
  assert.equal(isActive({ ...booking, status: 'NO_SHOW' }, start - 1), false)
  assert.equal(isActive({ ...booking, status: 'STARTED' }, start), true)
})

test('enables starting only inside the slot and for a CREATED booking', () => {
  assert.equal(canStart(booking, start - 1), false)
  assert.equal(canStart(booking, start), true)
  assert.equal(canStart(booking, end - 1), true)
  assert.equal(canStart(booking, end), false)
  assert.equal(canStart({ ...booking, status: 'NO_SHOW' }, start), false)
})

test('preserves actual hourly instants on spring and autumn clock changes', () => {
  assert.equal(hourlySlots('2026-03-29').length, 23)
  assert.equal(hourlySlots('2026-10-25').length, 25)
  assert.equal(Number.isNaN(parseLocal('2026-03-29T03:30')), true)
  assert.equal(parseLocal('2026-12-10T11:00'), start)
})
