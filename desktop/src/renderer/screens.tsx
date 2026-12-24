import {createContext, useContext, useEffect, useRef, useState} from 'react'
import logoDark from '../../../assets/logo-dark.svg'
import logoLight from '../../../assets/logo-light.svg'
import {formatBytes, formatDuration, formatSpeed} from '../../../src/lib/format.js'
import {parseClip, parseTime, type Clip} from '../../../src/lib/clip.js'
import type {Platform} from '../../../src/lib/platforms.js'
import type {Phase} from '../../../src/lib/use-download-flow.js'
import type {DownloadChoice, VideoInfo} from '../../../src/lib/ytdlp.js'
import type {ActionInfo} from '../main/ipc.js'
import type {Browser, SettingsReply, Theme, UpdateCheck} from '../main/settings.js'
import {Icon} from './icons.js'
import {fileName, folderOf, outputFolder, partLabel, readStatus, sentence, shortChoice, shortLink, splitLabel} from './text.js'

type DownloadingPhase = Extract<Phase, {name: 'downloading'}>

// main's THEMES lives in a Node module, so the window keeps its own copy of the three names
const THEMES: Theme[] = ['system', 'light', 'dark']
// likewise main's BROWSERS; main checks whatever the window sends against its own list
const BROWSER_NAMES: Record<Browser, string> = {
  firefox: 'Firefox',
  chrome: 'Chrome',
  edge: 'Edge',
  brave: 'Brave',
  opera: 'Opera',
  vivaldi: 'Vivaldi',
}
const BROWSERS = Object.keys(BROWSER_NAMES) as Browser[]
const isBrowser = (value: string): value is Browser => value in BROWSER_NAMES

export function InputScreen(props: {
  value: string
  onChange: (value: string) => void
  onSubmit: (value: string) => void
  warning?: string
  history: string[]
  clipboardLink?: string
  /** Takes back the download cancelled a moment ago. */
  onUndo?: () => void
  /** Something is being dragged over the window. */
  dropping: boolean
  folderName?: string
  onChangeFolder: () => void
  onOpenSettings: () => void
  updateVersion?: string
}) {
  const {value, onChange, onSubmit, warning, clipboardLink} = props
  return (
    <>
      <div className="hero">
        <img className="logo show-light" src={logoLight} alt="Antoine" />
        <img className="logo show-dark" src={logoDark} alt="Antoine" />
        <h1 className="large-title">Download any video</h1>
        <p className="subhead">Paste a link from YouTube, X, Instagram, TikTok or 1,800+ other sites.</p>
      </div>
      <form
        className={props.dropping ? 'field drop' : 'field'}
        onSubmit={event => {
          event.preventDefault()
          if (value.trim()) onSubmit(value)
        }}
      >
        <Icon name="link" />
        <input
          type="url"
          aria-label="Video link"
          aria-invalid={Boolean(warning)}
          aria-describedby={warning ? 'link-warning' : undefined}
          placeholder={props.dropping ? 'Drop the link here' : 'Paste a link'}
          value={value}
          onChange={event => onChange(event.target.value)}
          // a pasted link starts at once; a typed one starts on Enter
          onPaste={event => {
            const pasted = event.clipboardData.getData('text').trim()
            if (!/^https?:\/\/\S+$/i.test(pasted)) return
            event.preventDefault()
            onChange(pasted)
            onSubmit(pasted)
          }}
          list="history"
          spellCheck={false}
          autoFocus
        />
        <datalist id="history">
          {props.history.map(entry => (
            <option key={entry} value={entry} />
          ))}
        </datalist>
      </form>
      {warning ? (
        <p id="link-warning" className="warning" role="alert">
          {sentence(warning)}
        </p>
      ) : props.onUndo ? (
        <p className="undo">
          Download cancelled
          <button className="pill small" onClick={props.onUndo}>
            Undo
          </button>
        </p>
      ) : clipboardLink && clipboardLink !== value ? (
        <button className="chip" onClick={() => onSubmit(clipboardLink)}>
          <Icon name="clipboard" size={16} />
          Paste <b>{shortLink(clipboardLink, 36)}</b> from clipboard
        </button>
      ) : null}
      <div className="grow" />
      <footer className="foot">
        <Icon name="folder" size={16} />
        <span>
          Saves to <b>{props.folderName ?? 'Downloads'}</b>
        </span>
        <button className="link" onClick={props.onChangeFolder}>
          Change
        </button>
        <span className="grow" />
        {/* only offered here, between downloads, so a restart never cuts one off */}
        {props.updateVersion && (
          <button
            className="pill accent small"
            aria-label={`Restart to update to Antoine ${props.updateVersion}`}
            title={`Antoine ${props.updateVersion} is ready`}
            onClick={() => window.antoine.restartToUpdate()}
          >
            Restart to update
          </button>
        )}
        <button className="icon-btn" aria-label="Settings" title="Settings" onClick={props.onOpenSettings}>
          <Icon name="settings" />
        </button>
      </footer>
    </>
  )
}

