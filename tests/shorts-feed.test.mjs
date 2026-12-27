import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { beforeEach, test } from 'node:test'

const source = readFileSync(new URL('../src/renderer/helpers/api/shorts.js', import.meta.url), 'utf8')
let start = 0
/** Every import is a new start of the app */
const startApp = () => import(`data:text/javascript,${encodeURIComponent(`${source}// ${start++}`)}`)

const feed = { new: [['a'], 'one'], one: [['b', 'c'], 'two'], two: [['d'], 'three'], three: [['e'], undefined] }
let asked, saved

beforeEach(() => {
  asked = []
  saved = {}
  globalThis.localStorage = { getItem: key => saved[key] ?? null, setItem: (key, value) => { saved[key] = value }, removeItem: key => { delete saved[key] } }
  globalThis.fetch = async (_, { body }) => {
    const place = JSON.parse(body).continuation ?? 'new'
    asked.push(place)
    if (!feed[place]) { return { ok: false, status: 400 } }
    const [ids, token] = feed[place]
    return { ok: true, json: async () => ({
      entries: ids.map(videoId => ({ command: { reelWatchEndpoint: { videoId } } })),
      continuationEndpoint: token && { continuationCommand: { token } }
    }) }
  }
})

test('the next start shows what is not seen yet, then goes on from the last place', async () => {
  const first = await startApp()
  assert.equal(await first.getNearShort(undefined, 1, {}), 'a')
  assert.equal(await first.getNearShort('a', 1, {}), 'b')
  assert.equal(await first.getNearShort('b', -1, {}), 'a')

  const second = await startApp()
  assert.equal(await second.getNearShort(undefined, 1, { b: {} }), 'c')
  assert.deepEqual(asked, ['new', 'one'])
  assert.equal(await second.getNearShort('c', 1, {}), 'd')
  assert.deepEqual(asked, ['new', 'one', 'two'])
})

test('watched shorts are left out while there are others', async () => {
  assert.equal(await (await startApp()).getNearShort(undefined, 1, { a: {}, b: {}, c: {} }), 'd')
  saved = {}
  assert.equal(await (await startApp()).getNearShort(undefined, 1, { a: {}, b: {}, c: {}, d: {}, e: {} }), 'a')
})

test('a place that YouTube does not know any more gives a new feed', async () => {
  saved.shortsContinuation = 'old'
  assert.equal(await (await startApp()).getNearShort(undefined, 1, {}), 'a')
  assert.deepEqual(asked, ['old', 'new'])

  delete feed.new
  saved = {}
  await assert.rejects((await startApp()).getNearShort(undefined, 1, {}), /Shorts: 400/)
})
