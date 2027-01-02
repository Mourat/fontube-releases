<template>
  <FtCard
    class="watchVideoInfo"
    :class="{ short: isShort }"
  >
    <div class="titleBlock">
      <h1
        class="videoTitle"
        dir="auto"
      >
        <button
          v-if="isShort"
          class="titleButton"
          type="button"
          :title="title"
          @click="emit('toggle-panel', 'description')"
        >
          {{ title }}
        </button>
        <template v-else>
          {{ title }}
        </template>
      </h1>
      <div
        v-if="isUnlisted || showAiBadge"
        class="videoBadges"
      >
        <div
          v-if="isUnlisted"
          class="unlistedBadge"
        >
          {{ t('Video.Unlisted') }}
        </div>
        <div
          v-if="showAiBadge"
          class="aiBadge"
          :title="t('Video.AI: Content was made with AI')"
          :aria-label="t('Video.AI: Content was made with AI')"
        >
          <FontAwesomeIcon :icon="['fas', 'circle-info']" />
          <span>{{ t('Video.AI') }}</span>
        </div>
      </div>
    </div>
    <div class="videoButtons">
      <div class="profileRow">
        <template v-if="!hideUploader">
          <component
            :is="enableChannelLinks ? 'RouterLink' : 'div'"
            :to="`/channel/${channelId}`"
          >
            <img
              :src="channelThumbnail"
              class="channelThumbnail"
              alt=""
            >
          </component>
          <div class="channel">
            <component
              :is="enableChannelLinks ? 'RouterLink' : 'span'"
              :to="`/channel/${channelId}`"
              class="channelName"
              dir="auto"
            >
              {{ channelName }}
            </component>
            <span
              v-if="subscriptionCountText && !hideChannelSubscriptions"
              class="subscribers"
            >
              {{ t('Global.Counts.Subscriber Count', { count: subscriptionCountText }, 2) }}
            </span>
          </div>
        </template>
        <FtSubscribeButton
          v-if="!hideUnsubscribeButton"
          :channel-id="channelId"
          :channel-name="channelName"
          :channel-thumbnail="channelThumbnail"
        />
      </div>
      <div class="videoOptions">
        <div
          v-if="!hideVideoLikesAndDislikes && !isUpcoming"
          class="likes"
        >
          <button
            class="tonalButton like"
            type="button"
            :title="t('App.Like')"
            :aria-pressed="likeStatus === 'LIKE'"
            @click="rate('LIKE')"
          >
            <FontAwesomeIcon
              class="optionIcon"
              :icon="['fas', likeIcon]"
            />
            <span :class="{ shimmer: countsPending && !likeCount }">{{ parsedLikeCount }}</span>
          </button>
          <button
            v-if="!isShort"
            class="tonalButton dislike"
            type="button"
            :title="t('App.Dislike')"
            :aria-label="t('App.Dislike')"
            :aria-pressed="likeStatus === 'DISLIKE'"
            @click="rate('DISLIKE')"
          >
            <FontAwesomeIcon
              class="optionIcon"
              :icon="['fas', likeStatus === 'DISLIKE' ? 'yt-thumb-down-filled' : 'yt-thumb-down']"
            />
          </button>
        </div>
        <button
          v-if="isShort && !hideComments"
          class="tonalButton comments"
          type="button"
          :title="commentsOff ? t('Comments.Comments are turned off') : t('Comments.Comments')"
          :disabled="commentsOff"
          @click="emit('toggle-panel', 'comments')"
        >
          <FontAwesomeIcon
            class="optionIcon"
            :icon="['fas', 'comment']"
          />
          <span :class="{ shimmer: countsPending && !commentCountText }">{{ commentCountText }}</span>
        </button>
        <VoiceOver
          v-if="canTranslate"
          ref="voiceOver"
          :is-casting="isCasting"
          :is-short="isShort"
          :video-id="id"
          :duration="lengthSeconds"
          :get-video="getVideo"
          :title="title"
          :sabr-data="sabrData"
        />
        <OfflineButton
          v-if="!isShort && !isLive && !isUpcoming && !isCasting"
          :video="{ id, title, author: channelName, authorId: channelId, authorPicture: channelThumbnail, picture: videoThumbnail, published }"
          :voice="voiceOver?.choice"
        />
        <FtShareButton
          v-if="!hideSharingActions"
          :id="id"
          :data-label="t('App.Share')"
          :size="24"
          :playlist-id="playlistId"
        />
        <FtIconButton
          v-if="showPlaylists && !isUpcoming"
          ref="saveButton"
          class="save"
          :data-label="t('App.Save')"
          :title="t('App.Save')"
          :icon="['fas', 'yt-bookmark']"
          theme="tonal"
          :size="24"
          :padding="8"
          :use-shadow="false"
          :force-dropdown="signedIn"
          @click="togglePlaylistPrompt"
        >
          <SaveMenu
            :video-id="id"
            @local="saveOnThisComputer"
          />
        </FtIconButton>
        <FtIconButton
          v-if="canSaveWatchedProgress && watchedProgressSavingInSemiAutoMode"
          :title="t('Video.Save Watched Progress')"
          :icon="['fas', 'bars-progress']"
          theme="tonal"
          :size="24"
          :padding="8"
          :use-shadow="false"
          @click="saveWatchedProgressManually"
        />
        <FtIconButton
          v-if="!isUpcoming"
          class="more"
          :data-label="t('App.More')"
          :title="t('App.More')"
          :icon="['fas', 'ellipsis-h']"
          theme="tonal"
          :size="24"
          :padding="8"
          :use-shadow="false"
          :dropdown-options="moreOptions"
          @click="handleMoreOption"
        />
      </div>
    </div>
  </FtCard>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed, onBeforeUnmount, onMounted, ref, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import FtCard from '../ft-card/ft-card.vue'