export function ProbingScreen({url, status, onCancel}: {url: string; status: string; onCancel: () => void}) {
  const {text, percent} = readStatus(status)
  return (
    <>
      {/* laid out like the VideoHeader that takes its place */}
      <div className="video" aria-hidden="true">
        <div className="thumb skel" />
        <div className="skel-lines">
          <div className="skel line" style={{width: '85%'}} />
          <div className="skel line" style={{width: '60%'}} />
          <div className="skel line" style={{width: '35%', marginTop: 18}} />
        </div>
      </div>
      <p className="site">
        <Icon name="globe" size={16} />
        {shortLink(url)}
      </p>
      <div className="status">
        <p>{text}</p>
        {percent !== undefined && (
          <>
            <div className="bar thin" role="progressbar" aria-label="Getting yt-dlp" aria-valuemin={0} aria-valuemax={100} aria-valuenow={percent}>
              <i style={{width: `${percent}%`}} />
            </div>
            <p className="caption-text nums">{percent} %</p>
          </>
        )}
      </div>
      <div className="grow" />
      <button className="pill" onClick={onCancel}>
        Cancel
      </button>
    </>
  )
}

function VideoHeader({info, detail, small}: {info?: VideoInfo; detail: string[]; small?: boolean}) {
  return (
    <div className="video">
      <div className={small ? 'thumb small' : 'thumb'}>
        {info?.thumbnail && <img src={info.thumbnail} alt="" referrerPolicy="no-referrer" />}
        {!small && info?.duration ? <span className="badge nums">{formatDuration(info.duration)}</span> : null}
      </div>
      <div className="meta">
        <h2 className={small ? 'title3' : 'title2'}>{info?.title}</h2>
        {detail.filter(Boolean).map((line, index) => (
          <p key={index} className="secondary">
            {line}
          </p>
        ))}
      </div>
    </div>
  )
}

