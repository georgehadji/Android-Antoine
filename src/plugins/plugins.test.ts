import assert from 'node:assert/strict'
import test from 'node:test'
import {ACTIONS, PLUGINS, pluginChoices} from './index.js'

// What every registered plugin must satisfy, so a new one cannot break the CLI or the window.

// the CLI's own flags; an action id becomes `--<id>`, so it must not shadow one
const CORE_FLAGS = ['best', 'mp3', 'playlist', 'clip', 'better', 'output', 'theme', 'help', 'version']

test('action ids are unique, lower-case, and leave the core flags alone', () => {
  const ids = ACTIONS.map(action => action.id)
  assert.equal(new Set(ids).size, ids.length, `duplicate id in ${ids.join(', ')}`)
  for (const id of ids) {
    assert.match(id, /^[a-z][a-z0-9-]*$/, id)
    assert.ok(!CORE_FLAGS.includes(id), `--${id} is a core flag`)
  }
})

test('every action has a label, an icon and help text', () => {
  for (const action of ACTIONS) {
    assert.ok(action.label && action.icon && action.help, action.id)
  }
})

test('a plugin’s choices survive a video with nothing known about it', () => {
  const bare = {title: 'A video'}
  for (const plugin of PLUGINS) assert.doesNotThrow(() => plugin.choices?.(bare))
  assert.deepEqual(pluginChoices(bare), [])
})
