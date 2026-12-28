const API = 'https://www.youtube.com/youtubei/v1/reel/reel_watch_sequence?prettyPrint=false'

/** Ids of the shorts of this tab, in the order the user goes through them */
const queue = []

/** The channel of a short, once it is known: the feed names only that of the first short of an answer */
const channels = new Map()

/** Shorts from a link or a page of a channel. These are shown even when their channel is hidden */
const openedByUser = new Set()

/**
 * @param {string} id
 * @param {string} channelId
 */
export function setShortChannel(id, channelId) { channels.set(id, channelId) }

/** @param {string} id */
export function isOpenedByUser(id) { return openedByUser.has(id) }

/** A new feed always starts with the same popular shorts, so the next start of the app goes on from the last place */
const PLACE = 'shortsContinuation'
let continuation = null

/** The shorts that YouTube has sent but the user has not seen yet: the next start shows one without a request */
const UNSEEN = 'shortsUnseen'

/** The last short that the user has seen: the page without an address goes on after it */
let last

/** @type {Promise<string | undefined> | null} the short that waits for the user, see prepareFirstShort() */
let first = null

/** @returns {Promise<string[]>} */
async function loadMore() {
  continuation ??= localStorage.getItem(PLACE)
  const response = await fetch(API, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    // The user cannot turn to another short while this waits
    signal: AbortSignal.timeout(10_000),
    body: JSON.stringify({
      context: { client: { clientName: 'WEB', clientVersion: '2.20260901.00.00' } },
      // "CA8=" asks for a new feed that does not start from a certain short
      ...continuation ? { continuation } : { sequenceParams: 'CA8%3D' }
    })
  })
  if (!response.ok) {
    // The place can be too old. The next request asks for a new feed
    const wasNewFeed = !continuation
    continuation = null
    localStorage.removeItem(PLACE)
    if (wasNewFeed) { throw new Error(`Shorts: ${response.status}`) }
    return []
  }

  const { entries = [], continuationEndpoint } = await response.json()
  for (const { command } of entries) {
    const video = command?.reelWatchEndpoint?.unserializedPrefetchData?.playerResponse?.videoDetails
    if (video?.channelId) { setShortChannel(video.videoId, video.channelId) }
  }
  const ids = entries
    .map(entry => entry.command?.reelWatchEndpoint?.videoId)
    .filter(id => id && !queue.includes(id))

  continuation = continuationEndpoint?.continuationCommand?.token ?? null
  if (continuation) { localStorage.setItem(PLACE, continuation) } else { localStorage.removeItem(PLACE) }
  return ids
}

/**
 * @param {string} [current] without it: the first short to show
 * @param {1 | -1} step
 * @param {Record<string, object>} watched the history by id: these are left out while there are others
 * @param {Set<string>} [hidden] ids of the channels that are left out
 * @returns {Promise<string | undefined>}
 */
export async function getNearShort(current, step, watched, hidden) {
  if (!current && first) {
    const ready = first
    first = null
    try { return await ready } catch { /* the usual way then */ }
  }

  // A short from another page comes before the one that is ready
  if (current && !queue.includes(current)) {
    openedByUser.add(current)
    first ? queue.unshift(current) : queue.push(current)
  }
  if (current) {
    first = null
    last = current
  }

  if (!current && queue.length === 0) {
    queue.push(...JSON.parse(localStorage.getItem(UNSEEN) ?? '[]').filter(id => !watched[id]))
    if (queue.length > 0) { return queue[0] }
  }

  let index = queue.indexOf(current ?? last) + step
  const seen = []
  const passHidden = () => { while (hidden?.has(channels.get(queue[index]))) { index += step } }
  passHidden()
  // The first answers hold a single short, and all of an answer can be watched, so one request can be too little
  for (let i = 0; index >= queue.length && i < 5; i++) {
    for (const id of await loadMore()) { (watched[id] ? seen : queue).push(id) }
    passHidden()
  }
  // A watched one is better than nothing
  if (index >= queue.length) {
    queue.push(...seen)
    passHidden()
  }

  if (step === 1) { localStorage.setItem(UNSEEN, JSON.stringify(queue.slice(index))) }
  return queue[index]
}

/**
 * Gets the first short ready while the user looks at another page
 * @param {Record<string, object>} watched
 * @param {(id: string) => Promise<object>} load
 * @param {Set<string>} [hidden]
 */
export function prepareFirstShort(watched, load, hidden) {
  if (first || queue.length > 0) { return }
  first = getNearShort(undefined, 1, watched, hidden)
  first.then(id => { if (id) { preloadShort(id, load) } }, () => { first = null })
}

/** @param {string} videoId */
export function getShortPicture(videoId) {
  return `https://i.ytimg.com/vi/${videoId}/oardefault.jpg`
}

/**
 * For the `load` event of a picture. Not every short has an upright one:
 * YouTube answers with a grey one, 120 pixels wide, that loads without an error
 * @param {Event} event
 */
export function replaceGreyPicture({ target }) {
  const url = target.src.replace('oardefault', 'hqdefault')
  if (target.naturalWidth <= 120 && target.src !== url) { target.src = url }
}

/** After this time the addresses of a video can be too old */
const PRELOAD_LIFETIME = 60 * 60 * 1000

/** @type {Map<string, { time: number, info: Promise<object> }>} */
const preloaded = new Map()

/**
 * Asks for the next short while the current one plays. Only one: many requests make YouTube block the address
 * @param {string} id
 * @param {(id: string) => Promise<object>} load
 */
export async function preloadShort(id, load) {
  if (preloaded.has(id)) { return }

  // More than one is kept, so that a step back does not ask for the same one again
  if (preloaded.size >= 4) { preloaded.delete(preloaded.keys().next().value) }
  const info = load(id).then((video) => {
    const channelId = video?.info?.basic_info?.channel_id
    if (channelId) { setShortChannel(id, channelId) }
    return video
  })
  const short = { time: Date.now(), info }
  preloaded.set(id, short)

  let failed
  try {
    // A refusal is an answer, not an error. Kept, it would still be shown when the block is gone
    failed = (await short.info).info?.playability_status?.status === 'LOGIN_REQUIRED'
  } catch {
    failed = true
  }
  if (failed && preloaded.get(id) === short) { preloaded.delete(id) }
}

/**
 * Connects to the server of a short that is asked for already, while the page still moves. Sends no request
 * @param {string} id
 */
export async function connectToShort(id) {
  const { info } = await getPreloadedShort(id) ?? {}
  const address = info?.streaming_data?.server_abr_streaming_url
  if (!address) { return }

  const link = document.createElement('link')
  link.rel = 'preconnect'
  link.crossOrigin = 'anonymous'
  link.href = new URL(address).origin
  document.head.append(link)
  setTimeout(() => link.remove(), 10_000)
}

/**
 * @param {string} id
 * @returns {Promise<object> | undefined}
 */
export function getPreloadedShort(id) {
  const short = preloaded.get(id)
  if (short && Date.now() - short.time < PRELOAD_LIFETIME) { return short.info }
  preloaded.delete(id)
}

/**
 * @param {string} id
 * @returns {Promise<object> | undefined}
 */
export function takePreloadedShort(id) {
  const info = getPreloadedShort(id)
  preloaded.delete(id)
  return info
}
