/** The same functions as src/preload/interface.js gives the pages on a computer. This file runs before the pages. */

import './decoders'
import './media'
import { ask, listen, send } from './bridge'
import { findRelease } from './update'
import * as account from '../main/account'
import * as yandex from '../main/yandex'

const nothing = () => {}

let startsPaused = false

/** @type {{url: string, version: string} | null} */
let update = null
let openUrl = nothing
/** The code of YouTube's token script, read once */
let tokenScript = null

/** @param {string} videoId @returns {{ url: string, mode: 'yandex' | 'live', from: string, to: string } | null} */
function getSavedVoice(videoId) {
  // Later: it needs the pages
  const { addressOf, getSaved } = require('./offline/offline')
  const { voiceLanguageOf } = require('./offline/rules')
  const saved = getSaved('video', videoId)
  const url = saved && addressOf(saved, 'voice')
  return url ? { url, mode: saved.isVoiceLive ? 'live' : 'yandex', from: saved.voiceFrom ?? '', to: voiceLanguageOf(saved) } : null
}

/** The kept voice that plays now */
let voiceBlob = ''

/** An <audio> gets nothing from the files of the app: WebView lets it wait without an end. So it plays from the memory. @param {string} url */
async function loadSavedVoice(url) {
  const response = await fetch(url)
  if (!response.ok) { throw new Error(`Answer ${response.status}`) }
  URL.revokeObjectURL(voiceBlob)
  voiceBlob = URL.createObjectURL(await response.blob())
  return voiceBlob
}

window.ftElectron = {
  /** After a TV the phone waits for the person */
  startPausedOnce: () => { startsPaused = true },
  takeStartPaused: () => {
    const result = startsPaused
    startsPaused = false
    return result
  },
  getSystemLocale: async () => navigator.language,
  isWaylandPlatform: async () => false,
  // There is only one window
  openInNewWindow: (path, query) => { location.hash = `#${path}${query ? `?${new URLSearchParams(query)}` : ''}` },

  startPowerSaveBlocker: () => send('awake', { on: true }),
  stopPowerSaveBlocker: () => send('awake', { on: false }),

  share: text => send('share', { text }),
  requestPiP: () => send('pip'),
  leftPictureInPicture: nothing,
  requestFullscreen: () => document.querySelector('video.player')?.ui.getControls().toggleFullScreen(),

  playerCacheGet: async (key) => (await (await caches.open('player')).match(cacheAddress(key)))?.arrayBuffer(),
  playerCacheSet: async (key, value) => {
    // Only the newest player of YouTube is of use
    await caches.delete('player')
    await (await caches.open('player')).put(cacheAddress(key), new Response(value))
  },

  generatePoToken: async (videoId, context, initialAttestationData, ytConfig) => {
    tokenScript ??= (await (await fetch('botGuardScript.js')).text()).replace(/export\{(\w+) as default\};?/, ';window.makeToken=$1;')
    return await ask('token', {
      script: `(async()=>{const answer=(data)=>fontubeToken.postMessage(JSON.stringify(data));try{${tokenScript}
        answer({token:await window.makeToken("${videoId}",${context},${initialAttestationData},${ytConfig})})}catch(error){answer({error:String(error)})}})()`
    })
  },

  /** Fails when there was no generatePoToken() before */
  mintPoToken: (video) => ask('mint', { video }),

  getAccount: async () => account.getAccountState(),
  startSignIn: account.startSignIn,
  cancelSignIn: account.cancelSignIn,
  signOut: account.signOut,
  handleAccountChanged: account.onAccountChange,
  accountRequest: account.accountRequest,
  reportWatched: (...details) => { account.reportWatched(...details).catch(error => console.error('The history was not updated', error)) },

  getYandexAccount: async () => yandex.getYandexState(),
  startYandexSignIn: yandex.startYandexSignIn,
  finishYandexSignIn: yandex.finishYandexSignIn,
  signOutOfYandex: async () => yandex.signOutOfYandex(),
  /** The voice that was kept with a video needs no Yandex */
  translateVideo: async (video) => {
    const saved = getSavedVoice(video.videoId)
    return saved && saved.to === video.to && saved.from === video.from && (saved.mode === 'live' || !video.isLive || !navigator.onLine)
      ? { url: await loadSavedVoice(saved.url), language: '', isLive: saved.mode === 'live', needsAccount: false }
      : await yandex.translateVideo(video)
  },
  orderTranslation: yandex.orderTranslation,
  getTranslationOrder: async (videoId) => getSavedVoice(videoId) ?? yandex.getTranslationOrder(videoId),

  checkForUpdate: async () => {
    update = await findRelease()
    return update?.version ?? null
  },
  installUpdate: () => ask('update', { url: update.url }),

  relaunch: () => location.reload(),
  getNavigationHistory: async () => [],

  handleOpenUrl: (handler) => {
    openUrl = handler
    send('ready')
  }
}

// What a phone has no use for: windows, the proxy, zoom, an external player, and the messages between windows
for (const name of [
  'enableProxy', 'disableProxy', 'setZoomFactor', 'openInExternalPlayer',
  'handleOpenInExternalPlayerResult', 'handleChangeView', 'handleUpdateSearchInputText', 'handleSyncSettings', 'handleSyncHistory',
  'handleSyncSearchHistory', 'handleSyncProfiles', 'handleSyncPlaylists', 'handleSyncSubscriptionCache'
]) { window.ftElectron[name] = nothing }

// Without the first message Android would stop the app in the background before Yandex is ready
yandex.translationEvents.onWait = (orders) => send('translating', orders.length > 0 ? { title: orders[0].texts.waiting, text: orders.map(({ texts }) => texts.title).join(', ') } : {})
yandex.translationEvents.onEnd = ({ videoId, texts }, isReady) => send('translated', {
  title: isReady ? texts.ready : texts.failed,
  text: texts.title,
  url: `https://www.youtube.com/watch?v=${videoId}`
})

/** @param {string} key */
const cacheAddress = (key) => new URL(`player-cache/${encodeURIComponent(key)}`, location.href).toString()

listen('address', url => openUrl(url))
listen('theme', theme => { document.body.dataset.systemTheme = theme })
listen('pip', active => { document.documentElement.classList.toggle('pictureInPicture', active) })
// Android draws the scroll bar over the whole page. It has to begin under what stays in its place
let pinned = 0
addEventListener('scroll', () => {
  const size = document.querySelector('#app .chips')?.offsetHeight ?? 0
  if (size !== pinned) { send('pinned', { size: pinned = size }) }
}, { passive: true })

listen('insets', ({ keyboard, ...insets }) => {
  for (const [side, size] of Object.entries(insets)) { document.documentElement.style.setProperty(`--inset-${side}`, `${size}px`) }
  document.documentElement.classList.toggle('keyboardOpen', keyboard)
})
