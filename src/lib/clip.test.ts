import assert from 'node:assert/strict'
import test from 'node:test'
import {clipLabel, isClip, parseClip, parseTime, type Clip} from './clip.js'
import {fixture} from './fixture-for-test.js'

const cases = fixture<{
  parseTime: {text: string; seconds: number | null}[]
  parseClip: {name: string; from: string; to: string; duration?: number; clip?: Clip | null; message?: string}[]
  clipLabel: {clip: Clip; label: string}[]
  isClip: {value: unknown; ok: boolean}[]
}>('clip.json')

test('times are seconds, minutes:seconds or hours:minutes:seconds', () => {
  for (const {text, seconds} of cases.parseTime) assert.equal(parseTime(text) ?? null, seconds, text)
})

// a clip runs from start to end; one that can’t be cut says why
for (const c of cases.parseClip) {
  test(`a clip: ${c.name}`, () => {
    assert.deepEqual(parseClip(c.from, c.to, c.duration) ?? null, c.message ? {error: c.message} : c.clip)
  })
}

test('a clip’s label fits a Windows file name', () => {
  for (const {clip, label} of cases.clipLabel) assert.equal(clipLabel(clip), label)
})

test('only a clip whose numbers make sense comes in from outside', () => {
  for (const {value, ok} of cases.isClip) assert.equal(isClip(value), ok, JSON.stringify(value))
  assert.equal(isClip({start: Number.NaN}), false) // JSON has no NaN
})
