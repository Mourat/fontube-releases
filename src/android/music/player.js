/** The queue of the songs and what the user does with it */

import { computed, shallowReactive, watch } from 'vue'

import i18n from '../../renderer/i18n/index'
import { showToast } from '../../renderer/helpers/utils'
import { setMusic } from '../media'
import { hasVideo, pageRoute } from '../navigation'
import { getMix, getMoreSongs, getSongMix } from './api'
import { nextIndex, shuffleAfter, unshuffle, withoutKnown } from './queue'
import {
  closeSound, forgetSound, getDuration, getPosition, isSoundOpen, listenToSound, pauseSound, playSound, prepareSound, resumeSound, seekSound, SongError
} from './sound'

/** Then the next song is asked for: not at once, because people turn to the next one quickly */
const PREPARE_AFTER = 10
/** So many songs are left when an endless list is asked for more */
const FEW = 3
/** Each is a request, and an address that sends many is blocked */
const FAILURES = 3

/** @typedef {import('./parse').Song} Song */

export const music = shallowReactive({
  /** Never changed, only replaced @type {Song[]} */
  songs: [],
  index: 0,
  /** The name of the album or the list */
  title: '',
  isOpen: false,
  isPlaying: false,
  isLoading: false,
  position: 0,
  duration: 0,
  isShuffled: false,
  /** @type {'off' | 'all' | 'one'} */
  repeat: 'off'
})

/** @type {import('vue').ComputedRef<Song | undefined>} */
export const song = computed(() => music.songs[music.index])
/** Also while it loads: then it starts by itself */
export const isGoing = computed(() => music.isPlaying || music.isLoading)
export const hasNext = computed(() => nextIndex(music.index, music.songs.length, music.repeat) >= 0)

/** The order before the shuffle @type {Song[]} */
let original = []
/** Of an endless list @type {string | null} */
let continuation = null
let failures = 0
/** The song that was loaded once more after an error */
let retried = null
/** Belongs to one list: the answers for an earlier one are dropped */
let list = 0

const { t } = i18n.global

/** @param {number} index @param {number} [position] */
async function open(index, position = 0) {
  music.index = index
  music.position = position
  music.duration = 0
  music.isLoading = true
  hasVideo.value = false
  const { videoId } = song.value
  try {
    if (!await playSound(videoId, position)) { return }
    failures = 0
  } catch (error) {
    if (song.value?.videoId === videoId) { handleError(error) }
    return
  }
  music.isLoading = false
  extend()
}

/** @param {Error} error */
function handleError(error) {
  console.error(error)
  // Another program took the sound, or the user was faster
  if (error.name === 'AbortError' || error.name === 'NotAllowedError') {
    music.isLoading = false
    return
  }

  const { videoId } = song.value
  forgetSound(videoId)
  if (!(error instanceof SongError) && retried !== videoId) {
    retried = videoId
    open(music.index, music.position)
    return
  }

  closeSound()
  music.isLoading = music.isPlaying = false
  if (error.isBlocked) {
    showToast(t('YouDesk.Music blocked'))
  } else if (error instanceof SongError && ++failures < FAILURES && music.index + 1 < music.songs.length) {
    open(music.index + 1)
  } else {
    showToast(`${t('YouDesk.Song does not play')}: ${error.message}`)
  }
}

/** @param {Song[]} songs */
function add(songs) {
  const fresh = withoutKnown(music.songs, songs)
  original.push(...fresh)
  music.songs = [...music.songs, ...fresh]
}

/** More songs for the end of the list. A list of songs that is over goes on with similar ones */
let isExtending = false
async function extend() {
  if (isExtending || music.repeat !== 'off' || music.songs.length - music.index > FEW) { return }
  isExtending = true
  const current = list
  try {
    const more = await (continuation ? getMoreSongs(continuation) : getSongMix(music.songs.at(-1).videoId))
    if (current !== list) { return }
    continuation = more.continuation
    add(more.songs)
  } catch (error) {
    console.warn('No more songs', error)
  } finally {
    isExtending = false
  }
}

/**
 * @param {Song[]} songs
 * @param {{ index?: number, title?: string, isShuffled?: boolean }} [options]
 */
export function playSongs(songs, { index = 0, title = '', isShuffled = false } = {}) {
  list++
  continuation = null
  failures = 0
  retried = null
  original = [...songs]
  music.title = title
  music.isShuffled = isShuffled
  // Any song can be the first one then
  music.songs = isShuffled ? shuffleAfter(songs, -1) : [...songs]
  open(isShuffled ? 0 : index)
}

