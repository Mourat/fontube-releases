<template>
  <FtIconButton
    :title="shareTitle"
    theme="tonal"
    :size="size"
    :padding="8"
    :use-shadow="false"
    :icon="['fas', 'share-alt']"
    @click="share"
  />
</template>

<script setup>
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import FtIconButton from '../FtIconButton/FtIconButton.vue'
import store from '../../store/index'

const { t } = useI18n()

const props = defineProps({
  shareTargetType: {
    type: String,
    default: 'Video'
  },
  id: {
    type: String,
    required: true
  },
  playlistId: {
    type: String,
    default: ''
  },
  size: {
    type: Number,
    default: 20
  }
})

const isChannel = computed(() => {
  return props.shareTargetType === 'Channel'
})

const isPlaylist = computed(() => {
  return props.shareTargetType === 'Playlist'
})

const isPost = computed(() => {
  return props.shareTargetType === 'Post'
})

const shareTitle = computed(() => {
  if (isChannel.value) {
    return t('Share.Share Channel')
  }
  if (isPlaylist.value) {
    return t('Share.Share Playlist')
  }
  if (isPost.value) {
    return t('Share.Share Post')
  }
  return t('Share.Share Video')
})

const selectedUserPlaylist = computed(() => {
  if (props.playlistId == null || props.playlistId === '') { return null }

  return store.getters.getPlaylist(props.playlistId)
})

const playlistSharable = computed(() => {
  // `playlistId` can be undefined
  // User playlist ID should not be shared
  return props.playlistId && props.playlistId.length !== 0 && selectedUserPlaylist.value == null
})

const youtubeChannelUrl = computed(() => {
  return `https://www.youtube.com/channel/${props.id}`
})

const youtubePlaylistUrl = computed(() => {
  return `https://youtube.com/playlist?list=${props.id}`
})

const youtubeShareURL = computed(() => {
  if (isChannel.value) {
    return youtubeChannelUrl.value
  }
  if (isPlaylist.value) {
    return youtubePlaylistUrl.value
  }
  if (isPost.value) {
    return `https://www.youtube.com/post/${props.id}`
  }
  const videoUrl = `https://youtu.be/${props.id}`
  if (playlistSharable.value) {
    // `index` seems can be ignored
    return `${videoUrl}?list=${props.playlistId}`
  }
  return videoUrl
})

/** Android has its own window for this */
function share() {
  window.ftElectron.share(youtubeShareURL.value)
}
</script>
