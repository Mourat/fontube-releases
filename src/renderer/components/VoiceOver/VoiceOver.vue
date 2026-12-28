<template>
  <div
    ref="root"
    class="voiceOver"
    :class="{ short: isShort }"
    @keydown.esc="isOpen = false"
  >
    <button
      v-if="!isShort"
      class="tonalButton"
      type="button"
      :title="$t('YouDesk.Voice-over')"
      :aria-label="$t('YouDesk.Voice-over')"
      :aria-expanded="isOpen"
      :aria-pressed="mode !== 'off'"
      @click="isOpen = !isOpen"
    >
      <FontAwesomeIcon
        class="icon"
        :icon="['fas', 'yt-translate']"
      />
      {{ mode === 'off' ? $t('YouDesk.Voice-over') : $t('YouDesk.Russian') }}
    </button>
    <div
      v-if="isOpen"
      class="menu"
      tabindex="-1"
    >
      <p
        class="status"
        role="status"
      >
        {{ status }}
      </p>
      <template v-if="canOrder">
        <button
          class="tonalButton order"
          type="button"
          @click="order(sabrData)"
        >
          {{ $t('YouDesk.Order translation') }}
        </button>
        <p class="hint">
          {{ $t('YouDesk.Order translation hint') }}
        </p>
      </template>
      <VoiceOverSettings v-model="mode" />
    </div>
  </div>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed, onBeforeUnmount, ref, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import VoiceOverSettings from '../VoiceOverSettings/VoiceOverSettings.vue'

import { useVoiceOver } from '../../helpers/player/voice-over'
import { usePopup } from '../../helpers/popup'

const props = defineProps({
  videoId: {
    type: String,
    required: true
  },
  duration: {
    type: Number,
    required: true
  },
  title: {
    type: String,
    required: true
  },
  /** Null without the sound that Yandex needs for a new translation @type {import('vue').PropType<import('../../views/Watch/Watch').SabrData | null>} */
  sabrData: {
    type: Object,
    default: null
  },
  /** A short has no button here: the menu of the player opens the voice-over */
  isShort: {
    type: Boolean,
    default: false
  },
  /** @type {import('vue').PropType<() => HTMLVideoElement | undefined>} */
  getVideo: {
    type: Function,
    required: true
  }
})

const { t } = useI18n()
const root = useTemplateRef('root')
const isOpen = usePopup(root)

defineExpose({ open: () => { isOpen.value = true } })

const { state, start, stop, order } = useVoiceOver(() => props.getVideo(), () => props.title)

/**
 * Only for this video: many videos are in Russian already, so the user turns it on for each one
 * @type {import('vue').Ref<'off' | 'yandex' | 'live'>}
 */
const mode = ref('off')

watch(() => props.videoId, async (videoId) => {
  mode.value = 'off'
  // The person asked for this translation and has not heard it yet
  const ordered = await window.ftElectron.getTranslationOrder(videoId)
  if (ordered && videoId === props.videoId && mode.value === 'off') { mode.value = ordered }
}, { immediate: true })
watch(mode, () => start(props.videoId, props.duration, mode.value))
onBeforeUnmount(stop)

const canOrder = computed(() => props.sabrData !== null && state.status === 'absent')

const status = computed(() => {
  switch (state.status) {
    case 'loading':
      return t('YouDesk.Voice-over loading')
    case 'waiting':
      return t('YouDesk.Voice-over waiting')
    case 'failed':
      return t('YouDesk.Translation failed')
    case 'absent':
    case 'unavailable':
      return t('YouDesk.Voice-over unavailable')
    case 'playing':
      if (state.isLive) { return t('YouDesk.Voice-over live') }
      return state.needsAccount ? t('YouDesk.Voice-over needs account') : t('YouDesk.Voice-over ordinary')
    default:
      return t('YouDesk.Voice-over')
  }
})
</script>

<style scoped src="./VoiceOver.css" />
