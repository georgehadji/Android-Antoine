import assert from 'node:assert/strict'
import path from 'node:path'
import test from 'node:test'
import {clipPath, shortsFolder} from './names.js'

test('the shorts folder sits beside the video, named after it', () => {
  assert.equal(shortsFolder(path.join('out', 'Talk [id] 720p.mp4')), path.join('out', 'Talk [id] 720p shorts'))
})

test('clip names start with a two-digit index and keep a clean title', () => {
  assert.equal(clipPath('f', 3, 'The best moment'), path.join('f', '03 The best moment.mp4'))
  assert.equal(clipPath('f', 12, 'Why? "Because" a/b: c|d*'), path.join('f', '12 Why Because a b c d.mp4'))
  assert.equal(clipPath('f', 1, 'Tabs\tand\nlines  here'), path.join('f', '01 Tabs and lines here.mp4'))
})

test('trailing dots and spaces go, since Windows drops them', () => {
  assert.equal(clipPath('f', 1, 'Wait for it... '), path.join('f', '01 Wait for it.mp4'))
})

test('no title, or nothing left after cleaning, gives just the index', () => {
  assert.equal(clipPath('f', 1, undefined), path.join('f', '01.mp4'))
  assert.equal(clipPath('f', 2, ' ?*. '), path.join('f', '02.mp4'))
})

test('long titles are cut at a word, or by code point with no space', () => {
  const words = clipPath('f', 1, `${'word '.repeat(30)}end`)
  assert.ok(path.basename(words, '.mp4').length <= 83 && !words.includes('wor.mp4'))
  assert.match(path.basename(words), /^01 word( word)*\.mp4$/)
  const emoji = path.basename(clipPath('f', 1, '😀'.repeat(100)), '.mp4')
  assert.equal([...emoji].length, 83)
  assert.ok(!emoji.includes('�') && emoji.endsWith('😀'))
})

test('the same title twice still gives two names', () => {
  assert.notEqual(clipPath('f', 1, 'Same'), clipPath('f', 2, 'Same'))
})