export function PickingScreen(props: {
  info?: VideoInfo
  platform?: Platform
  choices: DownloadChoice[]
  onPick: (index: number, clip?: Clip, items?: number[]) => void
  onBack: () => void
}) {
  const {choices, onPick} = props
  const [selected, setSelected] = useState(0)
  // a playlist: its videos, numbered from 1 as yt-dlp counts them; all ticked to start
  const entries = props.info?._type === 'playlist' ? (props.info.entries ?? []) : undefined
  const [ticked, setTicked] = useState(() => new Set(entries?.map((_, index) => index + 1)))
  const allTicked = entries !== undefined && ticked.size === entries.length
  const toggle = (item: number) =>
    setTicked(now => {
      const next = new Set(now)
      if (!next.delete(item)) next.add(item)
      return next
    })
  const [from, setFrom] = useState('')
  const [to, setTo] = useState('')
  const [clipError, setClipError] = useState<string>()
  // only a video or its sound has a part to cut; captions don't
  const clippable = (index: number) => !entries && (choices[index]?.kind === 'video' || choices[index]?.kind === 'audio')
  const duration = props.info?.duration
  // which time is wrong: the one that isn't a time, or both when they don't fit together
  const isBad = (time: string) => time.trim() !== '' && parseTime(time) === undefined
  const wrong = (time: string) => clipError !== undefined && (isBad(time) || (!isBad(from) && !isBad(to)))
  const pickAt = (index: number) => {
    if (entries) {
      if (ticked.size === 0) return setClipError('Tick at least one video.')
      // all of them needs no list: yt-dlp takes the whole playlist
      return onPick(index, undefined, allTicked ? undefined : [...ticked].sort((a, b) => a - b))
    }
    const clip = clippable(index) ? parseClip(from, to, duration) : undefined
    if (clip && 'error' in clip) return setClipError(clip.error)
    onPick(index, clip)
  }
  // one group per kind, in the order the kinds first appear: video, audio, then the plugins' (captions…)
  const kinds = [...new Set(choices.map(choice => choice.kind))]
  const groups = kinds.map(kind => [sentence(kind), choices.flatMap((choice, index) => (choice.kind === kind ? [{choice, index}] : []))] as const)
  // the list is sorted best first; the fallback "best available" row needs no badge
  const best = choices[0]?.kind === 'video' && !choices[0].label.startsWith('best') ? 0 : -1

  return (
    <form
      className="stack"
      onSubmit={event => {
        event.preventDefault()
        pickAt(selected)
      }}
    >
      <VideoHeader
        info={props.info}
        detail={[entries ? `Playlist · ${entries.length} videos` : (props.info?.uploader ?? ''), props.platform?.label ?? '']}
      />
      {/* one radio group for every format (the radios share a name, so arrow keys cross from Video to Audio) */}
      <div className="picker-list">
        {entries && (
          <div role="group" aria-label={`Videos, ${ticked.size} of ${entries.length} ticked`}>
            <div className="group-label playlist-label">
              <span aria-hidden="true">
                Videos · {ticked.size} of {entries.length}
              </span>
              <button
                type="button"
                className="link"
                onClick={() => (setTicked(new Set(allTicked ? [] : entries.map((_, index) => index + 1))), setClipError(undefined))}
              >
                {allTicked ? 'Select none' : 'Select all'}
              </button>
            </div>
            <div className="card choices playlist">
              {entries.map((entry, index) => (
                <label key={index} className="choice">
                  <input type="checkbox" checked={ticked.has(index + 1)} onChange={() => (toggle(index + 1), setClipError(undefined))} />
                  <span className="lbl">{entry.title ?? `Video ${index + 1}`}</span>
                  <span className="fmt">{entry.duration ? formatDuration(entry.duration) : ''}</span>
                </label>
              ))}
            </div>
          </div>
        )}
        <div role="radiogroup" aria-label="Format">
          {groups.map(
            ([label, items]) =>
              items.length > 0 && (
                <div key={label} role="group" aria-label={label}>
                  <div className="group-label" aria-hidden="true">
                    {label}
                  </div>
                  <div className="card choices">
                    {items.map(({choice, index}) => {
                      const {name, detail} = splitLabel(choice.label)
                      return (
                        <label key={index} className={index === selected ? 'choice selected' : 'choice'} onDoubleClick={() => pickAt(index)}>
                          <input type="radio" name="format" checked={index === selected} onChange={() => setSelected(index)} autoFocus={index === selected} />
                          <span className="lbl">{name}</span>
                          {index === best && <span className="tag">Best</span>}
                          <span className="fmt">{detail}</span>
                        </label>
                      )
                    })}
                  </div>
                </div>
              ),
          )}
        </div>
      </div>
      {clippable(selected) && (
        <div className="clip" role="group" aria-label="Only part of it">
          <span className="clip-label">Only part</span>
          <label className="field small">
            <input
              aria-label="Start, minutes:seconds"
              aria-invalid={wrong(from)}
              aria-describedby={wrong(from) ? 'clip-error' : undefined}
              placeholder="0:00"
              inputMode="numeric"
              value={from}
              onChange={event => (setFrom(event.target.value), setClipError(undefined))}
            />
          </label>
          <span aria-hidden="true">–</span>
          <label className="field small">
            <input
              aria-label="End, minutes:seconds"
              aria-invalid={wrong(to)}
              aria-describedby={wrong(to) ? 'clip-error' : undefined}
              placeholder={duration ? formatDuration(duration) : 'end'}
              inputMode="numeric"
              value={to}
              onChange={event => (setTo(event.target.value), setClipError(undefined))}
            />
          </label>
        </div>
      )}
      {clipError && (
        <p id="clip-error" className="caption-text hint" role="alert">
          {clipError}
        </p>
      )}
      <div className="actions">
        <button type="button" className="pill ghost" onClick={props.onBack}>
          <Icon name="chevron-left" size={16} />
          Back
        </button>
        <span className="grow" />
        <button type="submit" className="pill accent">
          <Icon name="download" size={16} />
          Download
        </button>
      </div>
    </form>
  )
}

