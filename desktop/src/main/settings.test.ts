import assert from 'node:assert/strict'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import {hasMica, loadSettings, parseSettings, saveSettings, usableAccent} from './settings.js'

test('parseSettings keeps valid values and drops the rest', () => {
  const folder = path.resolve('somewhere')
  assert.deepEqual(parseSettings({theme: 'dark', outDir: folder}), {theme: 'dark', outDir: folder})
  assert.deepEqual(parseSettings({theme: 'purple', outDir: 'relative/dir'}), {theme: 'system'})
  assert.deepEqual(parseSettings(null), {theme: 'system'})
  assert.deepEqual(parseSettings('nonsense'), {theme: 'system'})
  // the browser name becomes a yt-dlp argument, so only a known one survives
  assert.deepEqual(parseSettings({cookiesFrom: 'firefox'}), {theme: 'system', cookiesFrom: 'firefox'})
  assert.deepEqual(parseSettings({cookiesFrom: '--exec=calc'}), {theme: 'system'})
  // only a real true turns the bigger model on
  assert.deepEqual(parseSettings({betterTranscription: true}), {theme: 'system', betterTranscription: true})
  assert.deepEqual(parseSettings({betterTranscription: 'yes'}), {theme: 'system'})
})

test('settings survive a save and load, and a missing file gives the defaults', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-settings-'))
  const file = path.join(dir, 'nested', 'settings.json')
  assert.deepEqual(loadSettings(file), {theme: 'system'})
  saveSettings(file, {theme: 'light', outDir: dir})
  assert.deepEqual(loadSettings(file), {theme: 'light', outDir: dir})
  fs.writeFileSync(file, `\uFEFF${JSON.stringify({theme: 'dark'})}`) // as PowerShell 5.1 writes it
  assert.deepEqual(loadSettings(file), {theme: 'dark'})
  fs.rmSync(dir, {recursive: true, force: true})
})

test('a save that fails says so, and leaves the saved settings as they were', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-settings-'))
  const file = path.join(dir, 'settings.json')
  saveSettings(file, {theme: 'dark'})
  fs.mkdirSync(`${file}.tmp`) // the temp name is taken, so the write fails
  assert.throws(() => saveSettings(file, {theme: 'light', cookiesFrom: 'firefox'}))
  assert.deepEqual(loadSettings(file), {theme: 'dark'})
  fs.rmSync(dir, {recursive: true, force: true})
})

test('usableAccent keeps only accents that white text can sit on', () => {
  assert.equal(usableAccent('0078d4ff'), '#0078d4') // Windows' default blue, 4.53:1
  assert.equal(usableAccent('8E8CD8FF'), undefined) // light lavender
  assert.equal(usableAccent('ffb900ff'), undefined) // yellow
  assert.equal(usableAccent('not a colour'), undefined)
})

test('hasMica only on Windows 11 22H2 and later', () => {
  assert.equal(hasMica('win32', '10.0.22621'), true)
  assert.equal(hasMica('win32', '10.0.26300'), true)
  assert.equal(hasMica('win32', '10.0.19045'), false)
  assert.equal(hasMica('darwin', '24.0.0'), false)
})
