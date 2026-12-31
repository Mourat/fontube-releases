<template>
  <div
    ref="ring"
    class="pullRing"
    :class="{ isPulled, isLoading }"
    :style="{ '--distance': `${distance}px`, '--share': Math.min(distance / TRIGGER, 1) }"
    aria-hidden="true"
  />
</template>

<script setup>
import { onMounted, ref, useTemplateRef, watch } from 'vue'

import { pageLoaders } from '../renderer/components/FtLoader/page-loading'
import { followDrag } from './drag'

/** The way of the ring, as of Android's own one. The finger goes twice as far */
const TRIGGER = 64
const EXTRA = 32

const props = defineProps({
  isLoading: {
    type: Boolean,
    required: true
  }
})
const emit = defineEmits(['refresh'])

const ring = useTemplateRef('ring')
const distance = ref(0)
const isPulled = ref(false)

onMounted(() => {
  // The whole page is pulled, not the ring
  followDrag(ring.value.parentElement, {
    canStart: (direction) => direction === 1 && window.scrollY < 1 && pageLoaders.value === 0,
    onMove: (way) => {
      isPulled.value = true
      const half = Math.max(way, 0) / 2
      distance.value = half < TRIGGER ? half : TRIGGER + EXTRA * (1 - Math.exp((TRIGGER - half) / TRIGGER))
    },
    onEnd: (way) => {
      isPulled.value = false
      if (way / 2 < TRIGGER) {
        distance.value = 0
      } else {
        distance.value = TRIGGER
        emit('refresh')
      }
    }
  })
})

watch(() => props.isLoading, (isLoading) => {
  if (isLoading) { return }
  // It goes away in its place, not back to the top
  const place = `translateY(${TRIGGER}px)`
  ring.value.animate({ opacity: [1, 1], transform: [place, `${place} scale(0)`] }, 200)
  distance.value = 0
})
</script>

<style scoped>
.pullRing {
  background-color: var(--menu-color);
  block-size: 40px;
  border-radius: 50%;
  box-shadow: 0 1px 6px rgb(0 0 0 / 40%);
  color: var(--primary-text-color);
  inline-size: 40px;
  inset-block-start: calc(var(--inset-top) + var(--bar-size) - 40px);
  inset-inline: 0;
  margin-inline: auto;
  opacity: var(--share);
  pointer-events: none;
  position: fixed;
  transform: translateY(var(--distance));
  transition: transform 0.2s, opacity 0.2s;

  /* Below the header, above the chips */
  z-index: 3;
}

.pullRing.isPulled {
  transition: none;
}

/* The arc grows while the finger pulls */
.pullRing::after {
  background: conic-gradient(currentcolor calc(var(--share) * 75%), transparent 0);
  border-radius: 50%;
  content: '';
  inset: 10px;
  mask: radial-gradient(farthest-side, transparent calc(100% - 3px), #000 calc(100% - 2.5px));
  position: absolute;
  rotate: calc(var(--share) * 0.5turn);
}

.pullRing.isLoading::after {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  from { rotate: 0.5turn; }
  to { rotate: 1.5turn; }
}
</style>
