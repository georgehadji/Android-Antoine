import assert from 'node:assert/strict'
import test from 'node:test'
import {checksumFor, downloadStatus, isOutdated, outOfAsar, predatesJsRuntimes, withFetchLimit} from './provision.js'

test('an offline fetch of yt-dlp says to check the connection, and a cancel stays a cancel', async () => {
  const fail = (message: string, code?: string) => () =>
    Promise.reject(new TypeError(message, code ? {cause: Object.assign(new Error(code), {code})} : {}))
  await assert.rejects(withFetchLimit(undefined, fail('fetch failed', 'ENOTFOUND')), (error: Error) => {
    assert.equal(error.message, 'Couldn’t download yt-dlp. Check your internet connection and try again. (ENOTFOUND)')
    assert.ok(error.cause instanceof TypeError)
    return true
  })
  await assert.rejects(withFetchLimit(undefined, fail('terminated')), /Check your internet connection and try again\.$/)
  await assert.rejects(withFetchLimit(undefined, fail('fetch failed', 'UNABLE_TO_VERIFY_LEAF_SIGNATURE')), /certificate isn’t trusted \(UNABLE_TO_VERIFY_LEAF_SIGNATURE\)/)
  // a TypeError from a bug is not the network's fault, so it passes through
  await assert.rejects(withFetchLimit(undefined, fail('Cannot read properties of null')), /^TypeError: Cannot read properties of null$/)
  const controller = new AbortController()
  controller.abort()
  await assert.rejects(withFetchLimit(controller.signal, fail('fetch failed')), /^TypeError: fetch failed$/)
})

test('predatesJsRuntimes is true only for a readable release before 2025.11.12', () => {
  assert.equal(predatesJsRuntimes('2025.11.11'), true)
  assert.equal(predatesJsRuntimes('2025.06.30\n'), true)
  assert.equal(predatesJsRuntimes('2025.11.12'), false)
  assert.equal(predatesJsRuntimes('2026.11.23.123456'), false)
  assert.equal(predatesJsRuntimes('my-own-build'), false)
})

test('outOfAsar points into app.asar.unpacked, and leaves every other path alone', () => {
  assert.equal(
    outOfAsar('C:\\Apps\\antoine\\resources\\app.asar\\node_modules\\ffmpeg-static\\ffmpeg.exe'),
    'C:\\Apps\\antoine\\resources\\app.asar.unpacked\\node_modules\\ffmpeg-static\\ffmpeg.exe',
  )
  assert.equal(outOfAsar('/r/app.asar/node_modules/ffmpeg'), '/r/app.asar.unpacked/node_modules/ffmpeg')
  assert.equal(outOfAsar('/r/app.asar.unpacked/node_modules/ffmpeg'), '/r/app.asar.unpacked/node_modules/ffmpeg')
  assert.equal(outOfAsar('/usr/bin/ffmpeg'), '/usr/bin/ffmpeg')
})

test('downloadStatus reports whole percent, caps at 100, and says nothing without a size', () => {
  assert.equal(downloadStatus('getting yt-dlp', 420, 1000), 'getting yt-dlp… 42%')
  assert.equal(downloadStatus('getting yt-dlp', 5, 1000), 'getting yt-dlp… 0%')
  assert.equal(downloadStatus('getting yt-dlp', 1200, 1000), 'getting yt-dlp… 100%')
  assert.equal(downloadStatus('getting yt-dlp', 500, 0), undefined)
  assert.equal(downloadStatus('getting yt-dlp', 500, NaN), undefined)
})

test('checksumFor picks the exact asset line and rejects anything else', () => {
  const sums = `aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  yt-dlp_linux_aarch64\nBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB *yt-dlp_linux\n`
  assert.equal(checksumFor(sums, 'yt-dlp_linux'), 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb')
  assert.equal(checksumFor(sums, 'yt-dlp_linux_aarch64'), 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa')
  assert.equal(checksumFor(sums, 'yt-dlp.exe'), undefined)
  assert.equal(checksumFor('nothex  yt-dlp.exe', 'yt-dlp.exe'), undefined)
})

test('isOutdated compares the release date, and never overrides a version it cannot read', () => {
  const now = Date.UTC(2026, 10, 6)
  assert.equal(isOutdated('2026.10.26', now), false)
  assert.equal(isOutdated('2026.10.26.123456', now), false) // nightly
  assert.equal(isOutdated('2025.01.01\n', now), true)
  assert.equal(isOutdated('2026.08.08', now), false) // exactly 90 days
  assert.equal(isOutdated('2026.08.07', now), true)
  assert.equal(isOutdated('abc', now), false)
  assert.equal(isOutdated('', now), false)
})