/** The song, then similar ones without an end @param {Song} first */
export const playMix = (first) => playSongs([first], { title: t('YouDesk.Mix') })

/** The mix of an artist @param {import('./parse').Mix} mix @param {string} title */
export async function playList(mix, title) {
  const { songs, continuation: more } = await getMix(mix)
  if (songs.length === 0) { return }
  playSongs(songs, { title })
  continuation = more
}

/** @param {Song} next @param {boolean} isLast */
export function addToQueue(next, isLast) {
  if (!song.value) {
    playSongs([next])
    return
  }
  // A copy: the same song may stand in the list twice
  const copy = { ...next }
  music.songs = music.songs.toSpliced(isLast ? music.songs.length : music.index + 1, 0, copy)
  original.push(copy)
  showToast(t('YouDesk.Added to queue'))
}

export function togglePlay() {
  if (!song.value) { return }
  if (music.isPlaying) {
    pauseSound()
  } else if (music.isLoading) {
    // It starts by itself
  } else if (isSoundOpen()) {
    hasVideo.value = false
    resumeSound().catch(handleError)
  } else {
    open(music.index, music.position)
  }
}

/** @param {number} index */
export function playAt(index) {
  retried = null
  open(index)
}

export function playNext() {
  const index = nextIndex(music.index, music.songs.length, music.repeat)
  if (index >= 0) { playAt(index) }
}

export function playPrevious() {
  // As everywhere: first to the start of the song
  if (music.position > 5 || music.index === 0) { seek(0) } else { playAt(music.index - 1) }
}

/** @param {number} seconds */
export function seek(seconds) {
  music.position = seconds
  if (isSoundOpen() && !music.isLoading) { seekSound(seconds) }
}

export function toggleShuffle() {
  music.isShuffled = !music.isShuffled
  const current = song.value
  music.songs = music.isShuffled ? shuffleAfter(music.songs, music.index) : unshuffle(music.songs, original)
  music.index = music.songs.indexOf(current)
}

export function toggleRepeat() {
  music.repeat = { off: 'all', all: 'one', one: 'off' }[music.repeat]
}

export function closeMusic() {
  list++
  closeSound()
  Object.assign(music, { songs: [], index: 0, isOpen: false, isPlaying: false, isLoading: false })
}

listenToSound({
  onError: handleError,
  play: () => { music.isPlaying = true },
  pause: () => { music.isPlaying = false },
  durationchange: () => { music.duration = Number.isFinite(getDuration()) ? getDuration() : 0 },
  timeupdate: () => {
    if (music.isLoading) { return }
    music.position = getPosition()
    const next = music.songs[nextIndex(music.index, music.songs.length, music.repeat, true)]
    // A failure says so when its turn comes
    if (next && next !== song.value && music.position > PREPARE_AFTER) { prepareSound(next.videoId).catch(() => {}) }
  },
  ended: () => {
    const index = nextIndex(music.index, music.songs.length, music.repeat, true)
    if (index === music.index) {
      seekSound(0)
      resumeSound()
    } else if (index >= 0) {
      playAt(index)
    } else {
      music.isPlaying = false
    }
  }
})

// Only one of them plays. The queue stays for later
watch([hasVideo, () => pageRoute.path.startsWith('/shorts')], ([isVideo, isShort]) => {
  if ((isVideo || isShort) && song.value) {
    closeSound()
    music.isOpen = music.isLoading = music.isPlaying = false
  }
}, { flush: 'sync' })

/** While a video is open, Android shows that one */
export const isMusicShown = computed(() => !!song.value && !hasVideo.value && !pageRoute.path.startsWith('/shorts'))

const actions = {
  play: () => { if (!music.isPlaying) { togglePlay() } },
  pause: () => { if (music.isPlaying) { togglePlay() } },
  nexttrack: playNext,
  previoustrack: playPrevious,
  seekto: ({ seekTime }) => seek(seekTime)
}
watch(() => isMusicShown.value && {
  // Between two songs too: Android takes the network from an app in the background that plays nothing
  playing: music.isPlaying || music.isLoading,
  title: song.value.title,
  artist: song.value.artist,
  picture: song.value.picture,
  position: music.position,
  duration: music.duration || undefined
}, state => setMusic(state || null, actions))
