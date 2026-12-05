import assert from 'node:assert/strict'
import os from 'node:os'
import test from 'node:test'
import {parseArgs} from './args.js'
import {isThemeMode, nextThemeMode} from '../theme-mode.js'
import {themeFor} from '../theme.js'

test('-o ~/Music means the home folder even when the shell passed ~ through (cmd, PowerShell 5.1, --output=~)', () => {
  assert.equal(parseArgs(['-o', '~/Music']).outDir, `${os.homedir()}/Music`)
  assert.equal(parseArgs(['--output=~\\Music']).outDir, `${os.homedir()}\\Music`)
  assert.equal(parseArgs(['-o', '~']).outDir, os.homedir())
  // only a leading ~ on its own is the home folder
  assert.equal(parseArgs(['-o', '~bob/x']).outDir, '~bob/x')
  assert.equal(parseArgs(['-o', 'a~/b']).outDir, 'a~/b')
})

test('parses a url and a spaced theme option without confusing the value for the url', () => {
  assert.deepEqual(parseArgs(['--theme', 'light', 'https://example.com/video']), {
    help: false,
    version: false,
    actions: [],
    themeMode: 'light',
    initialUrl: 'https://example.com/video',
  })
})

test('parses an equals-style theme option after the url', () => {
  assert.deepEqual(parseArgs(['https://example.com/video', '--theme=dark']), {
    help: false,
    version: false,
    actions: [],
    themeMode: 'dark',
    initialUrl: 'https://example.com/video',
  })
})

test('parses scriptable flags and the output folder', () => {
  const url = 'https://example.com/v'
  assert.deepEqual(parseArgs(['--best', '-o', 'out', url]), {
    help: false,
    version: false,
    actions: [],
    best: true,
    outDir: 'out',
    initialUrl: url,
  })
  assert.deepEqual(parseArgs([url, '--mp3', '--playlist', '--output=songs']), {
    help: false,
    version: false,
    actions: [],
    mp3: true,
    playlist: true,
    outDir: 'songs',
    initialUrl: url,
  })
})

test('rejects flag combinations that cannot work', () => {
  const url = 'https://example.com/v'
  assert.match(parseArgs(['--best', '--mp3', url]).error ?? '', /not both/)
  assert.match(parseArgs(['--best']).error ?? '', /need a url/)
  assert.match(parseArgs(['--playlist', url]).error ?? '', /needs --best or --mp3/)
  // a plugin's action is a flag only when the plugin is registered
  const actions = ['transcribe', 'translate']
  assert.match(parseArgs(['--transcribe', url], actions).error ?? '', /--transcribe needs --best or --mp3/)
  assert.deepEqual(parseArgs(['--mp3', '--transcribe', '--translate', '--transcribe', url], actions).actions, ['transcribe', 'translate'])
  assert.match(parseArgs(['--mp3', '--transcribe', url]).error ?? '', /unknown option/)
  assert.match(parseArgs(['-o']).error ?? '', /needs a folder/)
  assert.match(parseArgs(['--output=']).error ?? '', /needs a folder/)
})

test('rejects a command-line url that is not http(s)', () => {
  assert.match(parseArgs(['not-a-link']).error ?? '', /doesn’t look like a link/)
  assert.match(parseArgs(['file:///etc/passwd']).error ?? '', /doesn’t look like a link/)
})

test('rejects missing, invalid, and unknown options', () => {
  assert.match(parseArgs(['--theme']).error ?? '', /needs a value/)
  assert.match(parseArgs(['--theme', 'sepia']).error ?? '', /unknown theme/)
  assert.match(parseArgs(['--wat']).error ?? '', /unknown option/)
  assert.match(parseArgs(['one', 'two']).error ?? '', /single url/)
})

test('recognizes only supported modes and cycles through all of them', () => {
  assert.equal(isThemeMode('auto'), true)
  assert.equal(isThemeMode('light'), true)
  assert.equal(isThemeMode('dark'), true)
  assert.equal(isThemeMode('sepia'), false)
  assert.equal(nextThemeMode('auto'), 'light')
  assert.equal(nextThemeMode('light'), 'dark')
  assert.equal(nextThemeMode('dark'), 'auto')
})

test('auto delegates to terminal colors while forced modes own the full surface', () => {
  assert.deepEqual(themeFor('auto'), {
    mode: 'auto',
    primary: undefined,
    gray: undefined,
    dark: undefined,
    background: undefined,
    dimSecondary: true,
    inverseButton: true,
  })

  assert.equal(themeFor('light').background, '#ffffff')
  assert.equal(themeFor('light').primary, '#18181b')
  assert.equal(themeFor('dark').background, '#18181b')
  assert.equal(themeFor('dark').primary, '#ffffff')
})

test('--clip takes a start and end, either side open, with --best or --mp3 only', () => {
  const url = 'https://example.com/v'
  assert.deepEqual(parseArgs(['--mp3', '--clip', '1:20-2:05', url]).clip, {start: 80, end: 125})
  assert.deepEqual(parseArgs(['--best', '--clip=1:20-', url]).clip, {start: 80})
  assert.deepEqual(parseArgs(['--best', '--clip', '-0:30', url]).clip, {start: 0, end: 30})
  assert.match(parseArgs(['--best', '--clip', '2:05-1:20', url]).error ?? '', /--clip needs a start and end.*after the start/)
  assert.match(parseArgs(['--best', '--clip', '1:20', url]).error ?? '', /--clip needs a start and end/)
  assert.match(parseArgs(['--best', '--clip', url]).error ?? '', /--clip needs a start and end/)
  assert.match(parseArgs(['--clip', '1:20-2:05', url]).error ?? '', /--clip needs --best or --mp3/)
  assert.match(parseArgs(['--best', '--playlist', '--clip', '0-5', url]).error ?? '', /not both/)
})

test('--better goes with a file action', () => {
  const url = 'https://example.com/v'
  assert.equal(parseArgs(['--mp3', '--transcribe', '--better', url], ['transcribe']).better, true)
  assert.match(parseArgs(['--mp3', '--better', url], ['transcribe']).error ?? '', /--better goes with an action/)
})
