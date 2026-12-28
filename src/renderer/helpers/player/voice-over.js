import { reactive } from 'vue'

import i18n from '../../i18n/index'
import store from '../../store/index'
import { loadSound } from '../downloads'
import { showToast } from '../utils'
import { setGain } from './sound'

const SYNC_INTERVAL = 500
const MAX_DRIFT = 0.4
/** The limit of the service */
const MAX_DURATION = 4 * 60 * 60
const MAX_CHECKS = 40
const VIDEO_EVENTS = ['play', 'playing', 'pause', 'waiting', 'seeking', 'ratechange', 'volumechange']

/** The videos whose sound is on its way to Yandex, they go on when another video is opened @type {Map<string, Promise<boolean>>} */
const orders = new Map()

/**
 * Yandex voice-over: a second player plays the translated voice along with the video, over its quieter own sound.
 * @param {() => HTMLVideoElement | undefined} getVideo the element changes when the player starts again
 * @param {() => string} getTitle
 */
export function useVoiceOver(getVideo, getTitle) {
  /** @type {{status: 'off' | 'loading' | 'absent' | 'waiting' | 'playing' | 'unavailable' | 'failed', isLive: boolean, needsAccount: boolean}} */
  const state = reactive({ status: 'off', isLive: false, needsAccount: false })

  /** @type {HTMLAudioElement | null} */
  let voice = null
  let voiceFile = ''
  /** @type {HTMLVideoElement | undefined} */
  let video
  let syncTimer = null
  let requestTimer = null
  /** @type {{videoId: string, duration: number, isLive: boolean}} */
  let current
  /** Changed by every start and stop, so that an old answer is dropped */
  let run = 0

  /**
   * @param {string} videoId
   * @param {number} duration
   * @param {'off' | 'yandex' | 'live'} mode
   */
  function start(videoId, duration, mode) {
    stop()

    if (mode === 'off') { return }
    if (!(duration > 0 && duration <= MAX_DURATION)) {
      state.status = 'unavailable'
      return
    }

    state.status = 'loading'
    current = { videoId, duration, isLive: mode === 'live' }
    request(run, videoId, duration, mode === 'live', 0)
  }

  /**
   * Asks Yandex for a translation that nobody has yet
   * @param {import('../../views/Watch/Watch').SabrData} sabrData
   */
  function order(sabrData) {
    const video = current
    const title = getTitle()
    const result = loadSound(video.videoId, sabrData)
      .then(audio => waitForYandex({ ...video, title, audio }))
      .catch(error => {
        console.error('Yandex did not get the sound', error)
        showToast(i18n.global.t('YouDesk.Translation failed'))
        return false
      })
      .finally(() => orders.delete(video.videoId))
    orders.set(video.videoId, result)
    follow(run, video, result)
  }

  /** @param {{videoId: string, duration: number, isLive: boolean, title: string, audio?: Uint8Array}} order */
  function waitForYandex({ title, ...order }) {
    const { t } = i18n.global
    return window.ftElectron.orderTranslation({
      ...order,
      texts: { title, ready: t('YouDesk.Translation ready'), failed: t('YouDesk.Translation failed'), waiting: t('YouDesk.Translation waiting') }
    })
  }

  /**
   * @param {number} currentRun
   * @param {{videoId: string, duration: number, isLive: boolean}} video
   * @param {Promise<boolean>} result
   */
  async function follow(currentRun, { videoId, duration, isLive }, result) {
    state.status = 'waiting'
    await result
    // Without a translation the answer tells whether another order makes sense
    if (currentRun === run) { request(currentRun, videoId, duration, isLive, 0) }
  }

  async function request(currentRun, videoId, duration, isLive, checks) {
    let translation
    try {
      translation = await window.ftElectron.translateVideo(videoId, duration, isLive)
    } catch (error) {
      console.error('No voice-over', error)
    }
    if (currentRun !== run) { return }

    state.needsAccount = translation?.needsAccount ?? false
    if (translation?.url && translation.language !== 'ru') {
      play(translation.url)
      state.isLive = translation.isLive
    }

    if (!voice && !translation?.url && (orders.has(videoId) || translation?.isLater)) {
      const video = { videoId, duration, isLive }
      follow(currentRun, video, orders.get(videoId) ?? waitForYandex({ ...video, title: getTitle() }))
    } else if (translation?.isLater && checks < MAX_CHECKS) {
      const pause = Math.max(10, Math.min(translation.remaining, 60))
      requestTimer = setTimeout(() => request(currentRun, videoId, duration, isLive, checks + 1), pause * 1000)
    } else if (!voice) {
      state.status = translation?.canOrder ? 'absent' : translation?.hasFailed ? 'failed' : 'unavailable'
    }
  }

  /** @param {string} url */
  function play(url) {
    // The rest is a signature, new in every answer
    const file = url.split('?')[0]
    if (file === voiceFile) { return }

    voiceFile = file
    voice ??= createVoice()
    voice.src = url
    sync()
  }

  function createVoice() {
    const audio = new Audio()
    audio.preload = 'auto'
    audio.addEventListener('canplay', () => {
      if (audio !== voice) { return }
      state.status = 'playing'
      sync()
    })
    audio.addEventListener('error', () => {
      if (audio !== voice) { return }
      console.error('The voice-over does not play', audio.error)
      stop()
      state.status = 'unavailable'
    })
    return audio
  }

  function followVideo() {
    const current = getVideo()
    if (current === video) { return }

    VIDEO_EVENTS.forEach(event => {
      video?.removeEventListener(event, sync)
      current?.addEventListener(event, sync)
    })
    video = current
  }

  /** Follow the video: its pause, position, speed and volume */
  function sync() {
    clearTimeout(syncTimer)
    if (!voice) { return }

    followVideo()
    syncTimer = setTimeout(sync, SYNC_INTERVAL)
    if (!video || state.status !== 'playing') { return }

    setGain(video, 'voiceOver', store.getters.getVoiceOverOriginalVolume / 100)
    voice.volume = video.muted ? 0 : video.volume * store.getters.getVoiceOverVolume / 100
    voice.playbackRate = video.playbackRate

    // The voice can be shorter than the video
    const isInside = !(video.currentTime >= voice.duration)
    // While the voice loads, its position stands still
    if (isInside && !voice.seeking && Math.abs(voice.currentTime - video.currentTime) > MAX_DRIFT) {
      voice.currentTime = video.currentTime
    }

    const isPlaying = isInside && !video.paused && !video.seeking && video.readyState > 2
    if (isPlaying && voice.paused) {
      voice.play().catch(() => { /* paused again before it started */ })
    } else if (!isPlaying && !voice.paused) {
      voice.pause()
    }
  }

  function stop() {
    run++
    clearTimeout(syncTimer)
    clearTimeout(requestTimer)
    Object.assign(state, { status: 'off', isLive: false, needsAccount: false })
    voiceFile = ''

    if (voice) {
      voice.pause()
      voice.removeAttribute('src')
      voice.load()
      voice = null
    }
    if (video) {
      VIDEO_EVENTS.forEach(event => video.removeEventListener(event, sync))
      setGain(video, 'voiceOver', 1)
      video = undefined
    }
  }

  return { state, start, stop, order }
}
