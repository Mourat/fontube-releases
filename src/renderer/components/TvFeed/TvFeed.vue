<template>
  <div
    class="tvFeed"
    :style="{ '--columns': videoColumns(width) }"
  >
    <h1
      v-if="title"
      class="feedTitle"
    >
      {{ title }}
    </h1>
    <template v-if="videos.length > 0 || playlists.length > 0">
      <FtElementList
        v-if="playlists.length > 0"
        :data="playlists"
        display="grid"
      />
      <!-- Like on youtube.com, the row of shorts comes after the first videos. The next videos fill the row above it -->
      <div class="rows">
        <FtElementList
          :data="shownVideos.slice(0, shorts.length > 0 ? FIRST_VIDEOS : undefined)"
          display="grid"
          :use-channels-hidden-preference="false"
        />
        <ShortsShelf
          v-if="shorts.length > 0"
          class="shortsRow"
          :shorts="shorts"
          :columns="shortColumns(width, shorts.length)"
        />
        <FtElementList
          v-if="shorts.length > 0"
          :data="shownVideos.slice(FIRST_VIDEOS)"
          display="grid"
          :use-channels-hidden-preference="false"
        />
      </div>
    </template>
    <FtAutoLoadNextPageWrapper
      v-if="continuation && !isLoading && !failed"
      :ahead="1"
      @load-next-page="loadMore"
    />
    <FtLoader
      v-if="isLoading"
      :fullscreen="videos.length === 0 && playlists.length === 0"
    />
    <div
      v-else-if="failed"
      class="message"
    >
      <p>{{ $t('YouDesk.Load error') }}</p>
      <button
        class="tonalButton"
        type="button"
        @click="loadMore"
      >
        {{ $t('YouDesk.Retry') }}
      </button>
    </div>
    <p
      v-else-if="videos.length === 0 && playlists.length === 0 && shorts.length === 0"
      class="message"
    >
      {{ $t('YouDesk.Empty') }}
    </p>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'

import FtAutoLoadNextPageWrapper from '../FtAutoLoadNextPageWrapper.vue'
import FtElementList from '../FtElementList/FtElementList.vue'
import FtLoader from '../FtLoader/FtLoader.vue'
import ShortsShelf from '../ShortsShelf/ShortsShelf.vue'

import { countInFullRows, feedWidth, shortColumns, videoColumns } from '../../helpers/grid-rows'

const FIRST_VIDEOS = 6
/** A wide window asks for more pages at once, but not without an end */
const MAX_EXTRA_PAGES = 5

const props = defineProps({
  /** @type {import('vue').PropType<(continuation: string | null) => Promise<import('../../helpers/api/tv-parser').TvPage>>} */
  load: {
    type: Function,
    required: true
  },
  title: {
    type: String,
    default: ''
  },
  /** Leaves out the last row when it is not full. Not for lists where every video counts, as the history */
  onlyFullRows: {
    type: Boolean,
    default: false
  }
})

const videos = shallowRef([])
const shorts = shallowRef([])
const playlists = shallowRef([])
const continuation = ref(null)
const isLoading = ref(true)
const failed = ref(false)

const width = ref(feedWidth(window.innerWidth))
let extraPages = 0

/** While there are more pages, the videos of the last row wait for them */
const shownVideos = computed(() => {
  return props.onlyFullRows || continuation.value
    ? videos.value.slice(0, countInFullRows(videos.value.length, videoColumns(width.value)))
    : videos.value
})

watch([isLoading, width], () => {
  if (isLoading.value || failed.value || !continuation.value || extraPages >= MAX_EXTRA_PAGES) { return }

  const needsShorts = shorts.value.length > 0 && shorts.value.length < shortColumns(width.value, Infinity)
  if (needsShorts || videos.value.length < videoColumns(width.value) * 2) {
    extraPages++
    loadMore()
  }
})

onMounted(() => {
  window.addEventListener('resize', updateWidth)
  loadMore()
})
onBeforeUnmount(() => window.removeEventListener('resize', updateWidth))

function updateWidth() {
  width.value = feedWidth(window.innerWidth)
}

async function loadMore() {
  isLoading.value = true
  failed.value = false

  try {
    const page = await props.load(continuation.value)
    const known = new Set([...videos.value, ...shorts.value].map(({ videoId }) => videoId))
    const newVideos = page.videos.filter(({ videoId }) => !known.has(videoId))

    videos.value = [...videos.value, ...newVideos.filter(({ isShort }) => !isShort)]
    shorts.value = [...shorts.value, ...newVideos.filter(({ isShort }) => isShort)]
    playlists.value = [...playlists.value, ...page.playlists]
    // A page without anything new would be asked for again and again
    continuation.value = newVideos.length > 0 || page.playlists.length > 0 ? page.continuation : null
  } catch (error) {
    console.error(error)
    failed.value = true
  }

  isLoading.value = false
}
</script>

<style scoped src="./TvFeed.css" />
