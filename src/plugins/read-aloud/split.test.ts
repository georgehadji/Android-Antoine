import assert from 'node:assert/strict'
import test from 'node:test'
import {splitText} from './split.js'

test('short text is one piece, with its whitespace tidied', () => {
  assert.deepEqual(splitText('  Hello   there.\n\n  How are you?  ', 100), ['Hello there. How are you?'])
})

test('pieces end at sentence ends and line breaks, packed up to max', () => {
  assert.deepEqual(splitText('One. Two! Three? Four.', 10), ['One. Two!', 'Three?', 'Four.'])
  assert.deepEqual(splitText('“Quoted.” Next one.', 10), ['“Quoted.”', 'Next one.'])
  assert.deepEqual(splitText('line one\nline two', 9), ['line one.', 'line two'])
})

test('a line with no closing punctuation gets a full stop, so the voice pauses', () => {
  assert.deepEqual(splitText('Intro\r\nToday we look,\nthen we go.\nDone', 100), ['Intro. Today we look, then we go. Done'])
})

test('a hard cut never splits an emoji in half', () => {
  assert.deepEqual(splitText('a😀😀', 2), ['a', '😀', '😀'])
})

test('a sentence longer than max is cut at its last space, or mid-word with none', () => {
  assert.deepEqual(splitText('aaa bbb ccc ddd', 8), ['aaa bbb', 'ccc ddd'])
  assert.deepEqual(splitText('abcdefghij', 4), ['abcd', 'efgh', 'ij'])
})

test('no piece is longer than max or empty', () => {
  const text = 'word '.repeat(5000) + 'End. ' + 'x'.repeat(250)
  const pieces = splitText(text, 100)
  assert.ok(pieces.every(piece => piece.length > 0 && piece.length <= 100))
  assert.equal(pieces.join(' ').replace(/\s+/g, ''), text.replace(/\s+/g, ''))
})

test('blank text gives no pieces', () => {
  assert.deepEqual(splitText(' \n\t ', 100), [])
})
