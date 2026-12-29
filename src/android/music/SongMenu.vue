<template>
  <FtPrompt
    v-if="songOfMenu"
    :label="songOfMenu.title"
    @click="close"
  >
    <ul class="list">
      <li
        v-for="{ label, act } in actions"
        :key="label"
      >
        <button
          class="listItem songAction"
          type="button"
          @click="choose(act)"
        >
          {{ label }}
        </button>
      </li>
    </ul>
  </FtPrompt>
</template>

<script setup>
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'

import FtPrompt from '../../renderer/components/FtPrompt/FtPrompt.vue'

import { pageAddress, songOfMenu } from './addresses'
import { addToQueue, music, playMix } from './player'

const { t } = useI18n()
const router = useRouter()

function close() { songOfMenu.value = null }

/** @param {() => void} act */
function choose(act) {
  close()
  act()
}

/** @param {string} browseId */
function openPage(browseId) {
  music.isOpen = false
  router.push(pageAddress({ browseId }))
}

const actions = computed(() => {
  const { value: song } = songOfMenu
  return [
    { label: t('YouDesk.Start mix'), act: () => playMix(song) },
    { label: t('YouDesk.Play next'), act: () => addToQueue(song, false) },
    { label: t('YouDesk.Add to queue'), act: () => addToQueue(song, true) },
    ...song.artistId ? [{ label: t('YouDesk.Go to artist'), act: () => openPage(song.artistId) }] : [],
    ...song.albumId ? [{ label: t('YouDesk.Go to album'), act: () => openPage(song.albumId) }] : []
  ]
})
</script>
