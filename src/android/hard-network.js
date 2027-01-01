/** The mode for networks that disturb the connections to YouTube, see HardNetwork.kt */

import { reactive } from 'vue'
import { listen, send } from './bridge'

export const hardNetwork = reactive({
  on: false,
  /** Not with a very old WebView */
  possible: false,
  /** @type {'' | 'tuning' | 'ready' | 'partly' | 'failed'} */
  state: '',
  done: 0,
  total: 0,
  /** Only YouTube does not answer: ask the user */
  offered: false
})

listen('hardNetwork', ({ offer, ...now }) => {
  Object.assign(hardNetwork, now)
  if (offer) { hardNetwork.offered = true }
})
send('hardNetwork')

/** @param {boolean} on */
export const switchHardNetwork = (on) => send('hardNetwork', { on })

export const tuneAgain = () => send('hardNetworkAgain')

/** Opens Android's window for sending a text */
export const sendReport = () => send('hardNetworkReport')

const PATIENCE = 6000

/**
 * Lets Android look whether only YouTube is out of reach when a request gets no answer
 * @template T
 * @param {Promise<T>} request
 * @returns {Promise<T>}
 */
export function watchAnswer(request) {
  if (hardNetwork.on) { return request }
  const look = () => send('hardNetworkWhy')
  const timer = setTimeout(look, PATIENCE)
  // Not for a request that the app gave up itself
  request.then(() => {}, ({ name }) => { if (name !== 'AbortError' && name !== 'TimeoutError') { look() } }).finally(() => clearTimeout(timer))
  return request
}
