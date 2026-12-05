import os from 'node:os'
import {isThemeMode, type ThemeMode} from '../theme-mode.js'
import {parseClip, type Clip} from './clip.js'
import {isProbablyUrl} from './platforms.js'

export type CliArgs = {
  help: boolean
  version: boolean
  initialUrl?: string
  themeMode?: ThemeMode
  /** Scriptable mode: skip the picker and download the best video (--best) or an mp3 (--mp3). */
  best?: true
  mp3?: true
  /** Download every video of a playlist (scriptable mode only). */
  playlist?: true
  /** Plugin actions to run on each saved file, by id (--transcribe…; scriptable mode only). */
  actions: string[]
  /** Save only this part of the video (--clip 1:20-2:05; scriptable mode only). */
  clip?: Clip
  /** Plugin actions use their slower, more accurate tools (--better: the bigger speech model). */
  better?: true
  outDir?: string
  error?: string
}

/** `actionIds`: the plugins' file actions, each its own --<id> flag. */
export function parseArgs(args: string[], actionIds: readonly string[] = []): CliArgs {
  const result: CliArgs = {help: false, version: false, actions: []}
  const positional: string[] = []

  for (let index = 0; index < args.length; index++) {
    const arg = args[index]!
    if (arg === '-h' || arg === '--help') {
      result.help = true
    } else if (arg === '-v' || arg === '--version') {
      result.version = true
    } else if (arg === '--best') {
      result.best = true
    } else if (arg === '--mp3') {
      result.mp3 = true
    } else if (arg === '--playlist') {
      result.playlist = true
    } else if (arg === '--better') {
      result.better = true
    } else if (arg.startsWith('--') && actionIds.includes(arg.slice(2))) {
      if (!result.actions.includes(arg.slice(2))) result.actions.push(arg.slice(2))
    } else if (arg === '--clip' || arg.startsWith('--clip=')) {
      const value = arg === '--clip' ? args[++index] : arg.slice('--clip='.length)
      // "1:20-2:05", "1:20-" (to the end) or "-2:05" (from the start)
      const [from, to, extra] = (value ?? '').split('-')
      const clip = value && extra === undefined && to !== undefined ? parseClip(from!, to) : {error: ''}
      if (!clip || 'error' in clip) return {...result, error: `--clip needs a start and end, like 1:20-2:05${clip?.error ? ` (${clip.error})` : ''}`}
      result.clip = clip
    } else if (arg === '-o' || arg === '--output') {
      const value = args[++index]
      if (!value) return {...result, error: `${arg} needs a folder`}
      result.outDir = value
    } else if (arg.startsWith('--output=')) {
      const value = arg.slice('--output='.length)
      if (!value) return {...result, error: '--output needs a folder'}
      result.outDir = value
    } else if (arg === '--theme') {
      const value = args[++index]
      if (!value) return {...result, error: '--theme needs a value: auto, light, or dark'}
      if (!isThemeMode(value)) return {...result, error: `unknown theme “${value}” — use auto, light, or dark`}
      result.themeMode = value
    } else if (arg.startsWith('--theme=')) {
      const value = arg.slice('--theme='.length)
      if (!isThemeMode(value)) return {...result, error: `unknown theme “${value}” — use auto, light, or dark`}
      result.themeMode = value
    } else if (arg.startsWith('-')) {
      return {...result, error: `unknown option “${arg}”`}
    } else {
      positional.push(arg)
    }
  }

  if (positional.length > 1) return {...result, error: 'expected a single url'}
  result.initialUrl = positional[0]
  // cmd and Windows PowerShell pass ~ through as it is, and no shell expands it after --output=
  if (result.outDir) result.outDir = result.outDir.replace(/^~(?=$|[\\/])/, () => os.homedir())

  // a typed link is checked in the app; one from the command line is checked here
  if (result.initialUrl && !isProbablyUrl(result.initialUrl)) {
    return {...result, error: `“${result.initialUrl}” doesn’t look like a link — use a full http(s) url`}
  }
  if (result.best && result.mp3) return {...result, error: 'use either --best or --mp3, not both'}
  const scripted = result.best || result.mp3
  if (scripted && !result.initialUrl) return {...result, error: '--best and --mp3 need a url'}
  if (result.playlist && !scripted) return {...result, error: '--playlist needs --best or --mp3'}
  if (result.clip && !scripted) return {...result, error: '--clip needs --best or --mp3'}
  if (result.clip && result.playlist) return {...result, error: 'use either --clip or --playlist, not both'}
  if (result.better && result.actions.length === 0) return {...result, error: '--better goes with an action, like --transcribe'}
  if (result.actions.length > 0 && !scripted) return {...result, error: `--${result.actions[0]} needs --best or --mp3`}
  return result
}
