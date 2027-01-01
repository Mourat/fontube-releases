<template>
  <!-- As high as the page that follows, so that nothing jumps -->
  <div
    v-if="isList"
    aria-hidden="true"
  >
    <div
      v-for="i in 2"
      :key="i"
    >
      <span class="shimmer picture" />
      <div class="row">
        <span class="shimmer round avatar" />
        <div class="lines">
          <span class="shimmer line" />
          <span class="shimmer line short" />
          <span class="shimmer line shorter" />
        </div>
      </div>
    </div>
  </div>
  <div
    v-else
    class="information"
    aria-busy="true"
  >
    <h1
      v-if="title"
      class="title"
      dir="auto"
    >
      {{ title }}
    </h1>
    <span
      v-else
      class="shimmer line"
    />
    <p class="views">
      {{ views }}
    </p>
    <div class="row channel">
      <span class="shimmer round avatar" />
      <div class="lines">
        <span class="shimmer line short" />
        <span class="shimmer line shorter" />
      </div>
      <span class="shimmer pill subscribe" />
    </div>
    <div class="row options">
      <span
        v-for="width in [104, 114, 111, 40, 40]"
        :key="width"
        class="shimmer pill"
        :style="{ inlineSize: `${width}px` }"
      />
    </div>
    <span class="shimmer comments" />
  </div>
</template>

<script setup>
defineProps({
  title: {
    type: String,
    default: ''
  },
  views: {
    type: String,
    default: ''
  },
  /** The next videos in place of the information */
  isList: {
    type: Boolean,
    default: false
  }
})
</script>

<style scoped src="./WatchSkeleton.css" />
