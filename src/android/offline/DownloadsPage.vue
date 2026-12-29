<template>
  <div class="downloadsPage">
    <h1>{{ t('YouDesk.Downloads') }}</h1>
    <p
      v-if="note"
      class="offlineNote"
      role="status"
    >
      {{ note }}
    </p>
    <template v-if="playlists.length > 0">
      <h2>{{ t('YouDesk.Music') }}</h2>
      <RouterLink
        v-for="{ id, title, saved, all } in playlists"
        :key="id"
        class="savedPlaylist"
        :to="`/music/playlist/${id}`"
      >
        <FontAwesomeIcon :icon="['fas', 'yt-music-video']" />
        <span
          class="savedTitle"
          dir="auto"
        >{{ title }}</span>
        <span class="savedText">{{ t('YouDesk.Songs saved', { count: saved, all }) }}</span>
      </RouterLink>
      <h2>{{ t('YouDesk.Videos') }}</h2>
    </template>
    <div
      v-for="item in savedVideos"
      :key="item.id"
      class="savedVideo"
    >
      <component
        :is="item.state === 'done' ? RouterLink : 'div'"
        class="savedMain"
        :to="`/watch/${item.id}`"
      >
        <span class="savedPicture">
          <img
            v-if="addressOf(item, 'picture') || item.picture"
            :src="addressOf(item, 'picture') || item.picture"
            alt=""
          >
          <span
            v-if="item.duration"
            class="savedLength"
          >{{ formatDurationAsTimestamp(item.duration) }}</span>
        </span>
        <span class="savedTexts">
          <span
            class="savedTitle"
            dir="auto"
          >{{ item.title }}</span>
          <span
            class="savedText"
            dir="auto"
          >{{ item.author }}</span>
          <span class="savedText">{{ stateOf(item) }}</span>
          <span
            v-if="item.state === 'done'"
            class="savedText"
          >{{ t('YouDesk.File for players', { state: fileStateOf(item) }) }}</span>
        </span>
      </component>
      <button
        class="savedMore"
        type="button"
        :aria-label="t('YouDesk.More')"
        @click="chosen = item"
      >
        <FontAwesomeIcon :icon="['fas', 'ellipsis-v']" />
      </button>
    </div>
    <p
      v-if="savedVideos.length === 0"
      class="offlineNote"
    >
      {{ t('YouDesk.No downloads') }}
    </p>
    <OfflineSheet
      v-if="chosen"
      :item="chosen"
      @close="chosen = null"
    />
  </div>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { RouterLink } from 'vue-router'

import OfflineSheet from './OfflineSheet.vue'

import { formatDurationAsTimestamp } from '../../renderer/helpers/utils'
import { addressOf, getSaved, offline, savedVideos } from './offline'
import { useOfflineNote } from './note'
import { sizeText } from './size'

const { locale, t } = useI18n()
const note = useOfflineNote()

/** @type {import('vue').ShallowRef<import('./rules').Item | null>} */
const chosen = shallowRef(null)

const playlists = computed(() => Object.values(offline.playlists).filter(({ isOffline }) => isOffline).map(({ id, title, songs }) => (
  { id, title, saved: songs.filter(({ videoId }) => getSaved('song', videoId)).length, all: songs.length }
)))

/** @param {import('./rules').Item} item */
function voiceOf(item) {
  if (item.extras?.includes('voice')) { return t('YouDesk.Has voice') }
  switch (item.voiceState) {
    case 'waiting': return t('YouDesk.Voice waiting')
    case 'failed': return t('YouDesk.Voice failed')
    case 'russian': return t('YouDesk.Voice not needed')
    // It can be added in the menu
    default: return t('YouDesk.No voice')
  }
}

/** @param {import('./rules').Item} item */
function captionsOf(item) {
  switch (item.captionsState) {
    case 'waiting': return t('YouDesk.Captions waiting')
    case 'failed': return t('YouDesk.Captions failed')
    case 'partial': return t('YouDesk.Captions partial')
    case 'none': return t('YouDesk.Captions none')
    // They can be added in the menu
    default: return item.extras?.includes('captions') ? t('YouDesk.Has captions') : t('YouDesk.No captions')
  }
}

/** @param {number} part */
const percentText = (part) => new Intl.NumberFormat(locale.value, { style: 'percent' }).format(part)

/** The app plays the voice beside the video, other players need it as a track in the file @param {import('./rules').Item} item */
function fileStateOf(item) {
  const hasVoice = item.extras?.includes('voice')
  const isVoiceComing = !hasVoice && item.voiceState === 'waiting'
  const percent = isVoiceComing ? 0 : offline.films[item.id] ?? 0
  if (percent === 100) { return t('YouDesk.File ready') }
  if (percent < 0) { return hasVoice ? t('YouDesk.File without track') : t('YouDesk.File failed') }
  return hasVoice || isVoiceComing ? t('YouDesk.File track progress', { percent: percentText(percent / 100) }) : t('YouDesk.File preparing')
}

/** @param {import('./rules').Item} item */
function stateOf(item) {
  switch (item.state) {
    case 'done':
      return [sizeText(item.size, locale.value), voiceOf(item), captionsOf(item)].filter(Boolean).join(' • ')
    case 'loading':
      return `${t('YouDesk.Downloading')} ${percentText(offline.progress)}`
    case 'failed':
      return `${t('YouDesk.Download failed')}: ${item.error}`
    default:
      return t('YouDesk.Download waiting')
  }
}
</script>
