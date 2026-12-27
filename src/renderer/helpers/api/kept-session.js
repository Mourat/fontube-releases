const LIFETIME = 60 * 60 * 1000

let kept = null
let until = 0

/**
 * What a page of YouTube has told once, as in a browser with an open tab. The next videos then need a single request
 * instead of a page, a new proof of the browser and a request
 * @param {{ ytConfig: object, playerId: string | undefined }} session
 */
export function keepSession(session, now = Date.now()) {
  kept = session
  until = now + LIFETIME
}

export const getKeptSession = (now = Date.now()) => now < until ? kept : null

/** YouTube doubts some of the sessions from their first video on, and stops their later videos. A new one mostly helps */
export function forgetSession() {
  kept = null
}
