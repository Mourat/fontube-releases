/** After this time the addresses of a video can be too old */
const LIFETIME = 60 * 60 * 1000

/**
 * What YouTube told about the videos of the last previews, so that the page of such a video asks for nothing.
 * This file has no imports, so that the tests can use it without a build.
 * @type {Map<string, { time: number, video: Promise<object> }>}
 */
const asked = new Map()

/**
 * @param {string} id
 * @param {(id: string) => Promise<object>} load
 * @returns {Promise<object>}
 */
export function askForVideo(id, load) {
  const known = asked.get(id)
  if (known && Date.now() - known.time < LIFETIME) { return known.video }

  if (asked.size >= 4) { asked.delete(asked.keys().next().value) }
  const entry = { time: Date.now(), video: load(id) }
  asked.set(id, entry)

  const forget = () => { if (asked.get(id) === entry) { asked.delete(id) } }
  // A refusal is an answer, not an error. Kept, it would still be shown when the block is gone
  entry.video.then(({ info }) => { if (info?.playability_status?.status === 'LOGIN_REQUIRED') { forget() } }, forget)
  return entry.video
}

/**
 * @param {string} id
 * @returns {Promise<object> | undefined}
 */
export function takeAskedVideo(id) {
  const entry = asked.get(id)
  asked.delete(id)
  return entry && Date.now() - entry.time < LIFETIME ? entry.video : undefined
}