import FtIconButton from '../FtIconButton/FtIconButton.vue'
import FtShareButton from '../FtShareButton/FtShareButton.vue'
import FtSubscribeButton from '../FtSubscribeButton/FtSubscribeButton.vue'
import SaveMenu from '../SaveMenu/SaveMenu.vue'
import VoiceOver from '../VoiceOver/VoiceOver.vue'
import OfflineButton from '../../../android/offline/OfflineButton.vue'

import store from '../../store'

import { blockChannel, canBlockChannel, getLikeStatus, markNotInterested, setLikeStatus } from '../../helpers/api/account'
import { getKnownLikeStatus } from '../../helpers/api/like-status'
import { getWatchedShare } from '../../helpers/player/watched-share'
import { formatNumber, showToast } from '../../helpers/utils'

const props = defineProps({
  id: {
    type: String,
    required: true
  },
  title: {
    type: String,
    required: true
  },
  channelId: {
    type: String,
    required: true
  },
  channelName: {
    type: String,
    required: true
  },
  channelThumbnail: {
    type: String,
    required: true
  },
  published: {
    type: Number,
    required: true
  },
  premiereDate: {
    type: Date,
    default: undefined
  },
  viewCount: {
    type: Number,
    default: null
  },
  subscriptionCountText: {
    type: String,
    required: true
  },
  /** 0: YouTube has not told it */
  likeCount: {
    type: Number,
    default: 0
  },
  /** The numbers that are missing are still asked for */
  countsPending: {
    type: Boolean,
    default: false
  },
  dislikeCount: {
    type: Number,
    default: 0
  },
  isLive: {
    type: Boolean,
    required: false
  },
  isLiveContent: {
    type: Boolean,
    required: true
  },
  isUpcoming: {
    type: Boolean,
    required: true
  },
  playlistId: {
    type: String,
    default: null
  },
  /** @type {import('vue').PropType<() => { index: number, reverse: boolean, shuffle: boolean, loop: boolean }>} */
  getPlaylistState: {
    type: Function,
    required: true
  },
  lengthSeconds: {
    type: Number,
    required: true
  },
  videoThumbnail: {
    type: String,
    required: true
  },
  inUserPlaylist: {
    type: Boolean,
    required: true
  },
  isUnlisted: {
    type: Boolean,
    required: false
  },
  contentDisclosures: {
    type: Array,
    default: null
  },
  canSaveWatchedProgress: {
    type: Boolean,
    required: true
  },
  canTranslate: {
    type: Boolean,
    default: false
  },
  /** A TV plays the video */
  isCasting: {
    type: Boolean,
    default: false
  },
  isShort: {
    type: Boolean,
    default: false
  },
  commentCountText: {
    type: String,
    default: ''
  },
  commentsOff: {
    type: Boolean,
    default: false
  },
  /** @type {import('vue').PropType<import('../../views/Watch/Watch').SabrData | null>} */
  sabrData: {
    type: Object,
    default: null
  },
  /** @type {import('vue').PropType<() => HTMLVideoElement | undefined>} */
  getVideo: {
    type: Function,
    required: true
  },
})

