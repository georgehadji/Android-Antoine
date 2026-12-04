import assert from 'node:assert/strict'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'

// history.ts reads the home directory when it loads, so point that at a scratch home first
const home = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-history-'))
process.env.HOME = home
process.env.USERPROFILE = home
const file = path.join(home, '.config', 'antoine', 'history.json')
const {addToHistory, loadHistory} = await import('./history.js')

test.after(() => fs.rmSync(home, {recursive: true, force: true}))

const write = (text: string) => {
  fs.mkdirSync(path.dirname(file), {recursive: true})
  fs.writeFileSync(file, text)
}

test('no history file means an empty history', () => {
  fs.rmSync(file, {force: true})
  assert.deepEqual(loadHistory(), [])
})

test('a history file saved with a byte-order mark still loads, and adding keeps its entries', () => {
  write(`\uFEFF${JSON.stringify(['https://a.example/1', 'https://a.example/2'])}`)
  assert.deepEqual(loadHistory(), ['https://a.example/1', 'https://a.example/2'])
  assert.deepEqual(addToHistory('https://a.example/3'), ['https://a.example/3', 'https://a.example/1', 'https://a.example/2'])
  assert.deepEqual(JSON.parse(fs.readFileSync(file, 'utf8')), ['https://a.example/3', 'https://a.example/1', 'https://a.example/2'])
})

test('a history file without a byte-order mark loads as before', () => {
  write(JSON.stringify(['https://a.example/1']))
  assert.deepEqual(loadHistory(), ['https://a.example/1'])
})
