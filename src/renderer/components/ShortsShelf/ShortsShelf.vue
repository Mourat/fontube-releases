<template>
  <section class="shortsShelf">
    <h2
      v-if="hasHeading"
      class="heading"
    >
      <FontAwesomeIcon
        class="shortsIcon"
        :icon="['fas', 'yt-shorts-filled']"
      />
      {{ $t('Global.Shorts') }}
    </h2>
    <div
      class="shorts"
      :style="{ gridTemplateColumns: columns > 0 ? `repeat(${columns}, minmax(0, 1fr))` : null }"
    >
      <RouterLink
        v-for="short in visibleShorts"
        :key="short.videoId"
        class="short"
        :to="`/shorts/${short.videoId}`"
        :title="short.title"
      >
        <img
          class="picture"
          :src="getShortPicture(short.videoId)"
          alt=""
          loading="lazy"
          @load="replaceGreyPicture"
        >
        <h3
          class="title"
          dir="auto"
        >
          {{ short.title }}
        </h3>
        <span
          v-if="short.viewCount !== undefined"
          class="views"
        >
          {{ $t('Global.Counts.View Count', { count: formatNumber(short.viewCount) }, short.viewCount) }}
        </span>
      </RouterLink>
    </div>
  </section>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed } from 'vue'

import { getShortPicture, replaceGreyPicture } from '../../helpers/api/shorts'
import { formatNumber } from '../../helpers/utils'

const props = defineProps({
  shorts: {
    type: Array,
    required: true
  },
  hasHeading: {
    type: Boolean,
    default: true
  },
  /** Set: only the first two rows. 0: all shorts */
  columns: {
    type: Number,
    default: 0
  }
})

const visibleShorts = computed(() => props.columns === 0 ? props.shorts : props.shorts.slice(0, props.columns * 2))
</script>

<style scoped src="./ShortsShelf.css" />
