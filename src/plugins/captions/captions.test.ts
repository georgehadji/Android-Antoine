import assert from 'node:assert/strict'
import path from 'node:path'
import test from 'node:test'
import {downloadArgs} from '../../lib/ytdlp.js'
import {captions, captionsChoice} from './index.js'

test('captions: the uploader’s track in the video’s language comes first', () => {
  const choice = captionsChoice({title: 'x', language: 'en', subtitles: {'de-DE': [], 'en-GB': []}, automatic_captions: {'en-orig': []}})
  assert.equal(choice?.label, 'captions · srt · en-GB')
  assert.deepEqual(choice?.args.slice(0, 4), ['--skip-download', '--write-subs', '--sub-langs', 'en-GB'])
})

test('captions: without one, the automatic track of the original audio, not a machine translation', () => {
  const choice = captionsChoice({title: 'x', language: 'el', subtitles: {de: []}, automatic_captions: {en: [], 'el-orig': [], el: []}})
  assert.equal(choice?.label, 'auto captions · srt · el')
  assert.deepEqual(choice?.args.slice(1, 4), ['--write-auto-subs', '--sub-langs', 'el-orig'])
})

test('captions: a regional language matches the plain track', () => {
  assert.equal(captionsChoice({title: 'x', language: 'en-US', subtitles: {fr: [], en: []}})?.label, 'captions · srt · en')
  const auto = captionsChoice({title: 'x', language: 'pt-BR', automatic_captions: {'en-orig': [], 'pt-orig': []}})
  assert.ok(auto?.args.includes('pt-orig'))
})

test('captions: no language known falls back to any original track, then the uploader’s first', () => {
  assert.equal(captionsChoice({title: 'x', automatic_captions: {fr: [], 'fr-orig': []}})?.label, 'auto captions · srt · fr')
  assert.equal(captionsChoice({title: 'x', subtitles: {ja: [], live_chat: []}})?.label, 'captions · srt · ja')
  assert.equal(captionsChoice({title: 'x', subtitles: {live_chat: []}}), undefined)
  assert.deepEqual(captions.choices!({title: 'x'}), [])
})

test('captions: the label names the track the way the site does', () => {
  assert.equal(captionsChoice({title: 'x', language: 'en', subtitles: {'en-eEY6OEpapPo': [{name: 'English'}]}})?.label, 'captions · srt · English')
  const auto = captionsChoice({title: 'x', language: 'en', automatic_captions: {'en-orig': [{name: 'English (Original)'}]}})
  assert.equal(auto?.label, 'auto captions · srt · English')
})

test('captions: a language key is matched literally', () => {
  const [choice] = captions.choices!({title: 'x', subtitles: {'zh-Hans.x': []}})
  assert.equal(choice?.kind, 'captions')
  assert.ok(choice?.args.includes('zh-Hans\\.x'))
})

test('a captions run saves without the video height in the name', () => {
  const choice = captionsChoice({title: 'x', subtitles: {en: []}})!
  const args = downloadArgs({ytdlp: 'yt-dlp', url: 'https://x', choice, outDir: '/out'})
  assert.equal(args.at(-1), path.join('/out', '%(title).60s [%(id)s].%(ext)s'))
})
