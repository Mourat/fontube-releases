import assert from 'node:assert/strict'
import { test } from 'node:test'
import { readFileSync } from 'node:fs'

const source = readFileSync(new URL('../src/renderer/helpers/api/kept-session.js', import.meta.url), 'utf8')
const { forgetSession, getKeptSession, keepSession } = await import(`data:text/javascript,${encodeURIComponent(source)}`)

test('a session is kept for an hour, or until YouTube doubts it', () => {
  assert.equal(getKeptSession(), null)
  const session = { playerId: 'a' }
  keepSession(session, 0)
  assert.equal(getKeptSession(3_599_999), session)
  assert.equal(getKeptSession(3_600_000), null)
  keepSession(session, 0)
  forgetSession()
  assert.equal(getKeptSession(1), null)
})