export function DownloadingScreen({info, phase, onCancel}: {info?: VideoInfo; phase: DownloadingPhase; onCancel: () => void}) {
  const {progress, processing, refreshing} = phase
  const named = refreshing ? 'Link expired, refreshing…' : processing ? 'Processing…' : !progress ? 'Starting…' : undefined
  const fraction = !named && progress?.totalBytes ? Math.min(1, progress.downloadedBytes / progress.totalBytes) : undefined
  const percent = fraction === undefined ? undefined : Math.floor(fraction * 100)
  const live = !named && progress
  const bytes = live
    ? [
        progress.totalBytes ? `${formatBytes(progress.downloadedBytes)} of ${formatBytes(progress.totalBytes)}` : formatBytes(progress.downloadedBytes),
        partLabel(progress),
      ]
        .filter(Boolean)
        .join(' · ')
    : ''

  return (
    <>
      <VideoHeader small info={info} detail={[shortChoice(phase.choice.label), phase.total ? `${phase.saved ?? 0} of ${phase.total} saved` : '']} />
      <div className="card progress-card">
        <div className="top">
          <span className={percent === undefined ? 'state' : 'pct nums'}>{percent === undefined ? (named ?? 'Downloading…') : `${percent} %`}</span>
          <span className="caption-text nums">{live && progress.eta ? `${formatDuration(progress.eta)} left` : ''}</span>
        </div>
        <div
          className={fraction === undefined ? 'bar indeterminate' : 'bar'}
          role="progressbar"
          aria-label="Download progress"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={percent}
        >
          <i style={fraction === undefined ? undefined : {width: `${fraction * 100}%`}} />
        </div>
        <div className="bottom nums">
          <span>{bytes}</span>
          <span>{live && progress.speed ? formatSpeed(progress.speed) : ''}</span>
        </div>
      </div>
      <div className="grow" />
      <button className="pill" onClick={onCancel}>
        Cancel
      </button>
    </>
  )
}

/** Runs what can fail on a saved file, and what to say when it did. */
function useProblem() {
  const [problem, setProblem] = useState<string>()
  const attempt = (work: Promise<void>) => {
    setProblem(undefined)
    work.catch((error: Error) => setProblem(error.message))
  }
  const said = problem && (
    <p className="caption-text hint" role="alert">
      {problem}
    </p>
  )
  return [attempt, said] as const
}

