<template>
  <!-- The classes are those of WatchVideoInfo: ShortsNavigation moves them, and the phone gives them their places -->
  <div
    class="short"
    aria-busy="true"
  >
    <div class="profileRow">
      <span class="shimmer avatar" />
      <span class="shimmer name" />
    </div>
    <div class="titleBlock">
      <span class="shimmer title" />
    </div>
    <div class="videoOptions">
      <div
        v-for="i in 5"
        :key="i"
        class="option"
      >
        <span class="shimmer round" />
        <span class="shimmer label" />
      </div>
    </div>
  </div>
</template>

<style scoped src="./ShortSkeleton.css" />