const emit = defineEmits([
  'change-format',
  'save-watched-progress',
  'reload-player',
  'toggle-panel',
  'next-short',
])

const { t } = useI18n()

const showAiBadge = computed(() => {
  const LABEL_REGEX = /\b(ai|artificial intelligence|altered|synthetic)\b/i

  return props.contentDisclosures?.some(item => LABEL_REGEX.test(item.label)) || false
})

/** @type {import('vue').ComputedRef<boolean>} */
const hideSharingActions = computed(() => store.getters.getHideSharingActions)

/** @type {import('vue').ComputedRef<boolean>} */
const hideUnsubscribeButton = computed(() => store.getters.getHideUnsubscribeButton)

/** @type {import('vue').ComputedRef<boolean>} */
const hideUploader = computed(() => store.getters.getHideUploader)

/** @type {import('vue').ComputedRef<boolean>} */
const hideVideoLikesAndDislikes = computed(() => store.getters.getHideVideoLikesAndDislikes)

/** What the user has changed since the number came */
const likeStep = ref(0)

const parsedLikeCount = computed(() => {
  if (hideVideoLikesAndDislikes.value || props.likeCount === null) {
    return null
  }

  // A word when there is no number, as on youtube.com
  if (!props.likeCount) { return props.countsPending ? '' : t('App.Like') }
  return formatNumber(props.likeCount + likeStep.value, props.isShort ? { notation: 'compact' } : undefined)
})

const hideComments = computed(() => store.getters.getHideComments)

const likeIcon = computed(() => (props.isShort ? 'yt-heart' : 'yt-thumb-up') + (likeStatus.value === 'LIKE' ? '-filled' : ''))

const voiceOver = useTemplateRef('voiceOver')

defineExpose({ openVoiceOver: () => voiceOver.value?.open() })

const moreOptions = computed(() => [
  // They have no place in the column of a short
  ...props.isShort
    ? [
        { label: t('App.Description'), value: 'description' },
        ...hideVideoLikesAndDislikes.value ? [] : [{ label: t('App.Dislike'), value: 'dislike', active: likeStatus.value === 'DISLIKE' }],
        ...signedIn.value ? [{ label: t('App.Not interested'), value: 'not-interested' }] : [],
        isChannelHidden.value
          ? { label: t('App.Recommend channel'), value: 'show-channel' }
          : { label: t('App.Do not recommend channel'), value: 'hide-channel' },
        { type: 'divider' }
      ]
    : [],
  { label: t('Video.Reload Page'), value: 'reload' },
  { type: 'divider' },
  {
    label: t('Change Format.Use Dash Formats'),
    value: 'dash'
  },
  {
    label: t('Change Format.Use Legacy Formats'),
    value: 'legacy'
  },
  {
    label: t('Change Format.Use Audio Formats'),
    value: 'audio'
  }
])

const isChannelHidden = computed(() => store.getters.getChannelsHiddenIdSet.has(props.channelId))

const UNDO_TIME = 5000

function hideChannel() {
  const { id, channelId, channelName } = props
  store.dispatch('updateChannelsHidden', JSON.stringify([...JSON.parse(store.getters.getChannelsHidden), { name: channelId, preferredName: channelName }]))
  showToast(t('App.Channel not recommended', { channel: channelName }), UNDO_TIME, () => showChannel(channelId))
  emit('next-short')

  // Only when the message with the way back is gone
  if (signedIn.value && canBlockChannel(id)) {
    setTimeout(() => {
      if (store.getters.getChannelsHiddenIdSet.has(channelId)) { blockChannel(id).catch(console.error) }
    }, UNDO_TIME + 1000)
  }
}

async function handleNotInterested() {
  const { id } = props
  emit('next-short')

  try {
    await markNotInterested(id)
    showToast(t('App.Not interested taken'))
  } catch (error) {
    console.error(error)
    showToast(t('App.Not interested error'))
  }
}

/** @param {string} channelId */
function showChannel(channelId) {
  store.dispatch('updateChannelsHidden', JSON.stringify(JSON.parse(store.getters.getChannelsHidden).filter(channel => (channel.name ?? channel) !== channelId)))
}

/**
 * @param {'description' | 'dislike' | 'not-interested' | 'hide-channel' | 'show-channel' | 'external' | 'reload' | 'dash' | 'legacy' | 'audio'} value
 */
