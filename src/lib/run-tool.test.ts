import assert from 'node:assert/strict'
import test from 'node:test'
import {runTool} from './run-tool.js'

test('a character split across two chunks of output stays whole in the error', async () => {
  // "Ω" is two bytes in UTF-8; the tool writes them apart, with a pause between
  const script = "process.stderr.write(Buffer.from([0xce])); setTimeout(() => { process.stderr.write(Buffer.from([0xa9, 0x0a])); process.exit(1) }, 50)"
  await assert.rejects(runTool(process.execPath, ['-e', script]), {message: 'Ω'})
})
