import type {DownloadChoice, VideoInfo} from '../lib/ytdlp.js'
import {captions} from './captions/index.js'
import {readAloud} from './read-aloud/index.js'
import {shorts} from './shorts/index.js'
import {transcription} from './transcribe/index.js'
import type {FileAction, Plugin} from './types.js'

export type {FileAction, Plugin, Status, Tools} from './types.js'

/** Every feature built as a plugin, in the order they show up. A new one is added here. */
export const PLUGINS: readonly Plugin[] = [captions, transcription, readAloud, shorts]

/** The picker rows the plugins add after the core's video and audio. */
export const pluginChoices = (info: VideoInfo, plugins = PLUGINS): DownloadChoice[] => plugins.flatMap(plugin => plugin.choices?.(info) ?? [])

/** Every file action, across the plugins. */
export const ACTIONS: readonly FileAction[] = PLUGINS.flatMap(plugin => plugin.actions ?? [])