function FileCard({filepath, className = ''}: {filepath: string; className?: string}) {
  const name = fileName(filepath)
  const [attempt, problem] = useProblem()
  const icon = /\.(srt|txt)$/i.test(name) ? 'captions' : /\.(mp3|m4a|opus|ogg|wav|flac)$/i.test(name) ? 'music' : 'file-video'
  return (
    <>
      <div
        className={`card file-card ${className}`}
        title={filepath}
        draggable
        onDragStart={event => {
          // Windows runs the drag, so Explorer and chat apps get the real file
          event.preventDefault()
          window.antoine.startDrag(filepath)
        }}
      >
        <div className="icon-tile" aria-hidden="true">
          <Icon name={icon} />
        </div>
        <div className="file-text">
          <p className="fname">{name}</p>
          <p className="where">{folderOf(filepath)}</p>
        </div>
        <div className="file-actions">
          <button className="icon-btn" aria-label={`Open ${name}`} title="Open" onClick={() => attempt(window.antoine.openFile(filepath))}>
            <Icon name="external-link" />
          </button>
          <button className="icon-btn" aria-label={`Show ${name} in folder`} title="Show in folder" onClick={() => attempt(window.antoine.showInFolder(filepath))}>
            <Icon name="folder" />
          </button>
        </div>
      </div>
      {problem}
    </>
  )
}

/** Many outputs in a folder of their own (a video's shorts): one card, no drag, no Open, no further actions. */
function FolderCard({folder, files, noun = 'clips'}: {folder: string; files: readonly string[]; noun?: string}) {
  const name = fileName(folder)
  const count = `${files.length} ${noun}`
  const [attempt, problem] = useProblem()
  return (
    <>
      <div className="card file-card follow" title={folder} role="group" aria-label={`${count} in “${name}”`}>
        <div className="icon-tile" aria-hidden="true">
          <Icon name="folder" />
        </div>
        <div className="file-text">
          <p className="fname">{count}</p>
          <p className="where">{name}</p>
        </div>
        <div className="file-actions">
          {/* main reveals only files it saved, so this shows the first clip, selected, in its folder */}
          <button className="icon-btn" aria-label={`Show ${name} in folder`} title="Show in folder" onClick={() => attempt(window.antoine.showInFolder(files[0]!))}>
            <Icon name="folder" />
          </button>
        </div>
      </div>
      {problem}
    </>
  )
}

/** Tells the app that a file action started (1) or ended (-1), so leaving the screen can ask first. */
const Working = createContext<(change: 1 | -1) => void>(() => {})

type ActionRun =
  | {state: 'idle'}
  | {state: 'running'; id: string; status: string}
  | {state: 'done'; files: string[]}
  | {state: 'error'; message: string}

/**
 * One plugin action on a saved file (Transcribe…), on request; leaving the screen cancels it.
 * What it writes gets its own actions in turn, minus the ones in `ran`, so a chain never loops.
 */
function ActionPanel({action, filepath, ran}: {action: ActionInfo; filepath: string; ran: readonly string[]}) {
  const [run, setRun] = useState<ActionRun>({state: 'idle'})
  const running = run.state === 'running' ? run.id : undefined
  const onWorking = useContext(Working)
  useEffect(() => {
    if (!running) return
    onWorking(1)
    return () => {
      onWorking(-1)
      window.antoine.cancel(running)
    }
    // onWorking only counts, so a new copy of it is no reason to stop the run
  }, [running])
  // each state swaps the buttons, so the focused one goes away: the panel keeps the place
  const panel = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (run.state !== 'idle' && document.activeElement === document.body) panel.current?.focus()
  }, [run.state])

  const start = () => {
    const id = crypto.randomUUID()
    setRun({state: 'running', id, status: 'Starting…'})
    window.antoine
      .runAction(id, action.id, filepath, status => setRun(now => (now.state === 'running' && now.id === id ? {...now, status} : now)))
      .then(
        files => setRun(now => (now.state === 'running' && now.id === id ? {state: 'done', files} : now)),
        (error: Error) => setRun(now => (now.state === 'running' && now.id === id ? {state: 'error', message: error.message} : now)),
      )
  }

  return (
    <div className="panel" ref={panel} tabIndex={-1}>
      <p className="sr-only" role="status">
        {run.state === 'done' ? `${action.label}: done. ${run.files.map(fileName).join(', ')}` : ''}
      </p>
      <ActionBody action={action} filepath={filepath} ran={ran} run={run} start={start} />
    </div>
  )
}

