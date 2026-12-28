/** A TV plays the video from YouTube itself, and the phone is its remote. The other side is Cast.kt. */

import { reactive, ref } from 'vue'

import i18n from '../renderer/i18n/index'
import { showToast } from '../renderer/helpers/utils'
import { ask, listen, send } from './bridge'

export const cast = reactive({
  /** Name of the TV that is connected @type {string | null} */
  tv: null,
  video: '',
  playing: false,
  loading: false,
  position: 0,
  duration: 0,
  /** 0 to 100, -1 until the TV has told it */
  volume: -1
})

/** @type {import('vue').Ref<{ id: string, name: string, near: boolean }[]>} */
export const tvs = ref([])
export const isCastOpen = ref(false)
/** The video that the TV was asked for. What it played before is still on its way */
let wanted = ''
let heard = { position: 0, time: 0 }

function hear(state) {
  Object.assign(cast, state)
  heard = { position: cast.position, time: performance.now() }
}

listen('tvs', (list) => { tvs.value = list })
listen('cast', (state) => {
  if (cast.tv === null) {
    // While it connects, the TV tells its volume
    if (state !== null) { cast.volume = state.volume }
    return
  }
  if (state === null) {
    showToast(i18n.global.t('YouDesk.TV gone'))
    cast.tv = null
  } else if (!wanted || state.video === wanted) {
    wanted = ''
    hear(state)
  }
})

// The TV tells its position only when something changes
setInterval(() => {
  if (cast.tv === null || !cast.playing) { return }
  const position = heard.position + (performance.now() - heard.time) / 1000
  cast.position = cast.duration > 0 ? Math.min(position, cast.duration) : position
}, 500)

/** @param {string} id one of `tvs` */
export async function connectTv(id) {
  cast.volume = -1
  const tv = await ask('castConnect', { tv: id })
  hear({ tv, video: '', playing: false, loading: true, position: 0, duration: 0 })
}

/** The position stays: the phone goes on from there */
export function disconnectTv() {
  cast.tv = null
  send('castStop')
}

/**
 * @param {string} video
 * @param {number} position
 */
export function playOnTv(video, position) {
  wanted = video
  hear({ video, playing: false, loading: true, position, duration: 0 })
  send('castPlay', { video, position })
}

const command = (command, values = {}) => send('castCommand', { command, values })

export function togglePlayOnTv() {
  command(cast.playing ? 'pause' : 'play')
  hear({ playing: !cast.playing })
}

/** @param {number} position */
export function seekOnTv(position) {
  command('seekTo', { newTime: String(Math.round(position)) })
  hear({ position })
}

/** @param {number} volume */
export function setTvVolume(volume) {
  command('setVolume', { volume: String(volume) })
  cast.volume = volume
}
