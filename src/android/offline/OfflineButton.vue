<template>
  <button
    class="tonalButton offlineButton"
    type="button"
    :aria-label="t('YouDesk.Download')"
    :aria-haspopup="true"
    @click="isOpen = true"
  >
    <FontAwesomeIcon
      class="icon"
      :icon="['fas', item?.state === 'done' ? 'check' : 'yt-download']"
    />
    <span>{{ label }}</span>
  </button>
  <OfflineSheet
    v-if="isOpen && item"
    :item="item"
    @close="isOpen = false"
  />
  <FtPrompt
    v-else-if="isOpen"
    :label="t('YouDesk.Download')"
    @click="isOpen = false"
  >
    <FtToggleSwitch
      class="offlineSwitch"
      :label="t('YouDesk.With voice')"
      :compact="true"
      :default-value="withVoice"
      @change="setVoice"
    />
    <ul class="list">
      <li
        v-for="{ lines, size } in qualities"
        :key="lines"
      >
        <button
          class="listItem songAction choice"
          type="button"
          :aria-pressed="lines === usual"
          @click="save(lines)"
        >
          <span>{{ `${lines}p` }}<span
            v-if="size"
            class="savedText"
          > {{ size }}</span></span>
          <FontAwesomeIcon
            v-if="lines === usual"
            :icon="['fas', 'check']"
          />
        </button>
      </li>
    </ul>
    <p
      v-if="withVoice"
      class="offlineNote"
    >
      {{ t('YouDesk.Saved with voice') }}
    </p>
  </FtPrompt>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { buildSabrFormat } from 'googlevideo/utils'
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'

import FtPrompt from '../../renderer/components/FtPrompt/FtPrompt.vue'
import FtToggleSwitch from '../../renderer/components/FtToggleSwitch/FtToggleSwitch.vue'
import OfflineSheet from './OfflineSheet.vue'

import { getAudioFormat, getVideoFormats } from '../../renderer/helpers/downloads'
import { showToast } from '../../renderer/helpers/utils'
import { getOffered } from '../relay'
import { getItem, needsWifi, saveItem } from './offline'
import { chooseFormat, linesOf } from './rules'
import { sizeText } from './size'

const LINES = 'offlineLines'
const VOICE = 'offlineVoice'

const props = defineProps({
  /** @type {import('vue').PropType<Pick<import('./rules').Item, 'id' | 'title' | 'author' | 'authorId' | 'authorPicture' | 'picture' | 'published'>>} */
  video: {
    type: Object,
    required: true
  },
  /** @type {import('vue').PropType<'off' | 'yandex' | 'live'>} */
  voice: {
    type: String,
    default: 'off'
  }
})

const { locale, t } = useI18n()
const isOpen = ref(false)
const item = computed(() => getItem('video', props.video.id))

const label = computed(() => {
  switch (item.value?.state) {
    case undefined:
      return t('YouDesk.Download')
    case 'done':
      return t('YouDesk.In downloads')
    case 'failed':
      return t('YouDesk.Download failed')
    default:
      return t('YouDesk.Downloading')
  }
})

/** What YouTube has for this video */
const formats = computed(() => {
  // Asked anew each time the sheet opens
  if (!isOpen.value) { return [] }
  const known = getOffered(props.video.id)?.info.streaming_data?.adaptive_formats ?? []
  return known.map(buildSabrFormat)
})
const pictures = computed(() => getVideoFormats(formats.value))
const qualities = computed(() => {
  if (pictures.value.length === 0) { return [1080, 720, 480, 360].map(lines => ({ lines })) }
  const sound = getAudioFormat(formats.value)?.contentLength ?? 0
  return pictures.value.map(format => (
    { lines: linesOf(format), size: format.contentLength ? sizeText(format.contentLength + sound, locale.value) : '' }
  ))
})
const usual = computed(() => {
  const lines = Number(localStorage.getItem(LINES)) || 720
  return pictures.value.length > 0 ? linesOf(chooseFormat(pictures.value, lines)) : lines
})

// Kept with each video until the user says no: without the internet it cannot be added
const withVoice = ref(localStorage.getItem(VOICE) !== 'no')
/** @param {boolean} value */
function setVoice(value) {
  withVoice.value = value
  localStorage.setItem(VOICE, value ? 'yes' : 'no')
}

/** @param {number} height */
function save(height) {
  isOpen.value = false
  localStorage.setItem(LINES, height)
  // Yandex gives the ordinary voice where there are no live ones
  const voice = withVoice.value ? (props.voice === 'yandex' ? 'yandex' : 'live') : 'off'
  saveItem({ ...props.video, kind: 'video', height, voice })
  showToast(needsWifi.value ? t('YouDesk.Waits for wifi') : t('YouDesk.Download started'))
}
</script>
