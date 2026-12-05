import assert from 'node:assert/strict'
import test from 'node:test'
import {fileName, folderOf, outputFolder, partLabel, readStatus, shortChoice, shortLink, splitLabel} from './text.js'

test('the part count starts at 1, as in the terminal app (yt-dlp’s parse state counts from 0)', () => {
  assert.equal(partLabel({part: 0, totalParts: 2}), 'part 1 of 2')
  assert.equal(partLabel({part: 1, totalParts: 2}), 'part 2 of 2')
  assert.equal(partLabel({part: 0, totalParts: 1}), '')
})

test('readStatus turns the first-run download into a setup line with its percent', () => {
  assert.deepEqual(readStatus('first run: fetching yt-dlp… 42%'), {text: 'One-time setup: getting yt-dlp…', percent: 42})
  assert.deepEqual(readStatus('first run: fetching yt-dlp…'), {text: 'One-time setup: getting yt-dlp…'})
  assert.deepEqual(readStatus('first transcription: fetching the speech model… 7%'), {text: 'One-time setup: getting the speech model…', percent: 7})
  assert.deepEqual(readStatus('transcribing… 42%'), {text: 'Transcribing…', percent: 42})
  assert.deepEqual(readStatus('fetching video info…'), {text: 'Fetching video info…'})
  assert.deepEqual(readStatus("using your yt-dlp 2024.01.01 — it's old"), {text: "Using your yt-dlp 2024.01.01 — it's old"})
})

test('format labels split into a name and the details', () => {
  assert.deepEqual(splitLabel('240p · mp4 · ~302 KB'), {name: '240p', detail: 'mp4 · ~302 KB'})
  assert.deepEqual(splitLabel('audio only · mp3'), {name: 'Audio only', detail: 'mp3'})
  assert.equal(shortChoice('audio only · mp3 · ~3 MB'), 'Audio only · mp3')
})

test('links and paths shorten for display', () => {
  assert.equal(shortLink('https://www.youtube.com/watch?v=jNQXAC9IVRw'), 'youtube.com/watch?v=jNQXAC9IVRw')
  assert.equal(fileName('C:\\Users\\me\\Downloads\\clip.mp4'), 'clip.mp4')
  assert.equal(folderOf('C:\\Users\\me\\Downloads\\clip.mp4'), 'Downloads')
  assert.equal(folderOf('/home/me/Videos/clip.mp4'), 'Videos')
})

test('outputs in a folder of their own form a folder card; outputs beside the source do not', () => {
  const win = String.raw`C:\Videos\Talk.mp4`
  const clips = [String.raw`C:\Videos\Talk shorts\01 Intro.mp4`, String.raw`C:\Videos\Talk shorts\02 End.mp4`]
  assert.equal(outputFolder(win, clips), String.raw`C:\Videos\Talk shorts`)
  assert.equal(outputFolder('/v/Talk.mp4', ['/v/Talk shorts/01.mp4', '/v/Talk shorts/02.mp4']), '/v/Talk shorts')
  assert.equal(outputFolder(win, [String.raw`c:\videos\Talk.srt`, String.raw`C:\Videos\Talk.txt`]), undefined, 'Windows paths ignore case')
  assert.equal(outputFolder(win, clips.slice(0, 1)), undefined, 'one output keeps its file card')
  assert.equal(outputFolder('/v/Talk.mp4', ['/v/a/1.mp4', '/v/b/2.mp4']), undefined, 'outputs in different folders')
  assert.equal(outputFolder('/v/Talk.mp4', []), undefined)
})