function ActionBody({action, filepath, ran, run, start}: {action: ActionInfo; filepath: string; ran: readonly string[]; run: ActionRun; start: () => void}) {
  if (run.state === 'done') {
    const [first, ...rest] = run.files
    if (!first) return <p className="caption-text hint">{action.label}: done.</p>
    const folder = outputFolder(filepath, run.files)
    if (folder) return <FolderCard folder={folder} files={run.files} />
    return (
      <>
        <FileCard filepath={first} className="follow" />
        {rest.length > 0 && <p className="caption-text hint">Also saved: {rest.map(fileName).join(', ')}</p>}
        {run.files.map(file => (
          <FileActions key={file} filepath={file} ran={[...ran, action.id]} />
        ))}
      </>
    )
  }
  if (run.state === 'running') {
    const {text, percent} = readStatus(run.status)
    return (
      <div className="status transcribing" role="status">
        <p>{sentence(text)}</p>
        <div
          className={percent === undefined ? 'bar thin indeterminate' : 'bar thin'}
          role="progressbar"
          aria-label={`${action.label} progress`}
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={percent}
        >
          <i style={percent === undefined ? undefined : {width: `${percent}%`}} />
        </div>
        <button className="pill small" onClick={() => window.antoine.cancel(run.id)}>
          Cancel
        </button>
      </div>
    )
  }
  return (
    <div className="status transcribing">
      {run.state === 'error' && (
        <p className="caption-text" role="alert">
          {run.message}
        </p>
      )}
      <button className="pill small" onClick={start}>
        <Icon name={action.icon} size={16} />
        {run.state === 'error' ? 'Try again' : action.label}
      </button>
    </div>
  )
}

/** The plugin actions main finds for one saved file, each with its panel; `ran` are the ones this chain already used. */
function FileActions({filepath, ran}: {filepath: string; ran: readonly string[]}) {
  const [actions, setActions] = useState<ActionInfo[]>([])
  const [actionsError, setActionsError] = useState<string>()
  useEffect(() => {
    let live = true
    window.antoine.actions(filepath).then(
      found => live && setActions(found),
      (error: Error) => live && setActionsError(error.message),
    )
    return () => {
      live = false
    }
  }, [filepath])
  return (
    <>
      {actions
        .filter(action => !ran.includes(action.id))
        .map(action => (
          <ActionPanel key={action.id} action={action} filepath={filepath} ran={ran} />
        ))}
      {actionsError && (
        <p className="caption-text hint" role="alert">
          Couldn’t list what else this file can do: {actionsError}
        </p>
      )}
    </>
  )
}

export function DoneScreen(props: {filepath: string; files?: string[]; warning?: string; onAnother: () => void; onWorking: (change: 1 | -1) => void}) {
  const {filepath, files, warning, onAnother} = props
  return (
    <Working.Provider value={props.onWorking}>
      <div className="mark ok" aria-hidden="true">
        <Icon name="check" size={32} />
      </div>
      <h1 className="title1">Saved</h1>
      {files && files.length > 1 ? (
        <FolderCard folder={folderOf(filepath)} files={files} noun="videos" />
      ) : (
        <>
          <FileCard filepath={filepath} />
          <p className="caption-text hint">Drag the file anywhere to share it.</p>
          <FileActions filepath={filepath} ran={[]} />
        </>
      )}
      {warning && (
        <p className="caption-text hint" role="alert">
          Some videos weren’t saved: {warning}
        </p>
      )}
      <div className="grow" />
      <button className="pill accent wide" onClick={onAnother} autoFocus>
        Download another
      </button>
    </Working.Provider>
  )
}

