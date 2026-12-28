import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { beforeEach, test } from 'node:test'

const source = readFileSync(new URL('../src/renderer/helpers/api/shorts.js', import.meta.url), 'utf8')
let start = 0
/** Every import is a new start of the app */
const startApp = () => import(`data:text/javascript,${encodeURIComponent(`${source}// ${start++}`)}`)

let feed
const answers = { new: [['a'], 'one'], one: [['b', 'c'], 'two'], two: [['d'], 'three'], three: [['e'], undefined] }
let asked, saved

beforeEach(() => {
  feed = { ...answers }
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

test('the first short is ready before the user opens the page, and is asked for once', async () => {
  const app = await startApp()
  const loaded = []
  const load = async id => { loaded.push(id); return { info: { playability_status: { status: 'OK' } } } }
  app.prepareFirstShort({}, load)
  app.prepareFirstShort({}, load)
  assert.equal(await app.getNearShort(undefined, 1, {}), 'a')
  assert.deepEqual([loaded, asked], [['a'], ['new']])
  assert.ok(app.getPreloadedShort('a'))

  // Back on the page later: the one after the last that was seen
  assert.equal(await app.getNearShort('a', 1, {}), 'b')
  assert.equal(await app.getNearShort('b', 1, {}), 'c')
  assert.equal(await app.getNearShort(undefined, 1, {}), 'c')
})

test('a short from another page is followed by the one that is ready', async () => {
  const app = await startApp()
  app.prepareFirstShort({}, async () => ({ info: {} }))
  await new Promise(resolve => setTimeout(resolve))
  assert.equal(await app.getNearShort('x', 1, {}), 'a')
})

test('without an answer at the start the page asks again', async () => {
  delete feed.new
  const app = await startApp()
  app.prepareFirstShort({}, async () => {})
  feed.new = [['a'], 'one']
  await new Promise(resolve => setTimeout(resolve))
  assert.equal(await app.getNearShort(undefined, 1, {}), 'a')
})

test('shorts of a hidden channel are left out in both directions, except those that the user opens', async () => {
  const app = await startApp()
  const hidden = new Set(['bad'])
  const load = async id => ({ info: { basic_info: { channel_id: id === 'b' || id === 'd' ? 'bad' : 'good' } } })
  assert.equal(await app.getNearShort('x', 1, {}, hidden), 'a')
  assert.equal(await app.getNearShort('a', 1, {}, hidden), 'b')

  // The channel is known only after the short has loaded
  await app.preloadShort('b', load)
  assert.equal(await app.getNearShort('a', 1, {}, hidden), 'c')
  assert.equal(await app.getNearShort('c', -1, {}, hidden), 'a')
  app.setShortChannel('d', 'bad')
  assert.equal(await app.getNearShort('c', 1, {}, hidden), 'e')
  assert.equal(await app.getNearShort('a', 1, {}, new Set()), 'b')

  assert.deepEqual([app.isOpenedByUser('x'), app.isOpenedByUser('a')], [true, false])
})
