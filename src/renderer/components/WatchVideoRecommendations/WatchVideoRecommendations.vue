<template>
  <FtCard
    class="watchVideoRecommendations"
  >
    <FtListVideoLazy
      v-for="video in data"
      :key="video.videoId"
      :data="video"
      appearance="recommendation"
      force-list-type="list"
      :use-channels-hidden-preference="true"
    />
  </FtCard>
</template>

<script setup>

import FtCard from '../ft-card/ft-card.vue'
import FtListVideoLazy from '../FtListVideoLazy.vue'

defineProps({
  data: {
    type: Array,
    required: true
  }
})

</script>

<style scoped src="./WatchVideoRecommendations.css" />
