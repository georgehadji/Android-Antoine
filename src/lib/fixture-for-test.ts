import fs from 'node:fs'

// The repo's `fixtures/` folder holds the cases that these tests and the Android app's tests both read.

/** A file from `fixtures/`, as bytes. */
export const fixtureFile = (name: string) => fs.readFileSync(new URL(`../../fixtures/${name}`, import.meta.url))

/** A JSON file from `fixtures/`. */
export const fixture = <T>(name: string) => JSON.parse(fixtureFile(name).toString('utf8')) as T