function handleMoreOption(value) {
  if (value === 'description') {
    emit('toggle-panel', 'description')
  } else if (value === 'dislike') {
    rate('DISLIKE')
  } else if (value === 'not-interested') {
    handleNotInterested()
  } else if (value === 'hide-channel') {
    hideChannel()
  } else if (value === 'show-channel') {
    showChannel(props.channelId)
  } else if (value === 'reload') {
    emit('reload-player')
  } else {
    emit('change-format', value)
  }
}

const watchedProgressSavingInSemiAutoMode = computed(() => {
  return store.getters.getWatchedProgressSavingMode === 'semi-auto'
})

function saveWatchedProgressManually() {
  emit('save-watched-progress')
}

onMounted(() => {
  navigator.mediaSession.metadata = new MediaMetadata({
    title: props.title,
    artist: props.channelName,
    artwork: [{
      src: props.videoThumbnail,
      sizes: '128x128',
      type: 'img/png'
    }]
  })
})

const showPlaylists = computed(() => !store.getters.getHidePlaylists)

function togglePlaylistPrompt() {
  const videoData = {
    videoId: props.id,
    title: props.title,
    author: props.channelName,
    authorId: props.channelId,
    description: props.description,
    viewCount: props.viewCount,
    lengthSeconds: props.lengthSeconds,
    published: props.published,
    premiereDate: props.premiereDate
  }

  store.dispatch('showAddToPlaylistPromptForManyVideos', { videos: [videoData] })
}

const signedIn = computed(() => store.getters.getSignedIn)

/** @type {import('vue').ComputedRef<boolean>} */
const hideChannelSubscriptions = computed(() => store.getters.getHideChannelSubscriptions)

/** @type {import('vue').Ref<'LIKE' | 'DISLIKE' | 'INDIFFERENT'>} */
const likeStatus = ref('INDIFFERENT')

/** The user has not rated this video, neither before nor now */
let canLikeItself = false
/** The player of the last video stays for a moment after the address has changed */
let lastVideo

watch(() => props.id, () => { lastVideo = props.getVideo() }, { flush: 'sync' })

const likeTimer = setInterval(() => {
  const video = props.getVideo()
  if (!canLikeItself || !store.getters.getAutoLike || props.isShort || props.isLive || !video || video === lastVideo) { return }
  if (getWatchedShare(props.id, video) * 100 >= store.getters.getAutoLikePercent) { rate('LIKE') }
}, 1000)

onBeforeUnmount(() => clearInterval(likeTimer))

watch([signedIn, () => props.id], async ([isSignedIn, id], _before, onCleanup) => {
  let isGone = false
  onCleanup(() => { isGone = true })
  likeStep.value = 0
  const known = getKnownLikeStatus(id)
  likeStatus.value = known ?? 'INDIFFERENT'
  canLikeItself = known === 'INDIFFERENT'
  if (!isSignedIn) { return }

  store.dispatch('loadAccountPlaylists')
  if (known) { return }
  if (props.isShort) {
    // Not for a short that is only passed by: many requests make YouTube block the address
    await new Promise(resolve => setTimeout(resolve, 3000))
    if (isGone || likeStatus.value !== 'INDIFFERENT') { return }
  }

  try {
    const status = await getLikeStatus(id, props.isShort)
    if (!isGone) {
      likeStatus.value = status
      canLikeItself = status === 'INDIFFERENT'
    }
  } catch (error) {
    console.error(error)
  }
}, { immediate: true })

/** @param {'LIKE' | 'DISLIKE'} status */
async function rate(status) {
  if (!signedIn.value) {
    showToast(t('App.Sign in hint'))
    return
  }

  canLikeItself = false
  const { id } = props
  const from = likeStatus.value
  const to = from === status ? 'INDIFFERENT' : status
  likeStatus.value = to
  const step = (to === 'LIKE') - (from === 'LIKE')
  likeStep.value += step

  try {
    await setLikeStatus(id, to)
  } catch (error) {
    console.error(error)
    if (props.id === id) {
      likeStatus.value = from
      likeStep.value -= step
    }
    showToast(t('App.Account error'))
  }
}

const saveButton = useTemplateRef('saveButton')

function saveOnThisComputer() {
  saveButton.value.hideDropdown()
  togglePlaylistPrompt()
}

const enableChannelLinks = computed(() => !store.getters.getDisableChannelLinks)
</script>

<style scoped src="./WatchVideoInfo.css" />