export function ErrorScreen({message, url, version, onRetry}: {message: string; url: string; version: string; onRetry: () => void}) {
  const [copied, setCopied] = useState(false)
  useEffect(() => {
    if (!copied) return
    const id = setTimeout(() => setCopied(false), 2000)
    return () => clearTimeout(id)
  }, [copied])
  const copy = () => {
    window.antoine.copy([`Antoine ${version}`, url && `Link: ${url}`, `Error: ${message}`].filter(Boolean).join('\n'))
    setCopied(true)
  }
  return (
    <>
      <div className="mark bad" aria-hidden="true">
        <Icon name="alert" size={32} />
      </div>
      <h1 className="title1">Couldn’t get that video</h1>
      {/* shown as written: yt-dlp's errors can start with a case-sensitive video id */}
      <p className="body" role="alert">
        {message}
      </p>
      {url && <p className="caption-text">{shortLink(url)}</p>}
      <div className="grow" />
      <p className="sr-only" role="status">
        {copied ? 'Copied.' : ''}
      </p>
      <div className="actions center">
        <button className="pill" onClick={copy}>
          <Icon name={copied ? 'check' : 'copy'} size={16} />
          {copied ? 'Copied' : 'Copy details'}
        </button>
        <button className="pill accent" onClick={onRetry} autoFocus>
          <Icon name="rotate" size={16} />
          Try again
        </button>
      </div>
    </>
  )
}

/** Asks before leaving the saved file stops what still runs on it. */
export function StopSheet({onStay, onStop}: {onStay: () => void; onStop: () => void}) {
  const ref = useRef<HTMLDialogElement>(null)
  const stay = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    ref.current?.showModal()
    stay.current?.focus() // the safe answer, not the first button
  }, [])
  return (
    <dialog ref={ref} className="sheet" aria-labelledby="stop-title" aria-describedby="stop-text" onClose={onStay}>
      <div className="sheet-body">
        <h2 id="stop-title" className="title3">
          Still working on this file
        </h2>
        <p id="stop-text" className="path">
          If you leave now, it stops. The saved file stays.
        </p>
        <div className="actions">
          <span className="grow" />
          <button className="pill small" onClick={onStop}>
            Stop and leave
          </button>
          <button ref={stay} className="pill accent small" onClick={() => ref.current?.close()}>
            Keep going
          </button>
        </div>
      </div>
    </dialog>
  )
}

