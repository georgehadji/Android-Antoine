import assert from 'node:assert/strict'
import test from 'node:test'
import {clipLabel, isClip, parseClip, parseTime} from './clip.js'

test('times are seconds, minutes:seconds or hours:minutes:seconds', () => {
  assert.equal(parseTime('80'), 80)
  assert.equal(parseTime(' 1:20 '), 80)
  assert.equal(parseTime('1:02:03'), 3723)
  assert.equal(parseTime('0:05.5'), 5.5)
  for (const bad of ['', '1:60', '1:2:3:4', 'abc', '-5', '1:', ':20', '1.5:00']) assert.equal(parseTime(bad), undefined, bad)
})

test('a clip runs from start to end; an empty side is the beginning or the end', () => {
  assert.equal(parseClip('', ''), undefined)
  assert.deepEqual(parseClip('1:20', '2:05'), {start: 80, end: 125})
  assert.deepEqual(parseClip('', '2:05'), {start: 0, end: 125})
  assert.deepEqual(parseClip('1:20', ''), {start: 80})
  // an end past the video's end is the end
  assert.deepEqual(parseClip('1:20', '9:00', 200), {start: 80})
  // whole seconds, as the file name shows them, so clips under a second apart never share a name
  assert.deepEqual(parseClip('1:20.2', '2:04.6'), {start: 80, end: 125})
  assert.deepEqual(parseClip('1:20.2', '1:20.4'), {error: 'The end must come after the start.'})
})

test('a clip that can’t be cut says why', () => {
  assert.match((parseClip('1:2x', '') as {error: string}).error, /isn’t a time/)
  assert.match((parseClip('', 'soon') as {error: string}).error, /isn’t a time/)
  assert.deepEqual(parseClip('2:05', '1:20'), {error: 'The end must come after the start.'})
  assert.deepEqual(parseClip('5:00', '', 200), {error: 'The video is only 3:20 long.'})
})

test('a clip’s label fits a Windows file name', () => {
  assert.equal(clipLabel({start: 80, end: 125}), 'clip 1m20s-2m05s')
  assert.equal(clipLabel({start: 0, end: 3723}), 'clip 0m00s-1h02m03s')
  assert.equal(clipLabel({start: 80}), 'clip 1m20s-end')
})

test('only a clip whose numbers make sense comes in from outside', () => {
  assert.ok(isClip({start: 80, end: 125}))
  assert.ok(isClip({start: 0}))
  for (const bad of [null, 'x', {}, {start: -1}, {start: 5, end: 5}, {start: Number.NaN}, {start: 1, end: '9'}]) assert.equal(isClip(bad), false)
})
