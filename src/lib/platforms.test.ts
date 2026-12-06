import assert from 'node:assert/strict'
import test from 'node:test'
import {fixture} from './fixture-for-test.js'
import {detectPlatform, isProbablyUrl} from './platforms.js'

// the cases are shared with the Android app's tests (fixtures/urls.json)
const cases = fixture<{
  isProbablyUrl: {input: string; ok: boolean}[]
  detectPlatform: {url: string; key: string; host?: string}[]
}>('urls.json')

test('only an http or https link is probably a link', () => {
  for (const {input, ok} of cases.isProbablyUrl) assert.equal(isProbablyUrl(input), ok, JSON.stringify(input))
})

test('a link is told apart by its host, and a lookalike host is not the site', () => {
  for (const {url, key, host} of cases.detectPlatform) {
    const platform = detectPlatform(url)
    assert.equal(platform.key, key, url)
    // a site we don't know is named by its host
    if (key === 'generic') assert.equal(platform.label, host, url)
  }
})
