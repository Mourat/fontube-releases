<template>
  <div
    class="musicItem"
    :class="{ asCard: isCard, isCurrent }"
  >
    <component
      :is="item.type === 'page' ? RouterLink : 'button'"
      class="main"
      :to="item.type === 'page' ? pageAddress(item) : undefined"
      :type="item.type === 'page' ? undefined : 'button'"
      :aria-current="isCurrent ? 'true' : null"
      @click="item.type === 'song' && emit('play')"
    >
      <span
        v-if="item.number && !isCard"
        class="number"
      >{{ item.number }}</span>
      <img
        v-else
        class="cover"
        :class="{ round: item.isArtist }"
        :src="resizePicture(item.picture, isCard ? 480 : 168)"
        loading="lazy"
        alt=""
      >
      <span class="texts">
        <span
          class="title"
          dir="auto"
        >{{ item.title }}</span>
        <span
          class="subtitle"
          dir="auto"
        >{{ [item.subtitle, item.type === 'song' && !isCard ? item.duration : ''].filter(Boolean).join(' • ') }}</span>
      </span>
    </component>
    <button
      v-if="item.type === 'song' && !isCard"
      class="more"
      type="button"
      :aria-label="$t('YouDesk.More')"
      @click="songOfMenu = item"
    >
      <FontAwesomeIcon :icon="['fas', 'ellipsis-v']" />
    </button>
  </div>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed } from 'vue'
import { RouterLink } from 'vue-router'

import { pageAddress, songOfMenu } from './addresses'
import { resizePicture } from './parse'
import { song } from './player'

const props = defineProps({
  /** @type {import('vue').PropType<import('./parse').Song | import('./parse').Page>} */
  item: {
    type: Object,
    required: true
  },
  /** A large picture with the text below it */
  isCard: Boolean
})
const emit = defineEmits(['play'])

const isCurrent = computed(() => props.item.type === 'song' && props.item.videoId === song.value?.videoId)
</script>
