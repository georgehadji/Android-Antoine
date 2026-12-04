import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import test from 'node:test'
import {INVOKE, SEND} from './channels.js'

// index.ts and the preload need Electron to load, so their wiring is checked in their source
const source = (file: string) => readFileSync(new URL(file, import.meta.url), 'utf8')
const main = source('./index.ts')
const preload = source('../preload/index.ts')

test('every channel the window invokes has exactly one handler in main', () => {
  for (const key of Object.keys(INVOKE)) {
    assert.equal(main.split(`handle(INVOKE.${key},`).length - 1, 1, `INVOKE.${key} in main`)
    assert.match(preload, new RegExp(`INVOKE\\.${key}\\b`), `INVOKE.${key} in preload`)
  }
})

test('every channel the window sends to has exactly one listener in main', () => {
  for (const key of Object.keys(SEND)) {
    assert.equal(main.split(`listen(SEND.${key},`).length - 1, 1, `SEND.${key} in main`)
    assert.match(preload, new RegExp(`SEND\\.${key}\\b`), `SEND.${key} in preload`)
  }
})

test('no channel name is written out by hand outside channels.ts', () => {
  for (const [name, text] of [['main', main], ['preload', preload]]) {
    assert.doesNotMatch(text, /['"`]antoine:/, name)
  }
})

test('channel names are distinct within each direction', () => {
  for (const group of [INVOKE, SEND]) {
    const names = Object.values(group)
    assert.equal(new Set(names).size, names.length)
  }
})
