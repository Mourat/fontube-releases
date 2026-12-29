<template>
  <div
    v-if="isMusicShown"
    class="musicBar"
  >
    <button
      class="barOpen"
      type="button"
      :aria-label="$t('YouDesk.Open player')"
      @click="music.isOpen = true"
    >
      <img
        class="cover"
        :src="resizePicture(song.picture, 144)"
        alt=""
      >
      <span class="texts">
        <span
          class="title"
          dir="auto"
        >{{ song.title }}</span>
        <span
          class="subtitle"
          dir="auto"
        >{{ song.artist }}</span>
      </span>
    </button>
    <button
      class="barButton"
      type="button"
      :aria-label="playLabel"
      @click="togglePlay"
    >
      <FontAwesomeIcon :icon="['fas', isGoing ? 'pause' : 'play']" />
    </button>
    <button
      class="barButton"
      type="button"
      :aria-label="$t('YouDesk.Next song')"
      :disabled="!hasNext"
      @click="playNext"
    >
      <FontAwesomeIcon :icon="['fas', 'step-forward']" />
    </button>
    <button
      class="barButton"
      type="button"
      :aria-label="$t('Close')"
      @click="closeMusic"
    >
      <FontAwesomeIcon :icon="['fas', 'xmark']" />
    </button>
    <div
      class="barProgress"
      :style="{ inlineSize: `${progress * 100}%` }"
    />
  </div>
  <Transition name="musicUp">
    <div
      v-if="isMusicShown && music.isOpen"
      ref="full"
      class="musicFull"
    >
      <header>
        <button
          class="roundButton"
          type="button"
          :aria-label="$t('Close')"
          @click="music.isOpen = false"
        >
          <FontAwesomeIcon :icon="['fas', 'angle-down']" />
        </button>
        <button
          class="roundButton"
          type="button"
          :aria-label="$t('YouDesk.More')"
          @click="songOfMenu = song"
        >
          <FontAwesomeIcon :icon="['fas', 'ellipsis-v']" />
        </button>
      </header>
      <div class="coverPlace">
        <img
          :key="song.picture"
          class="largeCover"
          :class="{ wide: song.picture.includes('i.ytimg.com') }"
          :src="resizePicture(song.picture, 1080)"
          alt=""
        >
      </div>
      <div class="controls">
        <h2 dir="auto">
          {{ song.title }}
        </h2>
        <button
          class="artistName"
          type="button"
          dir="auto"
          :disabled="!song.artistId"
          @click="openArtist"
        >
          {{ song.artist }}
        </button>
        <div class="songChips">
          <button
            class="songChip"
            type="button"
            @click="send('share', { text: `https://music.youtube.com/watch?v=${song.videoId}` })"
          >
            <FontAwesomeIcon :icon="['fas', 'share-alt']" />
            {{ $t('YouDesk.Share') }}
          </button>
          <button
            class="songChip"
            type="button"
            @click="playMix(song)"
          >
            <FontAwesomeIcon :icon="['fas', 'tower-broadcast']" />
            {{ $t('YouDesk.Mix') }}
          </button>
        </div>
        <input
          class="seek"
          type="range"
          min="0"
          :max="music.duration || 1"
          step="1"
          :value="shownPosition"
          :style="{ '--part': `${(music.duration ? shownPosition / music.duration : 0) * 100}%` }"
          :aria-label="$t('YouDesk.Place in the song')"
          :aria-valuetext="formatDurationAsTimestamp(Math.floor(shownPosition))"
          @input="wanted = Number($event.target.value)"
          @change="finishSeek"
        >
        <div class="times">
          <span>{{ formatDurationAsTimestamp(Math.floor(shownPosition)) }}</span>
          <span>{{ music.duration ? formatDurationAsTimestamp(Math.floor(music.duration)) : song.duration }}</span>
        </div>
        <div class="buttons">
          <button
            class="roundButton"
            type="button"
            :aria-label="$t('YouDesk.Shuffle')"
            :aria-pressed="music.isShuffled"
            @click="toggleShuffle"
          >
            <FontAwesomeIcon :icon="['fas', 'random']" />
          </button>
          <button
            class="roundButton large"
            type="button"
            :aria-label="$t('YouDesk.Previous song')"
            @click="playPrevious"
          >
            <FontAwesomeIcon :icon="['fas', 'step-backward']" />
          </button>
          <button
            class="playButton"
            :class="{ waiting: music.isLoading }"
            type="button"
            :aria-label="playLabel"
            @click="togglePlay"
          >
            <FontAwesomeIcon :icon="['fas', isGoing ? 'pause' : 'play']" />
          </button>
          <button
            class="roundButton large"
            type="button"
            :aria-label="$t('YouDesk.Next song')"
            :disabled="!hasNext"
            @click="playNext"
          >
            <FontAwesomeIcon :icon="['fas', 'step-forward']" />
          </button>
          <button
            class="roundButton repeat"
            :class="music.repeat"
            type="button"
            :aria-label="{ off: $t('YouDesk.Repeat off'), all: $t('YouDesk.Repeat all'), one: $t('YouDesk.Repeat one') }[music.repeat]"
            :aria-pressed="music.repeat !== 'off'"
            @click="toggleRepeat"
          >
            <FontAwesomeIcon :icon="['fas', 'retweet']" />
          </button>
        </div>
      </div>
      <button
        class="upNext"
        type="button"
        @click="isQueueOpen = true"
      >
        {{ $t('YouDesk.Up next') }}
      </button>
    </div>
  </Transition>
  <Transition name="musicUp">
    <div
      v-if="isQueueOpen && isMusicShown"
      ref="queue"
      class="musicQueue"
    >
      <div class="queueSong">
        <button
          class="barOpen"
          type="button"
          :aria-label="$t('YouDesk.Open player')"
          @click="isQueueOpen = false"
        >
          <img
            class="cover"
            :src="resizePicture(song.picture, 144)"
            alt=""
          >
          <span class="texts">
            <span
              class="title"
              dir="auto"
            >{{ song.title }}</span>
            <span
              class="subtitle"
              dir="auto"
            >{{ song.artist }}</span>
          </span>
        </button>
        <button
          class="barButton"
          type="button"
          :aria-label="playLabel"
          @click="togglePlay"
        >
          <FontAwesomeIcon :icon="['fas', isGoing ? 'pause' : 'play']" />
        </button>
      </div>
      <div class="queueSheet">
        <button
          class="queueHead"
          type="button"
          @click="isQueueOpen = false"
        >
          <span>{{ $t('YouDesk.Up next') }}</span>
        </button>
        <p
          v-if="music.title"
          class="queueFrom"
        >
          {{ $t('YouDesk.Playing from') }}
          <b dir="auto">{{ music.title }}</b>
        </p>
        <div
          ref="queueList"
          class="queueList"
        >
          <MusicItem
            v-for="(item, index) in music.songs"
            :key="index"
            :item="{ ...item, number: '', subtitle: item.artist }"
            :is-current="index === music.index"
            @play="playAt(index)"
          />
        </div>
      </div>
    </div>
  </Transition>
  <SongMenu />
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed, ref, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'

