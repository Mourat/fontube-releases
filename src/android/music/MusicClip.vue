<template>
  <video
    ref="video"
    class="clip"
    :class="{ isShown: clip.isShown }"
    muted
    loop
    playsinline
    disablepictureinpicture
  />
</template>

<script setup>
import { onBeforeUnmount, onMounted, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import { showToast } from '../../renderer/helpers/utils'
import { clip, isClipGoing, openClip } from './clip'

const { song } = defineProps({
  /** @type {import('vue').PropType<import('./parse').Song>} */
  song: { type: Object, required: true }
})

const { t } = useI18n()
const video = useTemplateRef('video')
let isGone = false

function update() {
  if (isClipGoing.value) { video.value.play().catch(() => {}) } else { video.value.pause() }
}

onMounted(async () => {
  try {
    await openClip(video.value, song)
    if (isGone) { return }
    watch(isClipGoing, update, { immediate: true })
    clip.isShown = true
  } catch (error) {
    if (isGone) { return }
    console.warn('No clip', song.videoId, error)
    // Also for the next songs: each try is several requests to YouTube
    clip.isWanted = false
    showToast(t('YouDesk.Clip does not load'))
  }
})

onBeforeUnmount(() => {
  isGone = true
  clip.isShown = false
})
</script>