export function SettingsSheet(props: {
  open: boolean
  onClose: () => void
  settings?: SettingsReply
  version: string
  onPickFolder: () => void
  onTheme: (theme: Theme) => void
  onCookiesFrom: (browser: Browser | null) => void
  onBetterTranscription: (on: boolean) => void
  /** The version downloaded and waiting for a restart, if any. */
  updateVersion?: string
}) {
  const {open, onClose, settings} = props
  const [update, setUpdate] = useState<UpdateCheck | 'checking' | 'error'>()
  const checkForUpdate = () => {
    if (update === 'checking') return // not `disabled`, which would drop the focus
    setUpdate('checking')
    window.antoine.checkForUpdate().then(setUpdate, () => setUpdate('error'))
  }
  const updateText = props.updateVersion
    ? `Antoine ${props.updateVersion} is ready to install.`
    : update === 'checking'
      ? 'Checking…'
      : update === 'up-to-date'
        ? `Antoine ${props.version} is up to date.`
        : update === 'downloading'
          ? 'A new version is downloading. It’s ready when this says so.'
          : update === 'unavailable'
            ? 'Only the installed app updates itself.'
            : update === 'error'
              ? 'Couldn’t check. Check your connection and try again.'
              : `Antoine ${props.version}. New versions download by themselves.`
  const ref = useRef<HTMLDialogElement>(null)
  const pressedBackdrop = useRef(false) // a drag from the sheet that ends outside it is no backdrop click
  // a modal <dialog> brings the focus trap, Esc and the dimmed backdrop for free
  useEffect(() => {
    const dialog = ref.current
    if (open && dialog && !dialog.open) dialog.showModal()
    if (!open && dialog?.open) dialog.close()
  }, [open])

  return (
    <dialog ref={ref} className="sheet" aria-labelledby="settings-title" onClose={onClose}
      onMouseDown={event => (pressedBackdrop.current = event.target === ref.current)}
      onClick={event => pressedBackdrop.current && event.target === ref.current && onClose()}
    >
      <div className="sheet-body">
        <header>
          <h2 id="settings-title" className="title3">
            Settings
          </h2>
          <button className="pill accent small" onClick={onClose} autoFocus>
            Done
          </button>
        </header>
        <div className="setting">
          <div className="setting-text">
            <p className="s-label">Download folder</p>
            <p className="path">{settings?.folder}</p>
          </div>
          <button className="pill small" onClick={props.onPickFolder}>
            Change…
          </button>
        </div>
        <div className="setting">
          <p className="s-label" id="appearance-label">
            Appearance
          </p>
          <div className="segmented" role="group" aria-labelledby="appearance-label">
            {THEMES.map(theme => (
              <button key={theme} aria-pressed={settings?.theme === theme} onClick={() => props.onTheme(theme)}>
                {sentence(theme)}
              </button>
            ))}
          </div>
        </div>
        <div className="setting">
          <div className="setting-text">
            <label className="s-label" htmlFor="sign-in">
              YouTube sign-in
            </label>
            <p className="path" id="sign-in-help">
              When YouTube asks to confirm you’re not a bot, use your login from this browser. Firefox works best; Chrome
              and Edge often lock their cookies away.
            </p>
          </div>
          <select
            id="sign-in"
            className="pill small select"
            aria-describedby="sign-in-help"
            value={settings?.cookiesFrom ?? ''}
            onChange={event => props.onCookiesFrom(isBrowser(event.target.value) ? event.target.value : null)}
          >
            <option value="">Off</option>
            {BROWSERS.map(browser => (
              <option key={browser} value={browser}>
                {BROWSER_NAMES[browser]}
              </option>
            ))}
          </select>
        </div>
        <div className="setting">
          <div className="setting-text">
            <p className="s-label" id="better-label">
              Better transcription
            </p>
            <p className="path" id="better-help">
              A larger speech model that hears songs and languages other than English much better. It’s a 514 MB download the
              first time you transcribe, and transcribing takes about twice as long.
            </p>
          </div>
          <div className="segmented" role="group" aria-labelledby="better-label" aria-describedby="better-help">
            {[false, true].map(on => (
              <button key={String(on)} aria-pressed={(settings?.betterTranscription ?? false) === on} onClick={() => props.onBetterTranscription(on)}>
                {on ? 'On' : 'Off'}
              </button>
            ))}
          </div>
        </div>
        <div className="setting">
          <div className="setting-text">
            <p className="s-label">Updates</p>
            <p className="path" aria-live="polite">
              {updateText}
            </p>
          </div>
          {props.updateVersion ? (
            <button className="pill accent small" onClick={() => window.antoine.restartToUpdate()}>
              Restart to update
            </button>
          ) : (
            <button className="pill small" aria-disabled={update === 'checking'} onClick={checkForUpdate}>
              Check now
            </button>
          )}
        </div>
        <details className="about">
          <summary>About Antoine and licences</summary>
          <p>Antoine {props.version}, MIT licence.</p>
          <p>
            Downloads use{' '}
            <a href="https://github.com/yt-dlp/yt-dlp" target="_blank" rel="noreferrer">
              yt-dlp
            </a>{' '}
            (Unlicense) and{' '}
            <a href="https://ffmpeg.org/legal.html" target="_blank" rel="noreferrer">
              ffmpeg
            </a>{' '}
            (GPL; source at{' '}
            <a href="https://ffmpeg.org/download.html" target="_blank" rel="noreferrer">
              ffmpeg.org
            </a>
            ).
          </p>
        </details>
      </div>
    </dialog>
  )
}