import MusicItem from './MusicItem.vue'
import SongMenu from './SongMenu.vue'

import { formatDurationAsTimestamp } from '../../renderer/helpers/utils'
import { ask, send } from '../bridge'
import { closeWithBack } from '../navigation'
import { pullDownToClose } from '../sheets'
import { pageAddress, songOfMenu } from './addresses'
import { mainColor } from './cover-color'
import { resizePicture } from './parse'
import {
  closeMusic, hasNext, isGoing, isMusicShown, music, playAt, playMix, playNext, playPrevious, seek, song, togglePlay, toggleRepeat, toggleShuffle
} from './player'

const { t } = useI18n()
const router = useRouter()

const isQueueOpen = ref(false)
/** The place under the finger @type {import('vue').Ref<number | null>} */
const wanted = ref(null)
const shownPosition = computed(() => wanted.value ?? music.position)
const progress = computed(() => music.duration ? music.position / music.duration : 0)
/** A song that loads starts by itself */
const playLabel = computed(() => isGoing.value ? t('YouDesk.Pause') : t('YouDesk.Play'))

const COLOR_SIZE = 32

/** The background takes the main colour of the cover. Asked for by the app: a page may not read the pixels of another site */
watch(() => song.value?.picture, async (picture) => {
  if (!picture) { return }
  let color = { hue: 0, saturation: 0 }
  try {
    const { type, body } = await ask('fetch', { method: 'GET', url: resizePicture(picture, 60), headers: {} })
    const image = new Image()
    image.src = `data:${type.split(';')[0]};base64,${body}`
    await image.decode()
    const canvas = new OffscreenCanvas(COLOR_SIZE, COLOR_SIZE).getContext('2d')
    canvas.drawImage(image, 0, 0, COLOR_SIZE, COLOR_SIZE)
    color = mainColor(canvas.getImageData(0, 0, COLOR_SIZE, COLOR_SIZE).data)
  } catch (error) {
    console.warn('No colour of the cover', error)
  }
  if (picture === song.value?.picture) { document.documentElement.style.setProperty('--cover-color', `${color.hue} ${color.saturation}%`) }
}, { immediate: true })

function finishSeek() {
  seek(wanted.value)
  wanted.value = null
}

function openArtist() {
  music.isOpen = false
  router.push(pageAddress({ browseId: song.value.artistId }))
}

/** @param {() => boolean} isOpen @param {() => void} close */
function closesWithBack(isOpen, close) {
  let forget = null
  watch(isOpen, (value) => {
    forget?.()
    forget = value ? closeWithBack(close) : null
  })
}
closesWithBack(() => music.isOpen && isMusicShown.value, () => { music.isOpen = false })
closesWithBack(() => isQueueOpen.value, () => { isQueueOpen.value = false })
watch(() => music.isOpen, (isOpen) => { if (!isOpen) { isQueueOpen.value = false } })

const full = useTemplateRef('full')
const queue = useTemplateRef('queue')
const queueList = useTemplateRef('queueList')
watch(full, (element) => { if (element) { pullDownToClose(element, () => { music.isOpen = false }) } })
watch(queue, (element) => {
  if (!element) { return }
  pullDownToClose(element, () => { isQueueOpen.value = false })
  queueList.value.querySelector('.isCurrent')?.scrollIntoView({ block: 'center' })
})

watch(isMusicShown, isShown => document.documentElement.classList.toggle('hasMusic', isShown), { immediate: true })
</script>

<style src="./music.css" />
