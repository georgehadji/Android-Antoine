import assert from 'node:assert/strict'
import {generateKeyPairSync} from 'node:crypto'
import test from 'node:test'
import {fixture, fixtureFile} from './fixture-for-test.js'
import {fingerprintOf, TRUSTED_KEYS, verifyDetachedSignature, YT_DLP_KEY} from './release-signature.js'
import {signDetached} from './sign-for-test.js'

const spec = fixture<{
  fingerprint: string
  data: string
  signature: string
  cases: {name: string; valid: boolean; flipData?: number; flipSignature?: number; signatureHex?: string; signatureLength?: number; trusted?: boolean}[]
}>('signature.json')

// a real pair from a yt-dlp release
const sums = fixtureFile(spec.data)
const sig = fixtureFile(spec.signature)

/** A copy with one bit changed; a negative place counts from the end. */
const flip = (buffer: Buffer, at: number) => {
  const copy = Buffer.from(buffer)
  const index = at < 0 ? copy.length + at : at
  copy[index] = copy[index]! ^ 1
  return copy
}

test('the trusted key constant is yt-dlp\'s signing key', () => {
  assert.equal(fingerprintOf(YT_DLP_KEY), spec.fingerprint)
  assert.equal(TRUSTED_KEYS[0]!.fingerprint, spec.fingerprint)
})

for (const c of spec.cases) {
  test(c.name, () => {
    const data = c.flipData === undefined ? sums : flip(sums, c.flipData)
    let signature = c.signatureHex === undefined ? sig : Buffer.from(c.signatureHex, 'hex')
    if (c.signatureLength !== undefined) signature = signature.subarray(0, c.signatureLength)
    if (c.flipSignature !== undefined) signature = flip(signature, c.flipSignature)
    assert.equal(verifyDetachedSignature(data, signature, c.trusted === false ? [] : TRUSTED_KEYS), c.valid)
  })
}

test('a signature made by a generated key verifies with SHA-256 and SHA-512 and fails for another key', () => {
  const {privateKey, publicKey} = generateKeyPairSync('rsa', {modulusLength: 2048})
  const fingerprint = 'ab'.repeat(20)
  const trusted = [{fingerprint, key: publicKey}]
  const data = Buffer.from('hello')
  for (const hash of [8, 10] as const) {
    assert.equal(verifyDetachedSignature(data, signDetached(data, privateKey, fingerprint, hash), trusted), true)
  }
  const other = generateKeyPairSync('rsa', {modulusLength: 2048}).privateKey
  assert.equal(verifyDetachedSignature(data, signDetached(data, other, fingerprint), trusted), false)
  assert.equal(verifyDetachedSignature(data, signDetached(data, privateKey, 'cd'.repeat(20)), trusted), false) // names another signer
})
