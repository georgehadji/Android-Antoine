import assert from 'node:assert/strict'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import test from 'node:test'
import {discardInfoJson, saveInfoJson, sweepStaleInfoFiles} from './info-files.js'

test('saveInfoJson writes the json and discardInfoJson removes it', async () => {
  const file = await saveInfoJson('{"title":"x"}')
  assert.equal(fs.readFileSync(file, 'utf8'), '{"title":"x"}')
  await discardInfoJson(file)
  assert.equal(fs.existsSync(file), false)
})

test('sweepStaleInfoFiles removes only old antoine info files', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'antoine-sweep-'))
  const old = path.join(dir, 'antoine-info-1-2.json')
  const fresh = path.join(dir, 'antoine-info-3-4.json')
  const legacy = path.join(dir, 'yoinks-info-5-6.json') // left by the app's old name
  const other = path.join(dir, 'notes.json')
  for (const file of [old, fresh, legacy, other]) fs.writeFileSync(file, '{}')
  const twoDaysAgo = new Date(Date.now() - 2 * 24 * 60 * 60 * 1000)
  for (const file of [old, legacy, other]) fs.utimesSync(file, twoDaysAgo, twoDaysAgo)

  await sweepStaleInfoFiles(dir)

  assert.deepEqual(fs.readdirSync(dir).sort(), ['antoine-info-3-4.json', 'notes.json'])
  fs.rmSync(dir, {recursive: true, force: true})
})
