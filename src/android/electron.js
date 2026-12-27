/** The few parts of Electron that src/main/account.js and src/main/yandex.js use */

import { ask, send } from './bridge'

export const app = {
  getPath: () => '',
  getLocaleCountryCode: () => new Intl.Locale(navigator.language).region ?? ''
}

/** Android keeps the files of an app away from the others, and encrypts the storage */
export const safeStorage = { isEncryptionAvailable: () => false }

export const shell = { openExternal: async (url) => send('open', { url }) }

export const session = { defaultSession: { fetch: nativeFetch } }

/**
 * A request without the limits of a page: any header, any address
 * @param {string} url
 * @param {RequestInit} [options]
 */
async function nativeFetch(url, options = {}) {
  // Turns every kind of body into bytes and knows its type
  const request = new Request('https://body.invalid', { method: 'POST', body: options.body ?? '' })
  const type = options.body === undefined ? null : request.headers.get('Content-Type')
  const body = options.body === undefined ? undefined : new Uint8Array(await request.arrayBuffer()).toBase64()

  const answer = await ask('fetch', {
    method: options.method ?? 'GET',
    url,
    headers: { 'User-Agent': navigator.userAgent, ...type && { 'Content-Type': type }, ...options.headers },
    body
  })
  const isEmpty = [204, 205, 304].includes(answer.status)
  return new Response(isEmpty ? null : Uint8Array.fromBase64(answer.body), { status: answer.status, headers: { 'Content-Type': answer.type } })
}
