import React from 'react'
import os from 'node:os'
import path from 'node:path'
import {createRequire} from 'node:module'
import {render} from 'ink'
import {App, type Outcome} from './app.js'
import {captureFrames} from './lib/click-map.js'
import {parseArgs} from './lib/args.js'
import {runHeadless} from './lib/headless.js'
import {ACTIONS} from './plugins/index.js'

// read at runtime from the shipped package.json so npm version bumps
// can't drift from a hardcoded constant
const VERSION: string = createRequire(import.meta.url)('../package.json').version

const HELP = `
  antoine — download any video. paste. pick. done.

  Usage
    $ antoine [url]
    $ antoine --best|--mp3 <url>     (no picker — prints the saved file path)

  Examples
    $ antoine https://youtu.be/dQw4w9WgXcQ
    $ antoine https://x.com/user/status/123456
    $ antoine                 (prompts for a url)
    $ antoine --mp3 -o ~/Music https://youtu.be/dQw4w9WgXcQ
    $ antoine --best --playlist https://www.youtube.com/playlist?list=…
    $ antoine --mp3 --clip 1:20-2:05 https://youtu.be/dQw4w9WgXcQ

  Options
    --best          download the best quality as mp4, then exit
    --mp3           download audio only as mp3, then exit
    --playlist      with --best/--mp3: every video of a playlist link
    --clip <a-b>    with --best/--mp3: only the part from a to b, like 1:20-2:05
    --better        with --transcribe: a bigger speech model, better for songs
                    and languages other than English (514 MB on first use)
                    (1:20- runs to the end, -2:05 starts at the beginning)
${ACTIONS.map(({id, help}) => {
  const [first, ...rest] = help.split('\n')
  return [`    ${`--${id}`.padEnd(16)}with --best/--mp3: ${first}`, ...rest.map(line => `${' '.repeat(20)}${line}`)].join('\n')
}).join('\n')}
    -o, --output <folder>  where to save (default ~/Downloads)
    --theme <mode>  use auto, light, or dark for this run
    -h, --help      show this help
    -v, --version   show version

  Powered by yt-dlp — YouTube, X, Instagram, Threads, TikTok & 1800+ sites.
  Set ANTOINE_DEBUG=1 to log yt-dlp's output to ~/.antoine/debug.log.
`

const args = parseArgs(
  process.argv.slice(2),
  ACTIONS.map(action => action.id),
)

if (args.error) {
  console.error(`antoine: ${args.error}\nTry “antoine --help” for usage.`)
  process.exit(1)
}

if (args.help) {
  console.log(HELP)
  process.exit(0)
}

if (args.version) {
  console.log(VERSION)
  process.exit(0)
}

const outDir = path.resolve(args.outDir ?? path.join(os.homedir(), 'Downloads'))

if (args.best || args.mp3) {
  // scriptable mode: stdout carries only the saved paths, everything else goes to stderr
  const controller = new AbortController()
  // TERM/HUP end Node without running 'exit' handlers; abort instead so partials are removed
  for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP'] as const) process.once(signal, () => controller.abort())
  const io = {out: (line: string) => console.log(line), err: (text: string) => process.stderr.write(text), isTTY: Boolean(process.stderr.isTTY)}
  process.exit(
    await runHeadless(
      {url: args.initialUrl!, audio: Boolean(args.mp3), playlist: Boolean(args.playlist), actions: args.actions, outDir, ...(args.clip ? {clip: args.clip} : {}), ...(args.better ? {better: true} : {})},
      io,
      controller.signal,
    ),
  )
}

const initialUrl = args.initialUrl
const initialThemeMode = args.themeMode ?? 'auto'

const isTTY = Boolean(process.stdout.isTTY)

const enterAltScreen = () => process.stdout.write('\x1b[?1049h\x1b[H')
// also switch mouse tracking off — a crash can skip React effect cleanup
const leaveAltScreen = () => process.stdout.write('\x1b[?1006l\x1b[?1000l\x1b[?1049l')

if (isTTY) {
  enterAltScreen()
  process.on('exit', leaveAltScreen)
  // restore the terminal BEFORE a crash prints, or the stack trace is
  // wiped along with the alternate screen and the app looks like it
  // silently quit
  for (const event of ['uncaughtException', 'unhandledRejection'] as const) {
    process.on(event, (error: unknown) => {
      leaveAltScreen()
      console.error(error)
      process.exit(1)
    })
  }
  // the default action for these skips the exit handlers, leaving the terminal in the alt screen
  for (const signal of ['SIGTERM', 'SIGHUP'] as const) {
    process.on(signal, () => process.exit(128 + os.constants.signals[signal])) // 143 / 129
  }
}

let outcome: Outcome = {}
const {waitUntilExit} = render(
  <App
    initialUrl={initialUrl}
    initialThemeMode={initialThemeMode}
    outDir={outDir}
    onOutcome={result => (outcome = result)}
  />,
  // keep a copy of every frame so clicks can be hit-tested against it
  {stdout: captureFrames(process.stdout)},
)

await waitUntilExit()

if (isTTY) leaveAltScreen()
if (outcome.filepath) {
  console.log(`✓ saved → ${outcome.filepath}`)
}
