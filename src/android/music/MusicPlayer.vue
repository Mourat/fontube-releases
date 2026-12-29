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
      <div class="backdrop">
        <img
          :src="resizePicture(song.picture, 120)"
          alt=""
        >
      </div>
      <header>
        <button
          class="roundButton"
          type="button"
          :aria-label="$t('Close')"
          @click="music.isOpen = false"
        >
          <FontAwesomeIcon :icon="['fas', 'angle-down']" />
        </button>
        <span
          class="listName"
          dir="auto"
        >{{ music.title }}</span>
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
      <button
        class="queueHead"
        type="button"
        @click="isQueueOpen = false"
      >
        {{ $t('YouDesk.Up next') }}
        <FontAwesomeIcon :icon="['fas', 'angle-down']" />
      </button>
      <div
        ref="queueList"
        class="queueList"
      >
        <MusicItem
          v-for="(item, index) in music.songs"
          :key="index"
          :item="{ ...item, number: '', subtitle: item.artist }"
          :class="{ playing: index === music.index }"
          @play="playAt(index)"
        />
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
import { closeWithBack } from '../navigation'
import { pullDownToClose } from '../sheets'
import { pageAddress, songOfMenu } from './addresses'
import { resizePicture } from './parse'
import {
  closeMusic, hasNext, isMusicShown, music, playAt, playNext, playPrevious, seek, song, togglePlay, toggleRepeat, toggleShuffle
} from './player'

const { t } = useI18n()
const router = useRouter()

const isQueueOpen = ref(false)
/** The place under the finger @type {import('vue').Ref<number | null>} */
const wanted = ref(null)
const shownPosition = computed(() => wanted.value ?? music.position)
const progress = computed(() => music.duration ? music.position / music.duration : 0)
/** A song that loads starts by itself */
const isGoing = computed(() => music.isPlaying || music.isLoading)
const playLabel = computed(() => isGoing.value ? t('YouDesk.Pause') : t('YouDesk.Play'))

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
  queueList.value.querySelector('.playing')?.scrollIntoView({ block: 'center' })
})

watch(isMusicShown, isShown => document.documentElement.classList.toggle('hasMusic', isShown), { immediate: true })
</script>

<style src="./music.css" />
