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

const { state, start, stop } = useVoiceOver(() => props.getVideo())

/**
 * Only for this video: many videos are in Russian already, so the user turns it on for each one
 * @type {import('vue').Ref<'off' | 'yandex' | 'live'>}
 */
const mode = ref('off')

watch(() => props.videoId, () => { mode.value = 'off' })
watch(mode, () => start(props.videoId, props.duration, mode.value))
onBeforeUnmount(stop)

const status = computed(() => {
  switch (state.status) {
    case 'loading':
      return t('YouDesk.Voice-over loading')
    case 'waiting':
      return t('YouDesk.Voice-over waiting')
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
