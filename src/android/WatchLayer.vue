<template>
  <div
    v-if="isShown"
    ref="layer"
    class="watchLayer"
    :class="{ mini: !isVideoOpen }"
  >
    <Watch ref="watch" />
    <div
      v-if="!isVideoOpen"
      class="miniControls"
    >
      <button
        class="miniOpen"
        type="button"
        :aria-label="$t('YouDesk.Open video')"
        @click="router.push(videoRoute.fullPath)"
      />
      <button
        class="miniPlay"
        type="button"
        :aria-label="isPaused ? $t('YouDesk.Play') : $t('YouDesk.Pause')"
        @click="togglePlay"
      >
        <FontAwesomeIcon :icon="['fas', isPaused ? 'play' : 'pause']" />
      </button>
      <button
        class="miniClose"
        type="button"
        :aria-label="$t('Close')"
        @click="hasVideo = false"
      >
        <FontAwesomeIcon :icon="['fas', 'xmark']" />
      </button>
      <div
        class="miniProgress"
        :style="{ inlineSize: `${progress * 100}%` }"
      />
    </div>
  </div>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { nextTick, onBeforeUnmount, onMounted, provide, ref, useTemplateRef, watch as watchChange } from 'vue'
import { routeLocationKey, useRouter } from 'vue-router'

import Watch from '../renderer/views/Watch/Watch.vue'

import store from '../renderer/store/index'
import { send } from './bridge'
import { followDrag } from './drag'
import { hasVideo, isVideoOpen, shrinkVideo, videoRoute } from './navigation'

provide(routeLocationKey, videoRoute)
const router = useRouter()

const layer = useTemplateRef('layer')
const watch = useTemplateRef('watch')
const isPaused = ref(false)
const progress = ref(0)

/** The player needs time to stop before the page of the video goes */
const isShown = ref(hasVideo.value)
watchChange(hasVideo, async (isWanted) => {
  if (isWanted) {
    isShown.value = true
    return
  }

  await watch.value?.leave()
  isShown.value = false
  await nextTick()
  isShown.value = hasVideo.value
})

const getVideo = () => layer.value?.querySelector('video.player')

function togglePlay() {
  const video = getVideo()
  if (video?.paused) { video.play() } else { video?.pause() }
}

/** The place of the picture before the video changes its size */
let oldPlace = null
watchChange(isVideoOpen, () => {
  oldPlace = layer.value?.querySelector('.videoArea')?.getBoundingClientRect()
}, { flush: 'sync' })

watchChange(isVideoOpen, (isOpen) => {
  if (!layer.value) { return }
  layer.value.scrollTop = 0
  const place = layer.value.querySelector('.videoArea')?.getBoundingClientRect()
  if (!oldPlace?.width || !place?.width || matchMedia('(prefers-reduced-motion: reduce)').matches) { return }

  const scale = oldPlace.width / place.width
  const { left, top } = layer.value.getBoundingClientRect()
  const x = oldPlace.left - left - (place.left - left) * scale
  const y = oldPlace.top - top - (place.top - top) * scale
  layer.value.animate(
    { transform: [`translate(${x}px, ${y}px) scale(${scale})`, 'none'], opacity: [isOpen ? 0.6 : 1, 1] },
    { duration: 250, easing: 'cubic-bezier(0.2, 0, 0, 1)' }
  )
}, { flush: 'post' })

/** Only an open video turns with the phone, and then it takes the whole screen */
watchChange(
  () => isVideoOpen.value && store.getters.getEnterFullscreenOnDisplayRotate,
  (on) => send('turn', { on }),
  { immediate: true }
)

/** Pulled down by its picture, the video goes into the corner */
watchChange(layer, (element) => {
  if (!element) { return }

  followDrag(element, {
    canStart: (direction, target) => direction === 1 && isVideoOpen.value && !document.fullscreenElement &&
      target.closest('.videoArea') !== null && target.closest('.shaka-seek-bar-container, .shaka-overflow-menu, .shaka-settings-menu') === null,
    onMove: (distance) => { element.style.transform = `translateY(${Math.max(distance, 0)}px)` },
    onEnd: (distance, speed) => {
      if (distance > 60 || speed > 0.3) {
        shrinkVideo()
        // The way back through the history takes a moment
        setTimeout(() => { element.style.transform = '' }, 60)
      } else {
        element.animate({ transform: [element.style.transform, 'none'] }, 150)
        element.style.transform = ''
      }
    }
  })
})

// Media events do not bubble
const events = {
  play: () => { isPaused.value = false },
  pause: () => { isPaused.value = true },
  timeupdate: ({ target }) => { progress.value = target.duration > 0 ? target.currentTime / target.duration : 0 }
}
/** @param {Event} event */
function handleMedia(event) {
  if (layer.value?.contains(event.target)) { events[event.type](event) }
}

function handleArrow() {
  if (document.fullscreenElement) { document.exitFullscreen() } else { shrinkVideo() }
}

onMounted(() => {
  Object.keys(events).forEach(name => document.addEventListener(name, handleMedia, true))
  window.addEventListener('shrink-video', handleArrow)
})
onBeforeUnmount(() => {
  Object.keys(events).forEach(name => document.removeEventListener(name, handleMedia, true))
  window.removeEventListener('shrink-video', handleArrow)
})
</script>
