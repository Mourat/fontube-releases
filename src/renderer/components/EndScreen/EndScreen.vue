<template>
  <!-- Below the buttons of the player, so its replay button stays usable -->
  <div
    class="endPicture"
    aria-hidden="true"
  >
    <img
      v-if="thumbnail"
      :src="thumbnail"
      alt=""
    >
  </div>
  <!-- The recommendations stand right below the video, so there is only the button -->
  <section
    class="endScreen"
    :aria-label="t('Up Next')"
  >
    <button
      class="endReplay shaka-no-propagation"
      type="button"
      :aria-label="t('App.Watch again')"
      @click="emit('replay')"
    >
      <FontAwesomeIcon :icon="['fas', 'rotate-right']" />
    </button>
  </section>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { useI18n } from 'vue-i18n'

defineProps({
  thumbnail: {
    type: String,
    default: ''
  }
})

const emit = defineEmits(['replay'])

const { t } = useI18n()
</script>

<style scoped src="./EndScreen.css" />
