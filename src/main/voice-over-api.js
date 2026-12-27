
/**
 * Russian voice-over of a YouTube video by Yandex: the service answers with a link to an MP3 as long as the video.
 * Unofficial protocol (protobuf over HTTPS), as in github.com/FOSWLY/vot.js (MIT). When it stops working,
 * compare KEY, VERSION and the fields of the messages with that library first.
 * This file has no Electron imports, so that the tests can use it.
 */

const YEAR_IN_SECONDS = 31_536_000
const HOST = 'https://api.browser.yandex.ru'
const SESSION_PATH = '/session/create'
const TRANSLATE_PATH = '/video-translation/translate'
const KEY = 'bt8xH3VOlb4mqf0nqAibnDOoiPlXsisf'
const VERSION = '26.11.3.960'
const USER_AGENT = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/154.0.0.0 YaBrowser/26.11.0.0 Safari/537.36'

const Status = {
  FINISHED: 1,
  WAITING: 2,
  LONG_WAITING: 3,
  /** The link has the voice for the first minutes only, the rest comes later */
  PART: 5,
  /** No live voices for this video without an account */
  ACCOUNT_REQUIRED: 7
}

/**
 * @typedef {object} Translation
 * @property {string | null} url the MP3
 * @property {boolean} isLater ask again in `remaining` seconds
 * @property {number} remaining
 * @property {string | undefined} language of the video as the service heard it
 * @property {boolean} isLive the voices sound like the people in the video, not like a reader
 * @property {boolean} needsAccount live voices were asked for, and Yandex wants an account for them
 */

/** @type {{uuid: string, secretKey: string, end: number} | null} */
let voiceSession = null

/**
 * Without live voices, or until they are ready, the answer is the ordinary voice.
 * @param {typeof fetch} fetch
 * @param {{videoId: string, duration: number, isLive: boolean, token?: string}} video
 * @returns {Promise<Translation>}
 */
export async function translate(fetch, { videoId, duration, isLive, token }) {
  if (!isLive) { return describe(await requestTranslation(fetch, videoId, duration, false)) }

  const live = await requestTranslation(fetch, videoId, duration, true, token)
  if (live.url) { return describe(live) }

  const plain = describe(await requestTranslation(fetch, videoId, duration, false))
  const later = describe(live)
  return {
    ...plain,
    ...later.isLater ? { isLater: true, remaining: later.remaining } : {},
    needsAccount: live.status === Status.ACCOUNT_REQUIRED
  }
}

/** @returns {Translation} */
function describe({ status, ...answer }) {
  return {
    ...answer,
    isLater: [Status.PART, Status.WAITING, Status.LONG_WAITING].includes(status),
    needsAccount: false
  }
}

async function requestTranslation(fetch, videoId, duration, isLive, token) {
  if (!voiceSession || Date.now() >= voiceSession.end) { voiceSession = await createSession(fetch) }

  const body = encodeRequest(videoId, duration, isLive)
  const pass = `${voiceSession.uuid}:${TRANSLATE_PATH}:${VERSION}`

  try {
    return decodeTranslation(await post(fetch, TRANSLATE_PATH, body, {
      'Vtrans-Signature': await sign(body),
      'Sec-Vtrans-Sk': voiceSession.secretKey,
      'Sec-Vtrans-Token': `${await sign(pass)}:${pass}`,
      ...token ? { Authorization: `OAuth ${token}` } : {}
    }))
  } catch (error) {
    // The session may be the reason: the next try gets a new one
    voiceSession = null
    throw error
  }
}

async function createSession(fetch) {
  const uuid = crypto.randomUUID().replaceAll('-', '').toUpperCase()
  const body = Buffer.concat([text(1, uuid), text(2, 'video-translation')])
  const fields = decode(await post(fetch, SESSION_PATH, body, { 'Vtrans-Signature': await sign(body) }))
  if (!fields[1]) { throw new Error('No session key') }

  return { uuid, secretKey: fields[1].toString(), end: Date.now() + (fields[2] ?? 0) * 1000 }
}

/** No source language: the service finds it out itself */
export function encodeRequest(videoId, duration, isLive) {
  const length = Buffer.alloc(8)
  length.writeDoubleLE(duration)

  return Buffer.concat([
    text(3, `https://youtu.be/${videoId}`),
    number(5, 1),
    varint(6 << 3 | 1), length,
    number(7, 1),
    text(14, 'ru'),
    number(15, 1),
    number(16, 2),
    ...isLive ? [number(18, 1)] : []
  ])
}

export function decodeTranslation(message) {
  const fields = decode(message)
  const url = fields[1]?.toString()

  return {
    status: fields[4] ?? 0,
    url: url?.startsWith('https://') ? url : null,
    remaining: fields[5] ?? 0,
    language: fields[8]?.toString(),
    isLive: fields[10] === 1
  }
}

async function post(fetch, path, body, headers) {
  const response = await fetch(HOST + path, {
    method: 'POST',
    credentials: 'omit',
    signal: AbortSignal.timeout(15_000),
    headers: {
      'User-Agent': USER_AGENT,
      Accept: 'application/x-protobuf',
      'Content-Type': 'application/x-protobuf',
      ...headers
    },
    body
  })
  if (!response.ok) { throw new Error(`${path} answered ${response.status}`) }

  return Buffer.from(await response.arrayBuffer())
}

/** @param {string | Buffer} data */
export async function sign(data) {
  const key = await crypto.subtle.importKey('raw', Buffer.from(KEY), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign'])
  return Buffer.from(await crypto.subtle.sign('HMAC', key, Buffer.from(data))).toString('hex')
}

// #region Protobuf: the few field types these messages use

function varint(value) {
  const bytes = []
  while (value > 0x7F) {
    bytes.push(value & 0x7F | 0x80)
    value >>>= 7
  }
  return Buffer.from([...bytes, value])
}

function number(field, value) {
  return Buffer.concat([varint(field << 3), varint(value)])
}

function text(field, value) {
  return Buffer.concat([varint(field << 3 | 2), varint(Buffer.byteLength(value)), Buffer.from(value)])
}

/** @returns {Record<number, number | Buffer>} doubles and floats are left out, no answer needs them */
function decode(message) {
  const fields = {}
  let position = 0

  function readVarint() {
    let value = 0
    for (let factor = 1; position < message.length; factor *= 128) {
      const byte = message[position++]
      value += (byte & 0x7F) * factor
      if (byte < 0x80) { return value }
    }
    throw new Error('Broken message')
  }

  while (position < message.length) {
    const tag = readVarint()
    const field = tag >>> 3

    switch (tag & 7) {
      case 0:
        fields[field] = readVarint()
        break
      case 1:
        position += 8
        break
      case 2: {
        const length = readVarint()
        if (position + length > message.length) { throw new Error('Broken message') }
        fields[field] = message.subarray(position, position + length)
        position += length
        break
      }
      case 5:
        position += 4
        break
      default:
        throw new Error('Broken message')
    }
  }

  return fields
}

// #endregion

/**
 * What the person copied from Yandex may be a token instead of a code: alone, or in the address of the page.
 * @param {string} text
 * @returns {{token: string, expiresIn: number} | null} null: it is a code, those have at most 16 characters
 */
export function parseToken(text) {
  const token = text.match(/access_token=([\w.-]+)/)?.[1] ?? text.match(/^[\w.-]{30,}$/)?.[0]

  return token ? { token, expiresIn: Number(text.match(/expires_in=(\d+)/)?.[1] ?? YEAR_IN_SECONDS) } : null
}
