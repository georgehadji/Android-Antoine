import {spawn} from 'node:child_process'
import path from 'node:path'
import {debug} from './debug.js'

/** Run a tool to completion; each output line goes to `onLine`. Rejects with the tail of stderr. */
export function runTool(command: string, args: string[], onLine: (line: string) => void = () => {}, signal?: AbortSignal): Promise<void> {
  debug(`spawn ${command} ${args.join(' ')}`)
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, {signal, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe']})
    let tail = ''
    // one line buffer per stream, so a half line on one is never glued to the other's
    const lines = (keep: boolean) => {
      let buffer = ''
      return (text: string) => {
        if (keep) tail = (tail + text).slice(-2000)
        buffer += text
        const done = buffer.split(/\r?\n/)
        buffer = done.pop() ?? ''
        for (const line of done) onLine(line)
      }
    }
    // decoded per stream, so a character split across two chunks (a Greek file name in an error) stays whole
    child.stdout.setEncoding('utf8')
    child.stderr.setEncoding('utf8')
    child.stdout.on('data', lines(false))
    child.stderr.on('data', lines(true))
    child.on('error', reject)
    child.on('close', code => {
      debug(`${path.basename(command)} exit ${code}\n${tail}`)
      if (code === 0) resolve()
      else reject(new Error(tail.trim().split('\n').at(-1) || `${path.basename(command)} exited with code ${code}`))
    })
  })
}

/** A spawn error's code: 'ENOENT' when the tool isn't installed. */
export const errorCode = (error: unknown) => (error as {code?: unknown}).code
