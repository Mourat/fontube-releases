import assert from 'node:assert/strict'
import { test } from 'node:test'

import { askForVideo, takeAskedVideo } from '../src/renderer/helpers/api/asked-videos.js'

test('a video is asked for once and given out once', async () => {
  let requests = 0
  const load = async id => { requests++; return { id } }
  askForVideo('a', load)
  assert.deepEqual(await askForVideo('a', load), { id: 'a' })
  assert.equal(requests, 1)
  assert.deepEqual(await takeAskedVideo('a'), { id: 'a' })
  assert.equal(takeAskedVideo('a'), undefined)
})

test('an error and a refusal are not kept', async () => {
  await assert.rejects(askForVideo('b', async () => { throw new Error('no network') }), /no network/)
  await askForVideo('c', async () => ({ info: { playability_status: { status: 'LOGIN_REQUIRED' } } }))
  await new Promise(resolve => setTimeout(resolve))
  assert.equal(takeAskedVideo('b'), undefined)
  assert.equal(takeAskedVideo('c'), undefined)
})

test('an old answer is not used', async (t) => {
  t.mock.timers.enable({ apis: ['Date'] })
  askForVideo('d', async () => ({}))
  t.mock.timers.tick(61 * 60 * 1000)
  assert.equal(takeAskedVideo('d'), undefined)
})
