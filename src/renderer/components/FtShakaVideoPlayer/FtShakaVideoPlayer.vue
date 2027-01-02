<template>
  <div
    ref="container"
    class="ftVideoPlayer shaka-video-container"
    :class="{
      short: isShort,
      sixteenByNine: forceAspectRatio,
      otherQuality: shownQuality
    }"
    :style="shownQuality ? {
      '--shown-quality': `'${shownQuality}'`,
      '--shown-quality-text': `'${t('App.Quality now', { quality: shownQuality })}'`
    } : null"
  >
    <!-- eslint-disable-next-line vuejs-accessibility/media-has-caption -->
    <video
      ref="video"
      class="player"
      preload="auto"
      crossorigin="anonymous"
      playsinline
      :autoplay="autoplayVideos ? true : null"
      :poster="thumbnail"
      @play="handlePlay"
      @pause="handlePause"
      @ended="handleEnded"
      @seeking="handleSeeking"
      @canplay="handleCanPlay"
      @resize="updateShownQuality"
      @volumechange="updateVolume"
      @timeupdate="handleTimeupdate"
      @enterpictureinpicture="handleEnterPictureInPicture"
      @leavepictureinpicture="handleLeavePictureInPicture"
    />
    <!--
      VR playback is only possible for VR videos with "EQUIRECTANGULAR" projection
      This intentionally doesn't use the "useVrMode" computed prop,
      as that changes depending on the active format,
      but as we initialize the shaka-player UI once per watch page,
      the canvas has to exist even in audio-only mode, because the user may switch to DASH later.
    -->
    <canvas
      v-if="vrProjection === 'EQUIRECTANGULAR'"
      ref="vrCanvas"
      class="vrCanvas"
    />
    <EndScreen
      v-if="hasEnded && !isShort"
      :thumbnail="thumbnail"
      @replay="video.play()"
    />
    <Transition name="fade">
      <div
        v-if="showValueChangePopup"
        class="valueChangePopup"
        :class="{ 'invert-content-order': invertValueChangeContentOrder }"
      >
        <font-awesome-icon
          v-if="valueChangeIcon"
          :icon="['fas', valueChangeIcon]"
        />
        <span>{{ valueChangeMessage }}</span>
      </div>
    </Transition>
    <Transition name="fade">
      <div
        v-if="tapSeek"
        class="tapSeek"
        :class="{ back: tapSeek < 0 }"
      >
        <span
          class="tapSeekArrows"
          aria-hidden="true"
        >
          <FontAwesomeIcon
            v-for="arrow in 3"
            :key="arrow"
            :icon="['fas', 'play']"
          />
        </span>
        <span>{{ tapSeekText }}</span>
      </div>
    </Transition>
    <div
      v-if="showOfflineMessage"
      class="offlineWrapper"
    >
      <FontAwesomeLayers
        class="offlineIcon"
        aria-hidden="true"
      >
        <FontAwesomeIcon :icon="['fas', 'wifi']" />
        <FontAwesomeIcon :icon="['fas', 'slash']" />
      </FontAwesomeLayers>
      <p class="offlineMessage">
        <span>
          {{ t('Video.Player.You appear to be offline') }}
        </span>
        <br>
        <span class="offlineMessageSubtitle">
          {{ t('Video.Player.Playback will resume automatically when your connection comes back') }}
        </span>
      </p>
    </div>
    <div
      v-if="sponsorBlockShowSkippedToast && skippedSponsorBlockSegments.length > 0"
      class="skippedSegmentsWrapper"
    >
      <p
        v-for="{ uuid, translatedCategory } in skippedSponsorBlockSegments"
        :key="uuid"
        class="skippedSegment"
      >
        {{ t('Video.Player.Skipped segment', { segmentCategory: translatedCategory }) }}
      </p>
    </div>
  </div>
</template>

<script setup>
import { FontAwesomeIcon, FontAwesomeLayers } from '@fortawesome/vue-fontawesome'
import shaka from 'shaka-player'
import { computed, nextTick, onBeforeUnmount, onMounted, onUnmounted, ref, shallowRef, useTemplateRef, watch } from 'vue'
import { icon } from '@fortawesome/fontawesome-svg-core'
import { useI18n } from 'vue-i18n'

import EndScreen from '../EndScreen/EndScreen.vue'

import store from '../../store/index.js'

import { AudioTrackSelection } from './player-components/AudioTrackSelection.js'
import { LegacyQualitySelection } from './player-components/LegacyQualitySelection.js'
import { VoiceOverButton } from './player-components/VoiceOverButton.js'
import { AutoplayToggle } from './player-components/AutoplayToggle.js'
import { CaptionsButton } from './player-components/CaptionsButton.js'
import { SkipButton } from './player-components/SkipButton.js'

import { adaptQuality, LITTLE, speedMeter } from '../../helpers/player/adapt-quality.js'
import { isConnectionLost, isNetworkThere, PATIENCE, secondsToRetry } from '../../helpers/player/connection-loss'
import { loudnessGain, releaseSound, setGain } from '../../helpers/player/sound.js'
import { KeyboardShortcuts } from '../../../constants.js'
import {
  deduplicateAudioTracks,
  findMostSimilarAudioBandwidth,
  getSponsorBlockSegments,
  logShakaError,
  manifestPreprocessorTXml,
  patchLiveHlsMainManifest,
  PLAYER_LOCALE_MAPPINGS,
  requestFilter,
  stopPowerSaveBlocker,
  translateSponsorBlockCategory
} from '../../helpers/player/utils.js'
import {
  showToast,
  throttle,
} from '../../helpers/utils.js'
import { MANIFEST_TYPE_SABR } from '../../helpers/player/SabrManifestParser.js'
import { rememberFormats } from '../../helpers/player/sabr-start'
import { setupSabrScheme } from '../../helpers/player/SabrSchemePlugin.js'
import { differentQuality, qualityOf } from '../../helpers/player/shown-quality.js'
import { isCastOpen } from '../../../android/cast'
import { followBarSwipe } from '../../../android/bar-swipe'
import { followDoubleTap } from '../../../android/double-tap'

const props = defineProps({
  format: {
    type: String,
    required: true
  },
  manifestSrc: {
    type: String,
    default: null
  },
  manifestMimeType: {
    type: String,
    required: true
  },
  sabrData: {
    type: Object,
    default: null
  },
  loudness: {
    type: Number,
    default: undefined
  },
  legacyFormats: {
    type: Array,
    default: () => ([])
  },
  startTime: {
    type: Number,
    default: null
  },
  captions: {
    type: Array,
    default: () => ([])
  },
  /** @type {import('vue').PropType<import('youtubei.js').Misc.Format[]>} */
  hlsAudioMetadata: {
    type: Array,
    default: () => ([])
  },
  chapters: {
    type: Array,
    default: () => ([])
  },
  currentChapterIndex: {
    type: Number,
    default: 0
  },
  chaptersSrc: {
    type: String,
    default: ''
  },
  storyboardSrc: {
    type: String,
    default: ''
  },
  videoId: {
    type: String,
    default: ''
  },
  channelId: {
    type: String,
    default: ''
  },
  title: {
    type: String,
    default: ''
  },
  thumbnail: {
    type: String,
    default: ''
  },
  autoplayPossible: {
    type: Boolean,
    default: false
  },
  autoplayEnabled: {
    type: Boolean,
    default: false
  },
  vrProjection: {
    type: String,
    default: null
  },
  startInFullscreen: {
    type: Boolean,
    default: false
  },
  /** As on youtube.com, shorts have only a few controls */
  isShort: {
    type: Boolean,
    default: false
  },
  /** A short has the Yandex voice-over in the menu of the player */
  canTranslate: {
    type: Boolean,
    default: false
  },
  startInPip: {
    type: Boolean,
    default: false
  },
  currentPlaybackRate: {
    type: Number,
    default: 1
  },
  delayLoadUntilUnix: {
    type: Number,
    default: 0
  },
})

const emit = defineEmits([
  'error',
  'loaded',
  'ended',
  'timeupdate',
  'toggle-autoplay',
  'playback-rate-updated',
  'skip-to-next',
  'skip-to-prev',
  'player-reload-requested',
  'voice-over',
])

/** @typedef {import('../../helpers/sponsorblock.js').SponsorBlockCategory} SponsorBlockCategory */

// The UTF-8 characters "h", "t", "t", and "p".
const HTTP_IN_HEX = 0x68747470

const RequestType = shaka.net.NetworkingEngine.RequestType
const AdvancedRequestType = shaka.net.NetworkingEngine.AdvancedRequestType
const TrackLabelFormat = shaka.ui.Overlay.TrackLabelFormat
const { Severity: ErrorSeverity, Category: ErrorCategory, Code: ErrorCode } = shaka.util.Error

const { locale, t } = useI18n()

/** @type {shaka.Player|null} */
let player = null

/** @type {shaka.ui.Overlay|null} */
let ui = null

const events = new EventTarget()

const container = useTemplateRef('container')
const video = useTemplateRef('video')
const vrCanvas = useTemplateRef('vrCanvas')

const hasLoaded = ref(false)

const hasMultipleAudioTracks = ref(false)
const isLive = ref(false)

const forceAspectRatio = ref(false)

const activeLegacyFormat = shallowRef(null)

let startInFullscreen = props.startInFullscreen
let startInPip = props.startInPip

/** @type {number|null} */
let restoreCaptionIndex = null

if (store.getters.getEnableSubtitlesByDefault && props.captions.length > 0) {
  restoreCaptionIndex = 0
}

// #region settings

const startPaused = window.ftElectron.takeStartPaused()

/** @type {import('vue').ComputedRef<boolean>} */
const autoplayVideos = computed(() => {
  return store.getters.getAutoplayVideos && !startPaused
})

/** @type {import('vue').ComputedRef<number>} */
const defaultSkipInterval = computed(() => {
  return store.getters.getDefaultSkipInterval
})

watch(defaultSkipInterval, (newValue) => {
  ui.configure({
    tapSeekDistance: newValue
  })
})

/** @type {import('vue').ComputedRef<number | 'auto'>} */
const defaultQuality = computed(() => {
  const value = store.getters.getDefaultQuality

  // TODO: Revert when auto is fixed (720 is the default setttings value)
  if (value === 'auto') { return 720 }
  // if (value === 'auto') { return value }

  return parseInt(value)
})

/** @type {import('vue').ComputedRef<boolean>} */
const enterFullscreenOnDisplayRotate = computed(() => {
  return store.getters.getEnterFullscreenOnDisplayRotate
})

watch(enterFullscreenOnDisplayRotate, (newValue) => {
  ui.configure({
    enableFullscreenOnRotation: newValue
  })
})

const seekingIsPossible = computed(() => {
  if (props.manifestMimeType !== 'application/x-mpegurl') {
    return true
  }

  const match = props.manifestSrc.match(/\/(?:manifest|playlist)_duration\/(\d+)\//)

  // Post live DVR HLS manifests URLs contain /force_finished/1
  return props.manifestSrc.includes('/force_finished/1') ||
    // Check how many seconds we are allowed to seek, 30 is too short, 3600 is an hour which is great
    (match != null && parseInt(match[1] || '0') > 30)
})

/** @type {import('vue').ComputedRef<number>} */
const defaultPlaybackRate = computed(() => {
  if (!seekingIsPossible.value) {
    return 1
  }

  return store.getters.getDefaultPlayback
})

watch(defaultPlaybackRate, (newValue) => {
  if (video.value) {
    video.value.defaultPlaybackRate = newValue
  }
})

const maxVideoPlaybackRate = computed(() => {
  return parseInt(store.getters.getMaxVideoPlaybackRate)
})

watch(maxVideoPlaybackRate, (newValue) => {
  ui.configure({
    playbackRateSliderMax: newValue
  })
})

const videoPlaybackRateInterval = computed(() => {
  return parseFloat(store.getters.getVideoPlaybackRateInterval)
})

watch(videoPlaybackRateInterval, (newValue) => {
  ui.configure({
    playbackRateSliderMin: newValue,
    playbackRateSliderStep: newValue,
  })
})

// 5 pills only as default for mobile
const playbackRates = [0.5, 0.75, 1, 1.5, 2]

/** @type {import('vue').ComputedRef<any[]>} */
const sponsorBlockExcludedChannels = computed(() => {
  return JSON.parse(store.getters.getSponsorBlockExcludedChannels)
})

/** @type {import('vue').ComputedRef<boolean>} */
const useSponsorBlock = computed(() => {
  return store.getters.getUseSponsorBlock
})

/** @type {import('vue').ComputedRef<boolean>} */
const shouldSkipSponsorBlockSegmentsOnChannel = computed(() => {
  return useSponsorBlock.value && !sponsorBlockExcludedChannels.value.some(c => c.name === props.channelId)
})

/** @type {import('vue').ComputedRef<boolean>} */
const sponsorBlockShowSkippedToast = computed(() => {
  return store.getters.getSponsorBlockShowSkippedToast
})

const sponsorSkips = computed(() => {
  // save some work when sponsorblock is disabled
  if (!useSponsorBlock.value) {
    return {}
  }

  /** @type {SponsorBlockCategory[]} */
  const sponsorCategories = ['sponsor',
    'selfpromo',
    'interaction',
    'intro',
    'outro',
    'preview',
    'music_offtopic',
    'filler'
  ]

  /** @type {Set<SponsorBlockCategory>} */
  const autoSkip = new Set()

  /** @type {SponsorBlockCategory[]} */
  const seekBar = []

  /** @type {Set<SponsorBlockCategory>} */
  const promptSkip = new Set()

  /**
   * @type {{
   *   [key in SponsorBlockCategory]: {
   *     color: string,
   *     skip: 'autoSkip' | 'promptToSkip' | 'showInSeekBar' | 'doNothing'
   *   }
    }} */
  const categoryData = {}

  sponsorCategories.forEach(x => {
    let sponsorVal = {}
    switch (x) {
      case 'sponsor':
        sponsorVal = store.getters.getSponsorBlockSponsor
        break
      case 'selfpromo':
        sponsorVal = store.getters.getSponsorBlockSelfPromo
        break
      case 'interaction':
        sponsorVal = store.getters.getSponsorBlockInteraction
        break
      case 'intro':
        sponsorVal = store.getters.getSponsorBlockIntro
        break
      case 'outro':
        sponsorVal = store.getters.getSponsorBlockOutro
        break
      case 'preview':
        sponsorVal = store.getters.getSponsorBlockRecap
        break
      case 'music_offtopic':
        sponsorVal = store.getters.getSponsorBlockMusicOffTopic
        break
      case 'filler':
        sponsorVal = store.getters.getSponsorBlockFiller
        break
    }

    if (sponsorVal.skip !== 'doNothing') {
      seekBar.push(x)
    }

    if (sponsorVal.skip === 'autoSkip') {
      autoSkip.add(x)
    }

    if (sponsorVal.skip === 'promptToSkip') {
      promptSkip.add(x)
    }

    categoryData[x] = sponsorVal
  })
  return { autoSkip, seekBar, promptSkip, categoryData }
})

// #endregion settings

// #region SponsorBlock

/**
 * @type {{
 *   uuid: string
 *   category: SponsorBlockCategory
 *   startTime: number,
 *   endTime: number
 * }[]}
 */
let sponsorBlockSegments = []
let sponsorBlockAverageVideoDuration = 0

/**
 * Yes a map would be much more suitable for this (unlike objects they retain the order that items were inserted),
 * but Vue 2 doesn't support reactivity on Maps, so we have to use an array instead
 * @type {import('vue').Ref<{uuid: string, translatedCategory: string, timeoutId: number}[]>}
 */
const skippedSponsorBlockSegments = ref([])

async function setupSponsorBlock() {
  let segments, averageDuration

  try {
    ({ segments, averageDuration } = await getSponsorBlockSegments(props.videoId, sponsorSkips.value.seekBar))
  } catch (e) {
    console.error(e)
    segments = []
  }

  // check if the component is already getting destroyed
  // which is possible because this function runs asynchronously
  if (!ui || !player) {
    return
  }

  if (segments.length > 0) {
    sponsorBlockSegments = segments
    sponsorBlockAverageVideoDuration = averageDuration

    createSponsorBlockMarkers(averageDuration)
  }
}

/**
 * @param {number} currentTime
 */
function skipSponsorBlockSegments(currentTime) {
  if (!shouldSkipSponsorBlockSegmentsOnChannel.value) {
    return
  }

  const { autoSkip } = sponsorSkips.value

  if (autoSkip.size === 0) {
    return
  }

  const video_ = video.value

  let newTime = 0
  const skippedSegments = []

  sponsorBlockSegments.forEach(segment => {
    if (autoSkip.has(segment.category) && currentTime < segment.endTime &&
      (segment.startTime <= currentTime ||
        // if we already have a segment to skip, check if there are any that are less than 150ms later,
        // so that we can skip them all in one go (especially useful on slow connections)
        (newTime > 0 && (segment.startTime < newTime || segment.startTime - newTime <= 0.150) && segment.endTime > newTime))) {
      newTime = segment.endTime
      skippedSegments.push(segment)
    }
  })

  if (newTime === 0 || video_.ended) {
    return
  }

  const videoEnd = player.seekRange().end

  if (Math.abs(videoEnd - currentTime) < 1 || video_.ended) {
    return
  }

  if (newTime > videoEnd || Math.abs(videoEnd - newTime) < 1) {
    newTime = videoEnd
  }

  video_.currentTime = newTime

  if (sponsorBlockShowSkippedToast.value) {
    skippedSegments.forEach(({ uuid, category }) => {
      // if the element already exists, just update the timeout, instead of creating a duplicate
      // can happen at the end of the video sometimes
      const existingSkip = skippedSponsorBlockSegments.value.find(skipped => skipped.uuid === uuid)
      if (existingSkip) {
        clearTimeout(existingSkip.timeoutId)

        existingSkip.timeoutId = setTimeout(() => {
          const index = skippedSponsorBlockSegments.value.findIndex(skipped => skipped.uuid === uuid)
          skippedSponsorBlockSegments.value.splice(index, 1)
        }, 2000)
      } else {
        skippedSponsorBlockSegments.value.push({
          uuid,
          translatedCategory: translateSponsorBlockCategory(category),
          timeoutId: setTimeout(() => {
            const index = skippedSponsorBlockSegments.value.findIndex(skipped => skipped.uuid === uuid)
            skippedSponsorBlockSegments.value.splice(index, 1)
          }, 2000)
        })
      }
    })
  }
}

// #endregion SponsorBlock

// #region player config

/**
 * @param {'dash'|'audio'|'legacy'} format
 * @param {boolean} useAutoQuality
 * @returns {shaka.extern.PlayerConfiguration}
 */
function getPlayerConfig(format, useAutoQuality = false) {
  return {
    // YouTube uses these values and they seem to work well in FreeTube too,
    // so we might as well use them
    streaming: {
      // Many shorts are left after a few seconds. Loaded to the end, each would cost YouTube's server a dozen requests
      // for nothing, and many requests make it block the address
      bufferingGoal: props.isShort ? 20 : 180,
      rebufferingGoal: 0.02,
      bufferBehind: 300
    },
    manifest: {
      disableVideo: format === 'audio',

      // makes captions work for live streams and doesn't seem to have any negative affect on VOD videos
      segmentRelativeVttTiming: true,
      dash: {
        manifestPreprocessorTXml
      },
    },
    abr: {
      enabled: useAutoQuality,

      // This only affects the "auto" quality, users can still manually select whatever quality they want.
      restrictToElementSize: useAutoQuality,

      // The first piece of the video is asked for before `setDashQuality` can select anything.
      // In another quality it would be thrown away, and the video would start later
      ...useAutoQuality || format !== 'dash'
        ? {}
        : {
            useNetworkInformation: false,
            defaultBandwidthEstimate: 1e12,
            restrictions: { maxHeight: defaultQuality.value, maxWidth: Math.ceil(defaultQuality.value * 16 / 9) }
          }
    },

    // The sound of the author, not "Stable Volume" or a dubbed one
    preferredAudio: [{ role: 'main' }],

    // Prioritise variants that are predicted to play:
    // - `smooth`: without dropping frames
    // - `powerEfficient` the spec is quite vague but in Chromium it should prioritise hardware decoding when available
    // https://developer.mozilla.org/en-US/docs/Web/API/MediaCapabilities/decodingInfo
    preferredDecodingAttributes: format === 'dash' ? ['smooth', 'powerEfficient'] : [],

    // Electron doesn't like YouTube's vp9 VR video streams and throws:
    // "CHUNK_DEMUXER_ERROR_APPEND_FAILED: Projection element is incomplete; ProjectionPoseYaw required."
    // So use the AV1 and h264 codecs instead which it doesn't reject
    preferredVideo: typeof props.vrProjection === 'string' ? [{ codec: 'av01' }, { codec: 'avc1' }] : []
  }
}

// #endregion player config

// #region UI config

const useVrMode = computed(() => {
  return props.format === 'dash' && props.vrProjection === 'EQUIRECTANGULAR'
})

const uiConfig = computed(() => {
  const { isShort } = props

  /** @type {shaka.extern.UIConfiguration} */
  const uiConfig = {
    controlPanelElements: isShort ? [] : ['time_and_duration', 'spacer', 'fullscreen'],
    topControlPanelElements: [
      ...isShort ? [] : ['ft_shrink'],
      'spacer',
      ...props.autoplayPossible && !isShort ? ['ft_autoplay_toggle'] : [],
      'ft_cast',
      ...isShort ? [] : ['ft_captions'],
      'overflow_menu'
    ],
    bigButtons: isShort ? [] : ['ft_skip_previous', 'play_pause_buffering', 'ft_skip_next'],
    overflowMenuButtons: [
      props.format === 'legacy' ? 'ft_legacy_quality' : 'quality',
      'playback_rate',
      'captions-settings',
      'ft_audio_tracks',
      ...props.canTranslate && isShort ? ['ft_voice_over'] : [],
      ...props.chapters.length > 0 && !isShort ? ['chapter'] : [],
      ...isLive.value || isShort ? [] : ['loop'],
      ...props.format === 'audio' ? [] : ['picture_in_picture']
    ],

    // only set this to label when we actually have labels, so that the warning doesn't show up
    // about it being set to labels, but that the audio tracks don't have labels
    trackLabelFormat: hasMultipleAudioTracks.value ? TrackLabelFormat.LABEL : TrackLabelFormat.LANGUAGE_ROLE,
    // Only set it to label if we added the captions ourselves,
    // some live streams come with subtitles in the DASH manifest, but without labels
    textTrackLabelFormat: props.captions.length > 0 ? TrackLabelFormat.LABEL : TrackLabelFormat.LANGUAGE,
    displayInVrMode: useVrMode.value
  }

  return uiConfig
})

/**
 * For the first call we want to set initial values for options that may change later,
 * as well as setting the options that we won't change again.
 *
 * For all subsequent calls we only want to reconfigure the options that have changed.
 * e.g. due to the active format changing or the user changing settings
 * @param {boolean} firstTime
 */
function configureUI(firstTime = false) {
  if (firstTime) {
    /** @type {shaka.extern.UIConfiguration} */
    const firstTimeConfig = {
      addSeekBar: seekingIsPossible.value,
      customContextMenu: false,
      doubleClickForFullscreen: false,
      enableTooltips: false,
      seekOnTaps: !props.isShort,
      // The first tap shows the buttons, but a short has none
      singleClickForPlayAndPause: props.isShort,
      // Else the first tap would only show them
      showUIAlways: props.isShort,
      seekBarColors: {
        // shaka-player's chapter markers only show up part of the time for the DASH and audio formats
        // the issue is clearly on the FreeTube side as shaka-player's demo page works fine and they show up all the time for the legacy formats.
        // As I have spent way too much time debugging it and still cannot make sense of it, we'll stick with FreeTube's own chapter markers for now.
        chapters: 'transparent',
        played: 'var(--primary-color)'
      },
      showAudioCodec: false,
      showVideoCodec: false,
      mediaSession: {
        // The WatchVideoInfo component handles that
        handleMetadata: false,
        // Need to override the default list so it doesn't override the next and previous video handlers in the WatchVideoPlaylist component.
        supportedActions: [
          'pause',
          'play',
          'seekbackward',
          'seekforward',
          'seekto'
        ]
      },

      // these have their own watchers
      enableFullscreenOnRotation: enterFullscreenOnDisplayRotate.value,
      playbackRateSliderMax: maxVideoPlaybackRate.value,
      playbackRateSliderMin: videoPlaybackRateInterval.value,
      playbackRateSliderStep: videoPlaybackRateInterval.value,
      playbackRates: playbackRates,
      tapSeekDistance: defaultSkipInterval.value,

      showUIOnPaused: false,

      // we have our own ones (shaka-player's ones are quite limited)
      enableKeyboardPlaybackControls: false,

      documentPictureInPicture: {
        enabled: false
      }
    }

    if (document.pictureInPictureEnabled) {
      firstTimeConfig.mediaSession.supportedActions.push('enterpictureinpicture')
    }

    // Combine the config objects so we only need to do one configure call
    // as shaka-player recreates the UI when you call configure
    Object.assign(firstTimeConfig, uiConfig.value)

    ui.configure(firstTimeConfig)
  } else {
    ui.configure(uiConfig.value)
  }
}

function addUICustomizations() {
  /** @type {HTMLDivElement} */
  const controlsContainer = ui.getControls().getControlsContainer()

  // title overlay when the video is fullscreened
  // placing this inside the controls container so that we can fade it in and out at the same time as the controls
  const fullscreenTitleOverlay = document.createElement('h1')
  fullscreenTitleOverlay.textContent = props.title
  fullscreenTitleOverlay.className = 'playerFullscreenTitleOverlay'
  fullscreenTitleOverlay.dir = 'auto'
  controlsContainer.appendChild(fullscreenTitleOverlay)

  if (hasLoaded.value && props.chapters.length > 0) {
    createChapterMarkers()
  }

  if (useSponsorBlock.value && sponsorBlockSegments.length > 0) {
    let duration
    if (hasLoaded.value) {
      const seekRange = player.seekRange()

      duration = seekRange.end - seekRange.start
    } else {
      duration = sponsorBlockAverageVideoDuration
    }

    createSponsorBlockMarkers(duration)
  }
}

watch(uiConfig, (newValue, oldValue) => {
  if (newValue !== oldValue && ui) {
    configureUI()
  }
})

watch(() => props.autoplayEnabled, (newValue, oldValue) => {
  if (newValue !== oldValue) {
    events.dispatchEvent(new CustomEvent('setAutoplay', {
      detail: newValue
    }))
  }
})

// #endregion UI config

// #region player locales

// shaka-player ships with some locales prebundled and already loaded
const loadedLocales = new Set(process.env.SHAKA_LOCALES_PREBUNDLED)

/**
 * @param {string} locale
 */
async function setLocale(locale) {
  // For most of FreeTube's locales, there is an equivalent one in shaka-player,
  // however if there isn't one we should fall back to US English.
  // At the time of writing "et", "eu", "gl", "is" don't have any translations
  const shakaLocale = PLAYER_LOCALE_MAPPINGS.get(locale) ?? 'en'

  const localization = ui.getControls().getLocalization()

  const cachedLocales = store.state.player.cachedPlayerLocales

  if (!loadedLocales.has(shakaLocale)) {
    if (!Object.hasOwn(cachedLocales, shakaLocale)) {
      await store.dispatch('cachePlayerLocale', shakaLocale)
    }

    localization.insert(shakaLocale, new Map(Object.entries(cachedLocales[shakaLocale])))

    loadedLocales.add(shakaLocale)
  }

  localization.changeLocale([shakaLocale])
}

watch(locale, setLocale)

// #endregion player locales

// #region video event handlers

// Many videos stop without a real end, which looks as if the player hung
const hasEnded = ref(false)

function handlePlay() {
  hasEnded.value = false

  window.ftElectron.startPowerSaveBlocker()

  if ('mediaSession' in navigator) {
    navigator.mediaSession.playbackState = 'playing'
  }
}

function handlePause() {
  stopPowerSaveBlocker()

  if ('mediaSession' in navigator) {
    navigator.mediaSession.playbackState = 'paused'
  }
}

function handleEnded() {
  hasEnded.value = true
  stopPowerSaveBlocker()

  if ('mediaSession' in navigator) {
    navigator.mediaSession.playbackState = 'none'
  }

  emit('ended')
}

function handleCanPlay() {
  // PiP can only be activated once the video's readState and video track are populated
  if (startInPip && props.format !== 'audio' && ui.getControls().isPiPAllowed()) {
    startInPip = false
    window.ftElectron.requestPiP()
  }
}

function updateVolume() {
  const video_ = video.value
  // Carried over to the next video
  sessionStorage.setItem('volume', video_.volume.toString())
  sessionStorage.setItem('muted', String(video_.muted))
}

/** @type {shaka.ui.SeekBar | null} */
let seekBar = null

function handleTimeupdate() {
  if (video.value) {
    const currentTime = video.value.currentTime

    emit('timeupdate', currentTime)

    // The line of a short is always visible, but Shaka draws it only together with the buttons
    if (props.isShort && seekBar && !ui.getControls().isOpaque()) {
      seekBar.setValue(currentTime)
      seekBar.update()
    }

    if (useSponsorBlock.value && sponsorBlockSegments.length > 0 && canSeek()) {
      skipSponsorBlockSegments(currentTime)
    }
  }
}

const videoElementWidth = ref(0)
const videoElementHeight = ref(0)

/** @type {ResizeObserver} */
const videoResizeObserver = new ResizeObserver(() => {
  if (video.value) {
    const devicePixelRatio = window.devicePixelRatio > 1 ? window.devicePixelRatio : 1
    const video_ = video.value

    videoElementWidth.value = video_.clientWidth * devicePixelRatio
    videoElementHeight.value = video_.clientHeight * devicePixelRatio
  }
})

/** @type {PictureInPictureWindow | null} */
let pipWindow = null
const pipWindowWidth = ref(null)
const pipWindowHeight = ref(null)

/**
 * @param {PictureInPictureEvent} event
 */
function handleEnterPictureInPicture(event) {
  pipWindow = event.pictureInPictureWindow
  handlePictureInPictureResize()
  pipWindow.addEventListener('resize', handlePictureInPictureResize)
}

function handleLeavePictureInPicture() {
  pipWindow.removeEventListener('resize', handlePictureInPictureResize)

  pipWindow = null
  pipWindowWidth.value = null
  pipWindowHeight.value = null
}

function handlePictureInPictureResize() {
  const devicePixelRatio = window.devicePixelRatio > 1 ? window.devicePixelRatio : 1

  pipWindowWidth.value = pipWindow.width * devicePixelRatio
  pipWindowHeight.value = pipWindow.height * devicePixelRatio
}

const playerWidth = computed(() => Math.round(pipWindowWidth.value ?? videoElementWidth.value))
const playerHeight = computed(() => Math.round(pipWindowHeight.value ?? videoElementHeight.value))

// #endregion video event handlers

// #region SABR

/** @type {shaka.extern.Manifest | undefined} */
let sabrManifest

/** @type {import('../../helpers/player/SabrSchemePlugin.js').SabrStream | undefined} */
let sabrStream
/** @type {AbortController | undefined} */
let sabrAbortController

if (props.sabrData) {
  sabrStream = /** @__NOINLINE__ */ setupSabrScheme(props.sabrData, () => player, () => sabrManifest, playerWidth, playerHeight)
  sabrAbortController = new AbortController()
  // Since there can be 2 requests at the same time (video + audio), we throttle the listener to only show the message once
  sabrStream.onBackoffRequested(throttle(({ backoffMs }) => {
    // Short waits are usual at the start of a video
    if (backoffMs < 3000) { return }

    showToast(
      ({ remainingMs }) => {
        // `+value` converts string back to float
        return t('Video.Watch.Remaining SABR backoff time: {remindingTimeSeconds}s', { remindingTimeSeconds: +(remainingMs / 1000).toFixed(1) })
      },
      // So that we don't see last countdown text like 0/N
      backoffMs,
      null,
      sabrAbortController.signal,
    )
  }, 1000))
  sabrStream.onReloadOnce(() => {
    sabrAbortController.abort()
    emit('player-reload-requested')
  })
}

// #endregion SABR

// #region request/response filters

/** @type {shaka.extern.ResponseFilter} */
async function responseFilter(type, response, context) {
  if (type === RequestType.SEGMENT) {
    const url = new URL(response.uri)

    if (url.protocol === 'sabr:') {
      return
    }

    if (response.data && response.data.byteLength > 4 &&
      new DataView(response.data).getUint32(0) === HTTP_IN_HEX) {
      // Interpret the response data as a URL string.
      const responseAsString = shaka.util.StringUtils.fromUTF8(response.data)

      const retryParameters = player.getConfiguration().streaming.retryParameters

      // Make another request for the redirect URL.
      const uris = [responseAsString]
      const redirectRequest = shaka.net.NetworkingEngine.makeRequest(uris, retryParameters)
      const requestOperation = player.getNetworkingEngine().request(type, redirectRequest, context)
      const redirectResponse = await requestOperation.promise

      // Modify the original response to contain the results of the redirect
      // response.
      response.data = redirectResponse.data
      response.headers = redirectResponse.headers
      response.uri = redirectResponse.uri
    } else {
      // Fix positioning for auto-generated subtitles
      if (url.hostname.endsWith('.youtube.com') && url.pathname === '/api/timedtext' &&
        url.searchParams.get('caps') === 'asr' && url.searchParams.get('kind') === 'asr' && url.searchParams.get('fmt') === 'vtt') {
        const stringBody = new TextDecoder().decode(response.data)
        // position:0% for LTR text and position:100% for RTL text
        const cleaned = stringBody.replaceAll(/ align:start position:(?:10)?0%$/gm, '')

        response.data = new TextEncoder().encode(cleaned).buffer
      }
    }
  } else if (type === RequestType.MANIFEST && context.type === AdvancedRequestType.MASTER_PLAYLIST) {
    const result = patchLiveHlsMainManifest(response.data, props.hlsAudioMetadata)

    if (result !== response.data) {
      response.data = result
    }
  } else if (type === RequestType.MANIFEST && context.type === AdvancedRequestType.MEDIA_PLAYLIST) {
    const url = new URL(response.uri)

    let modifiedText

    // The audio-only streams are actually raw AAC, so correct the file extension from `.ts` to `.aac`
    if (/\/itag\/23[34]\//.test(url.pathname) || url.searchParams.get('itag') === '233' || url.searchParams.get('itag') === '234') {
      modifiedText = new TextDecoder().decode(response.data).replaceAll('/file/seg.ts', '/file/seg.aac')
    }

    if (modifiedText) {
      response.data = new TextEncoder().encode(modifiedText).buffer
    }
  }
}

// #endregion request/response filters

// #region set quality

/**
 * @param {number} quality
 * @param {number | undefined} audioBandwidth
 * @param {string | undefined} label
 */
function setDashQuality(quality, audioBandwidth, label) {
  let variants = player.getVariantTracks()

  if (label) {
    variants = variants.filter(variant => variant.label === label)
  } else if (hasMultipleAudioTracks.value) {
    // default audio track
    const filteredVariants = variants.filter(variant => variant.audioRoles.includes('main'))
    // Sometimes there is nothing marked as main, don't filter in this case
    if (filteredVariants.length > 0) {
      variants = filteredVariants
    }
  }

  const isPortrait = variants[0].height > variants[0].width

  let matches = variants.filter(variant => {
    const { width, height } = variant
    const [primary, secondary] = isPortrait ? [width, height] : [height, width]
    const aspectRatio = secondary / primary
    const resolution = aspectRatio > 16 / 9 ? Math.round(secondary * 9 / 16) : primary
    return quality === resolution
  })

  if (matches.length === 0) {
    matches = variants.filter(variant => {
      return quality > (isPortrait ? variant.width : variant.height)
    })
  }

  matches.sort((a, b) => isPortrait ? b.width - a.width : b.height - a.height)

  let chosenVariant

  if (typeof audioBandwidth === 'number') {
    const width = matches[0].width
    const height = matches[0].height

    matches = matches.filter(variant => variant.width === width && variant.height === height)

    chosenVariant = findMostSimilarAudioBandwidth(matches, audioBandwidth)
  } else {
    // The one that plays already can differ from the first one only in the sound
    chosenVariant = matches.find(({ active, height }) => active && height === matches[0].height) ?? matches[0]
  }

  player.selectVariantTrack(chosenVariant)
}

/**
 * @param {number|null} playbackPosition
 * @param {number|undefined} previousQuality
 */
async function setLegacyQuality(playbackPosition = null, previousQuality = undefined) {
  if (typeof previousQuality === 'undefined') {
    if (defaultQuality.value === 'auto') {
      previousQuality = Infinity
    } else {
      previousQuality = defaultQuality.value
    }
  }

  /** @type {object[]} */
  const legacyFormats = props.legacyFormats
  if (legacyFormats.length === 0) { return }

  const isPortrait = legacyFormats[0].height > legacyFormats[0].width

  let matches = legacyFormats.filter(variant => {
    return previousQuality === isPortrait ? variant.width : variant.height
  })

  if (matches.length === 0) {
    matches = legacyFormats.filter(variant => {
      return previousQuality > isPortrait ? variant.width : variant.height
    })

    if (matches.length > 0) {
      matches.sort((a, b) => b.bitrate - a.bitrate)
    } else {
      matches = legacyFormats.sort((a, b) => a.bitrate - b.bitrate)
    }
  }

  hasMultipleAudioTracks.value = false

  events.dispatchEvent(new CustomEvent('setLegacyFormat', {
    detail: {
      format: matches[0],
      playbackPosition
    }
  }))
}

/** Set while the picture has another quality than the menu says: at the start, after a change, or in the format of last resort */
const shownQuality = ref('')

function updateShownQuality() {
  if (!player || !video.value) { return }

  const chosen = props.format === 'legacy' ? undefined : player.getVariantTracks().find(track => track.active)
  shownQuality.value = differentQuality(video.value, chosen)
}

/** What the user has chosen and what the connection carries instead, while that is less */
let lowered = null
let qualityChangedAt = 0
let qualityRaisedAt = 0
let failedRaises = 0

function handleSeeking() {
  hasEnded.value = false
  qualityChangedAt = Date.now()
}

/** Lowers the quality on a slow connection instead of stopping, and brings it back later */
function followConnection() {
  if (!player || !hasLoaded.value || props.format !== 'dash' || isLive.value) { return }

  const { buffered, currentTime, duration, paused, readyState } = video.value
  const tracks = player.getVariantTracks()
  const active = tracks.find(track => track.active)
  if (!active) { return }

  /** @type {Map<number, shaka.extern.Track>} */
  const byQuality = new Map()
  for (const track of tracks.filter(({ audioId, hdr }) => audioId === active.audioId && hdr === active.hdr).sort((a, b) => a.bandwidth - b.bandwidth)) {
    byQuality.set(qualityOf(track.width, track.height), track)
  }

  const current = qualityOf(active.width, active.height)
  // Another quality than the one set here is a choice in the menu
  if (lowered?.to !== current) { lowered = null }

  let ahead = 0
  for (let i = 0; i < buffered.length; i++) {
    if (buffered.start(i) <= currentTime + 0.1 && buffered.end(i) > currentTime) { ahead = buffered.end(i) - currentTime }
  }
  // Before the first picture the video counts as paused too
  if (paused && ahead < LITTLE && readyState > HTMLMediaElement.HAVE_CURRENT_DATA) { return }

  const wanted = lowered?.from ?? current
  const now = Date.now()
  const quality = adaptQuality({
    levels: [...byQuality].map(([quality, { bandwidth }]) => ({ quality, bandwidth })).sort((a, b) => a.quality - b.quality),
    current,
    wanted,
    speed: speedMeter.speed(),
    ahead,
    left: duration - currentTime,
    since: (now - qualityChangedAt) / 1000,
    failed: failedRaises
  })
  if (quality === null) { return }

  const isRaised = quality > current
  if (isRaised) {
    qualityRaisedAt = now
  } else {
    failedRaises = now - qualityRaisedAt < 60_000 ? failedRaises + 1 : 0
    if (!lowered) { showToast(t('App.Slow connection', { quality }), 5000) }
  }

  lowered = quality < wanted ? { from: wanted, to: quality } : null
  qualityChangedAt = now
  // Without the clearing up to 3 minutes would still come in the old quality
  player.selectVariantTrack(byQuality.get(quality), true, isRaised ? 15 : LITTLE)
}

const followTimer = setInterval(followConnection, 1000)

// #endregion set quality

// #region custom player controls

const { Controls: shakaControls, OverflowMenu: shakaOverflowMenu } = shaka.ui

function registerAudioTrackSelection() {
  /** @implements {shaka.extern.IUIElement.Factory} */
  class AudioTrackSelectionFactory {
    create(rootElement, controls) {
      return new AudioTrackSelection(rootElement, controls)
    }
  }

  const audioTrackSelectionFactory = new AudioTrackSelectionFactory()

  shakaControls.registerElement('ft_audio_tracks', audioTrackSelectionFactory)
  shakaOverflowMenu.registerElement('ft_audio_tracks', audioTrackSelectionFactory)
}

let lastCaption = null

/** The first one is in the language of the user. The choice stays for the next videos, as on youtube.com */
function toggleCaptions() {
  const tracks = player.getTextTracks()
  const active = tracks.find(track => track.active)
  if (active) { lastCaption = active.label }

  player.selectTextTrack(active ? null : tracks.find(({ label }) => label === lastCaption) ?? tracks[0])
  store.dispatch('updateEnableSubtitlesByDefault', !active)
}

function registerCaptionsButton() {
  shakaControls.registerElement('ft_captions', {
    create: (rootElement, controls) => new CaptionsButton(toggleCaptions, rootElement, controls)
  })
}

function registerAutoplayToggle() {
  events.addEventListener('toggleAutoplay', () => {
    emit('toggle-autoplay')
  })

  /**
   * @implements {shaka.extern.IUIElement.Factory}
   */
  class AutoplayToggleFactory {
    create(rootElement, controls) {
      return new AutoplayToggle(props.autoplayEnabled, events, rootElement, controls)
    }
  }

  const autoplayToggleFactory = new AutoplayToggleFactory()

  shakaControls.registerElement('ft_autoplay_toggle', autoplayToggleFactory)
  shakaOverflowMenu.registerElement('ft_autoplay_toggle', autoplayToggleFactory)
}

function registerLegacyQualitySelection() {
  events.addEventListener('setLegacyFormat', async (/** @type {CustomEvent} */ event) => {
    const { format, playbackPosition, restoreCaptionIndex: restoreCaptionIndex_ = null } = event.detail

    if (restoreCaptionIndex_ !== null) {
      restoreCaptionIndex = restoreCaptionIndex_
    }

    activeLegacyFormat.value = event.detail.format
    try {
      await player.load(format.url, playbackPosition, format.mimeType)
    } catch (error) {
      handleError(error, 'setLegacyFormat', event.detail)
    }
  })

  /**
   * @implements {shaka.extern.IUIElement.Factory}
   */
  class LegacyQualitySelectionFactory {
    create(rootElement, controls) {
      return new LegacyQualitySelection(
        activeLegacyFormat.value,
        props.legacyFormats,
        events,
        rootElement,
        controls
      )
    }
  }

  const legacyQualitySelectionFactory = new LegacyQualitySelectionFactory()

  shakaControls.registerElement('ft_legacy_quality', legacyQualitySelectionFactory)
  shakaOverflowMenu.registerElement('ft_legacy_quality', legacyQualitySelectionFactory)
}

function registerShortControls() {
  shakaControls.registerSeekBar({
    create(rootElement, controls) {
      seekBar = new shaka.ui.SeekBar(rootElement, controls)
      return seekBar
    }
  })

  shakaOverflowMenu.registerElement('ft_voice_over', {
    create(rootElement, controls) {
      return new VoiceOverButton(() => emit('voice-over'), rootElement, controls)
    }
  })
}

/** The video goes into the corner */
function registerShrinkButton() {
  shakaControls.registerElement('ft_shrink', {
    create(rootElement, controls) {
      const element = new shaka.ui.Element(rootElement, controls)
      const button = document.createElement('button')
      button.className = 'shrinkButton'
      button.ariaLabel = t('Close')
      button.addEventListener('click', () => window.dispatchEvent(new Event('shrink-video')))
      rootElement.append(button)
      return element
    }
  })

  shakaControls.registerElement('ft_cast', {
    create(rootElement, controls) {
      const element = new shaka.ui.Element(rootElement, controls)
      const button = document.createElement('button')
      button.className = 'castButton'
      button.ariaLabel = t('App.Cast')
      button.append(icon({ prefix: 'fas', iconName: 'yt-cast' }).node[0])
      button.addEventListener('click', () => { isCastOpen.value = true })
      rootElement.append(button)
      return element
    }
  })

  for (const name of ['ft_skip_previous', 'ft_skip_next']) {
    shakaControls.registerBigElement(name, {
      create: (rootElement, controls) => new SkipButton(events, rootElement, controls, name === 'ft_skip_next' ? 'next' : 'previous')
    })
  }
}

function registerSkipButtons() {
  // skip to next video button
  events.addEventListener('nextVideo', () => {
    emit('skip-to-next')
  })

  class SkipNextButtonFactory {
    create(rootElement, controls) {
      return new SkipButton(events, rootElement, controls, 'next')
    }
  }

  const skipNextButtonFactory = new SkipNextButtonFactory()

  shakaControls.registerElement('ft_skip_next', skipNextButtonFactory)
  shakaOverflowMenu.registerElement('ft_skip_next', skipNextButtonFactory)

  // skip to previous video button
  events.addEventListener('previousVideo', () => {
    emit('skip-to-prev')
  })

  class SkipPreviousButtonFactory {
    create(rootElement, controls) {
      return new SkipButton(events, rootElement, controls, 'previous')
    }
  }

  const skipPreviousButtonFactory = new SkipPreviousButtonFactory()

  shakaControls.registerElement('ft_skip_previous', skipPreviousButtonFactory)
  shakaOverflowMenu.registerElement('ft_skip_previous', skipPreviousButtonFactory)
}

/**
 * As shaka-player doesn't let you unregister custom control factories,
 * overwrite them with `null` instead so the referenced objects
 * (e.g. {@linkcode events}) can get garbage collected
 */
function cleanUpCustomPlayerControls() {
  shakaControls.registerElement('ft_audio_tracks', null)
  shakaOverflowMenu.registerElement('ft_audio_tracks', null)

  shakaControls.registerElement('ft_captions', null)

  shakaControls.registerElement('ft_autoplay_toggle', null)
  shakaOverflowMenu.registerElement('ft_autoplay_toggle', null)

  shakaControls.registerElement('ft_legacy_quality', null)
  shakaOverflowMenu.registerElement('ft_legacy_quality', null)

  if (seekBar) {
    shakaControls.registerSeekBar(new shaka.ui.SeekBar.Factory())
    shakaOverflowMenu.registerElement('ft_voice_over', null)
    seekBar = null
  }

  shakaControls.registerElement('ft_next_previous', null)
  shakaOverflowMenu.registerElement('ft_next_previous', null)

  shakaControls.registerElement('ft_skip_previous', null)
  shakaOverflowMenu.registerElement('ft_skip_previous', null)
}

// #endregion custom player controls

// #region mouse and keyboard helpers

/**
 * @param {number} delta
 * @param {boolean} snapToClosestInterval
 */
function changePlayBackRate(delta, snapToClosestInterval = false) {
  let newPlaybackRateString = (player.getPlaybackRate() + delta).toFixed(2)
  let newPlaybackRate = parseFloat(newPlaybackRateString)

  if (snapToClosestInterval) {
    const currentPlaybackRate = player.getPlaybackRate()
    const videoPlaybackRateIntervalVal = videoPlaybackRateInterval.value

    // Modified from https://github.com/shaka-project/shaka-player/blob/v5.3.2/ui/playback_rate_selection.js#L206-L221
    const min = videoPlaybackRateInterval.value
    const max = maxVideoPlaybackRate.value
    const current = currentPlaybackRate
    const step = videoPlaybackRateIntervalVal
    // Snap current rate to the nearest step grid point, then apply delta.
    // Slightly different from `shaka-player
    // When delta > 0, snap to lower number & vice versa (by adding or subtracting 0.001
    const snapped = Math.round(current / step + (delta < 0 ? 0.001 : -0.001)) * step
    const raw = snapped + delta
    // Eliminate floating-point noise (e.g. 0.05 * 20 → 1.0000000000000002).
    const next = parseFloat((Math.round(raw / step) * step).toPrecision(10))
    const clamped = Math.max(min, Math.min(max, next))
    newPlaybackRate = clamped
    newPlaybackRateString = clamped.toFixed(2)
  }

  // The following error is thrown if you go below 0.07:
  // The provided playback rate (0.05) is not in the supported playback range.
  if (newPlaybackRate > 0.07 && newPlaybackRate <= maxVideoPlaybackRate.value) {
    if (newPlaybackRate === defaultPlaybackRate.value) {
      player.cancelTrickPlay()
    } else {
      player.trickPlay(newPlaybackRate, false)
    }

    showValueChange(`${newPlaybackRateString}x`)
  }
}

function canSeek() {
  if (!player || !hasLoaded.value) {
    return false
  }

  const seekRange = player.seekRange()

  // Seeking not possible e.g. with live HLS
  if (seekRange.start === seekRange.end || !seekingIsPossible.value) {
    return false
  }

  return true
}

/**
 * @param {number} seconds The number of seconds to seek by, positive values seek forwards, negative ones seek backwards
 * @param {boolean} canSeekResult Allow functions that have already checked whether seeking is possible, to skip the extra check (e.g. frameByFrame)
 * @param {boolean} showPopUp Whether to show a pop-up with the seconds seeked
 */
function seekBySeconds(seconds, canSeekResult = false, showPopUp = false) {
  if (!(canSeekResult || canSeek())) {
    return
  }

  const seekRange = player.seekRange()

  const video_ = video.value

  const currentTime = video_.currentTime
  const newTime = currentTime + seconds

  if (newTime < seekRange.start) {
    video_.currentTime = seekRange.start
  } else if (newTime > seekRange.end) {
    if (isLive.value) {
      player.goToLive()
    } else {
      video_.currentTime = seekRange.end
    }
  } else {
    video_.currentTime = newTime
  }
  if (showPopUp) {
    const popUpLayout = seconds > 0
      ? { icon: 'arrow-right', invertContentOrder: true }
      : { icon: 'arrow-left', invertContentOrder: false }
    // `+value` converts string back to float
    const formattedSeconds = +Math.abs(seconds).toFixed(2)
    showValueChange(`${formattedSeconds}s`, popUpLayout.icon, popUpLayout.invertContentOrder)
  }

  showOverlayControls()
}

// #endregion mouse and keyboard helpers

// #region keyboard shortcuts

/**
 * determines whether the jump to the previous or next chapter
 * with the the keyboard shortcuts, should be done
 * first it checks whether there are any chapters (the array is also empty if chapters are hidden)
 * it also checks that CTRL was pressed
 * @param {KeyboardEvent} event the keyboard event
 * @param {string} direction the direction of the jump either previous or next
 */
function canChapterJump(event, direction) {
  const currentChapter = props.currentChapterIndex
  return props.chapters.length > 0 &&
    (direction === 'previous' ? currentChapter > 0 : props.chapters.length - 1 !== currentChapter) &&
    event.ctrlKey
}

/**
 * @param {number} step
 */
function frameByFrame(step) {
  if (props.format === 'audio' || !canSeek()) {
    return
  }

  video.value.pause()

  /** @type {number} */
  let fps
  if (props.format === 'legacy') {
    fps = activeLegacyFormat.value.fps
  } else {
    fps = player.getVariantTracks().find(track => track.active).frameRate
  }

  const frameTime = 1 / fps
  const dist = frameTime * step
  seekBySeconds(dist, true)
}

/**
 * @param {KeyboardEvent} event
 */
function keyboardShortcutHandler(event) {
  if (!player) {
    return
  }

  if (document.activeElement.classList.contains('ft-input') || document.activeElement.tagName === 'SELECT' || event.altKey) {
    return
  }

  // allow chapter jump keyboard shortcuts
  if (event.ctrlKey && event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') {
    return
  }

  // allow copying text
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'c') {
    return
  }

  const video_ = video.value

  // Skip to next video in playlist or recommended
  if (event.shiftKey && event.key.toLowerCase() === 'n') {
    emit('skip-to-next')
    return
  }

  // Skip to previous video in playlist
  if (event.shiftKey && event.key.toLowerCase() === 'p') {
    emit('skip-to-prev')
    return
  }

  switch (event.key.toLowerCase()) {
    case KeyboardShortcuts.VIDEO_PLAYER.GENERAL.FULLSCREEN:
      // Toggle full screen
      event.preventDefault()
      ui.getControls().toggleFullScreen()
      break
    case KeyboardShortcuts.VIDEO_PLAYER.GENERAL.MUTE:
      // Toggle mute only if metakey is not pressed
      if (!event.metaKey) {
        event.preventDefault()
        const isMuted = !video_.muted
        video_.muted = isMuted

        const messageIcon = isMuted ? 'volume-mute' : 'volume-high'
        const message = isMuted ? '0%' : `${Math.round(video_.volume * 100)}%`
        showValueChange(message, messageIcon)
      }
      break
  }

  if (!hasLoaded.value) {
    return
  }

  switch (event.key.toLowerCase()) {
    case ' ':
    case 'spacebar': // older browsers might return spacebar instead of a space character
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.PLAY:
      // Toggle Play/Pause
      event.preventDefault()
      video_.paused ? video_.play() : video_.pause()
      showOverlayControls()
      break
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.LARGE_REWIND:
      // Rewind by 2x the time-skip interval (in seconds)
      event.preventDefault()
      seekBySeconds(-defaultSkipInterval.value * player.getPlaybackRate() * 2, false, true)
      break
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.LARGE_FAST_FORWARD:
      // Fast-Forward by 2x the time-skip interval (in seconds)
      event.preventDefault()
      seekBySeconds(defaultSkipInterval.value * player.getPlaybackRate() * 2, false, true)
      break
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.DECREASE_VIDEO_SPEED:
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.DECREASE_VIDEO_SPEED_ALT:
      // Decrease playback rate by user configured interval
      event.preventDefault()
      changePlayBackRate(-videoPlaybackRateInterval.value, true)
      break
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.INCREASE_VIDEO_SPEED:
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.INCREASE_VIDEO_SPEED_ALT:
      // Increase playback rate by user configured interval
      event.preventDefault()
      changePlayBackRate(videoPlaybackRateInterval.value, true)
      break
    case KeyboardShortcuts.VIDEO_PLAYER.GENERAL.CAPTIONS: {
      // Toggle caption/subtitles

      if (player.getTextTracks().length > 0) {
        event.preventDefault()
        toggleCaptions()
        showOverlayControls()
      }
      break
    }
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.SMALL_REWIND:
      if (event.shiftKey) {
        break
      }
      event.preventDefault()
      if (canChapterJump(event, 'previous')) {
        // Jump to the previous chapter
        video_.currentTime = props.chapters[props.currentChapterIndex - 1].startSeconds
        showOverlayControls()
      } else {
        // Rewind by the time-skip interval (in seconds)
        seekBySeconds(-defaultSkipInterval.value * player.getPlaybackRate(), false, true)
      }
      break
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.SMALL_FAST_FORWARD:
      if (event.shiftKey) {
        break
      }
      event.preventDefault()
      if (canChapterJump(event, 'next')) {
        // Jump to the next chapter
        video_.currentTime = (props.chapters[props.currentChapterIndex + 1].startSeconds)
        showOverlayControls()
      } else {
        // Fast-Forward by the time-skip interval (in seconds)
        seekBySeconds(defaultSkipInterval.value * player.getPlaybackRate(), false, true)
      }
      break
    case KeyboardShortcuts.VIDEO_PLAYER.GENERAL.PICTURE_IN_PICTURE:
      // Toggle picture in picture
      if (props.format !== 'audio') {
        const controls = ui.getControls()
        if (controls.isPiPAllowed()) {
          controls.togglePiP()
        }
      }
      break
    case '0':
    case '1':
    case '2':
    case '3':
    case '4':
    case '5':
    case '6':
    case '7':
    case '8':
    case '9': {
      // Jump to percentage in the video
      if (canSeek()) {
        event.preventDefault()

        // use seek range instead of duration so that it works for live streams too
        const seekRange = player.seekRange()

        const length = seekRange.end - seekRange.start
        const percentage = parseInt(event.key) / 10

        video_.currentTime = seekRange.start + (length * percentage)
        showOverlayControls()
      }
      break
    }
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.LAST_FRAME:
      if (!event.metaKey && video_.paused) {
        event.preventDefault()
        // Return to previous frame
        frameByFrame(-1)
      }
      break
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.NEXT_FRAME:
      if (video_.paused) {
        event.preventDefault()
        // Advance to next frame
        frameByFrame(1)
      }
      break
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.HOME:
      // Jump to beginning of video
      if (canSeek()) {
        event.preventDefault()
        // use seek range instead of duration so that it works for live streams too
        const seekRange = player.seekRange()
        video_.currentTime = seekRange.start
        showOverlayControls()
      }
      break
    case KeyboardShortcuts.VIDEO_PLAYER.PLAYBACK.END:
      // Jump to end of video
      if (canSeek()) {
        event.preventDefault()
        // use seek range instead of duration so that it works for live streams too
        const seekRange = player.seekRange()
        video_.currentTime = seekRange.end
        showOverlayControls()
      }
      break
  }
}

// #endregion keyboard shortcuts

/** Pieces of the video that failed since the last one that was loaded */
let failedTries = 0
let failingSince = 0

/**
 * @param {shaka.util.Error} error
 * @returns {boolean} whether the player tries again by itself
 */
function waitForConnection(error) {
  // The patience ends only a while after the loaded part has run out
  if (failedTries === 0 || !player.isBuffering()) { failingSince = Date.now() }

  const failingFor = Date.now() - failingSince
  if (failingFor > PATIENCE && isConnectionLost(error)) {
    // With no network at all a new session cannot help. Else the server of the video is the one that is gone
    isNetworkThere().then((isThere) => {
      if (!player) { return }
      if (isThere) { handleError(error, 'the server of the video is gone'); return }
      failingSince = Date.now()
      player.retryStreaming()
    })
    return true
  }

  const seconds = secondsToRetry(error, failedTries, failingFor)
  if (seconds === null || !player.retryStreaming(seconds)) { return false }

  failedTries++
  console.warn(`The connection is lost, next try in ${seconds} s`, error.data)
  return true
}

let ignoreErrors = false

/**
 * @param {shaka.util.Error} error
 * @param {string} context
 * @param {object?} details
 */
function handleError(error, context, details) {
  // These two errors are just wrappers around another error, so use the original error instead
  // As they can be nested (e.g. multiple googlevideo redirects because the server was far away from the user) we should pick the inner most one
  while (error.code === ErrorCode.REQUEST_FILTER_ERROR || error.code === ErrorCode.RESPONSE_FILTER_ERROR) {
    error = error.data[0]
  }

  // Allow shaka-player to retry on potentially recoverable network errors
  if (error.severity === ErrorSeverity.RECOVERABLE && error.category === ErrorCategory.NETWORK) {
    /** @type {keyof ErrorCategory} */
    const categoryText = Object.keys(ErrorCategory).find((/** @type {keyof ErrorCategory} */ key) => ErrorCategory[key] === error.category)

    /** @type {keyof ErrorCode} */
    const codeText = Object.keys(ErrorCode).find((/** @type {keyof ErrorCode} */ key) => ErrorCode[key] === error.code)

    console.warn(
      'Recoverable network error retrying...\n' +
      `Category: ${categoryText} (${error.category})\n` +
      `Code: ${codeText} (${error.code})\n` +
      'Data', error.data
    )
    return
  }

  if (context === 'shaka error handler' && waitForConnection(error)) { return }

  logShakaError(error, context, props.videoId, details)

  // text related errors aren't serious (captions and seek bar thumbnails), so we should just log them
  // TODO: consider only emitting when the severity is crititcal?
  if (
    !ignoreErrors &&
    error.category !== shaka.util.Error.Category.TEXT &&
    !(error.code === shaka.util.Error.Code.BAD_HTTP_STATUS && error.data[0].startsWith('https://www.youtube.com/api/timedtext'))
  ) {
    // don't react to multiple consecutive errors, otherwise we don't give the format fallback from the previous error a chance to work
    ignoreErrors = true

    emit('error', error)

    stopPowerSaveBlocker()

    if ('mediaSession' in navigator) {
      navigator.mediaSession.playbackState = 'none'
    }
  }
}

// #region seek bar markers

/**
 * @param {number} duration As the sponsorblock segments can sometimes load before the video does, we need to pass in the duration here
 */
function createSponsorBlockMarkers(duration) {
  addMarkers(
    sponsorBlockSegments.map(segment => {
      const markerDiv = document.createElement('div')

      markerDiv.title = translateSponsorBlockCategory(segment.category)
      markerDiv.className = `sponsorBlockMarker main${sponsorSkips.value.categoryData[segment.category].color}`
      markerDiv.style.width = `${((segment.endTime - segment.startTime) / duration) * 100}%`
      markerDiv.style.left = `${(segment.startTime / duration) * 100}%`

      return markerDiv
    })
  )
}

function createChapterMarkers() {
  const { start, end } = player.seekRange()
  const duration = end - start

  /**
   * @type {{
   *   title: string,
   *   timestamp: string,
   *   startSeconds: number,
   *   endSeconds: number,
   *   thumbnail?: string
   * }[]}
   */
  const chapters = props.chapters

  addMarkers(
    chapters.map(chapter => {
      const markerDiv = document.createElement('div')

      markerDiv.title = chapter.title
      markerDiv.className = 'chapterMarker'
      // Due to unknown reasons, there are offsets to the left of actual timestamp on seek bar for later timestamps
      // The markers will be adjusted to the left to align with the chapter previews
      const extraOffsetPercentAbs = Math.pow(((chapter.startSeconds - (duration * 0.5)) / duration), 2)
      const extraOffsetPercent = chapter.startSeconds > duration * 0.5 ? -extraOffsetPercentAbs : extraOffsetPercentAbs
      markerDiv.style.left = `calc(${((chapter.startSeconds) / duration) * 100 + extraOffsetPercent}% - 1px)`

      return markerDiv
    })
  )
}

/**
 * @param {HTMLDivElement[]} markers
 */
function addMarkers(markers) {
  const seekBarContainer = container.value.querySelector('.shaka-seek-bar-container')

  if (seekBarContainer.firstElementChild?.classList.contains('markerContainer')) {
    /** @type {HTMLDivElement} */
    const markerBar = seekBarContainer.firstElementChild

    markers.forEach(marker => markerBar.appendChild(marker))
  } else {
    const markerBar = document.createElement('div')
    markerBar.className = 'markerContainer'

    markers.forEach(marker => markerBar.appendChild(marker))

    seekBarContainer.insertBefore(markerBar, seekBarContainer.firstElementChild)
  }
}

// #endregion seek bar markers

// #region offline message

const isOffline = ref(!navigator.onLine)
const isBuffering = ref(false)

function onlineHandler() {
  isOffline.value = false
}

function offlineHandler() {
  isOffline.value = true
}

function fullscreenChangeHandler() {
  nextTick(showOverlayControls)
}

window.addEventListener('online', onlineHandler)
window.addEventListener('offline', offlineHandler)

// Only display the offline message while buffering/the loading symbol is visible.
// If we briefly lose the connection but it comes back before the buffer is empty,
// the user won't notice anything so we don't need to display the message.
const showOfflineMessage = computed(() => {
  return isOffline.value && isBuffering.value
})

// #endregion offline message

// #region setup
const initLoadWaitTimeToastAC = new AbortController()

onMounted(async () => {
  const videoElement = video.value
  setGain(videoElement, 'loudness', loudnessGain(props.loudness))

  const volume = sessionStorage.getItem('volume')
  if (volume !== null) {
    videoElement.volume = parseFloat(volume)
  }

  const muted = sessionStorage.getItem('muted')
  if (muted !== null) {
    // as sessionStorage stores string values which are truthy by default so we must check with 'true'
    // otherwise 'false' will be returned as true as well
    videoElement.muted = (muted === 'true')
  }

  const localPlayer = new shaka.Player()

  ui = new shaka.ui.Overlay(
    localPlayer,
    container.value,
    videoElement,
    vrCanvas.value
  )
  // Until configureUI() shaka shows its own set of buttons
  container.value.classList.add('unready')

  if (!props.isShort) {
    followDoubleTap(container.value, handleTaps)
    followBarSwipe(container.value)
  }

  // This has to be called after creating the UI, so that the player uses the UI's UITextDisplayer
  // otherwise it uses the browsers native captions which get displayed underneath the UI controls
  await localPlayer.attach(videoElement)

  videoElement.playbackRate = props.currentPlaybackRate
  videoElement.defaultPlaybackRate = defaultPlaybackRate.value

  // check if the component is already getting destroyed
  // which is possible because this function runs asynchronously
  if (!ui) {
    return
  }

  const controls = ui.getControls()
  player = controls.getPlayer()

  player.addEventListener('buffering', event => {
    isBuffering.value = event.buffering
  })

  player.addEventListener('error', event => handleError(event.detail, 'shaka error handler'))
  player.addEventListener('segmentappended', () => { failedTries = 0 })

  player.configure(getPlayerConfig(props.format, defaultQuality.value === 'auto'))

  player.getNetworkingEngine().registerRequestFilter(requestFilter)
  player.getNetworkingEngine().registerResponseFilter(responseFilter)

  await setLocale(locale.value)

  // check if the component is already getting destroyed
  // which is possible because this function runs asynchronously
  if (!ui || !player) {
    return
  }

  videoResizeObserver.observe(videoElement)

  registerAudioTrackSelection()
  registerAutoplayToggle()
  registerCaptionsButton()
  registerLegacyQualitySelection()
  registerSkipButtons()
  registerShrinkButton()
  if (props.isShort) { registerShortControls() }

  controls.addEventListener('uiupdated', addUICustomizations)
  configureUI(true)
  container.value.classList.remove('unready')

  document.removeEventListener('keydown', keyboardShortcutHandler)
  document.addEventListener('keydown', keyboardShortcutHandler)
  document.addEventListener('fullscreenchange', fullscreenChangeHandler)

  player.addEventListener('loading', () => {
    hasLoaded.value = false
  })

  player.addEventListener('loaded', handleLoaded)

  for (const event of ['loaded', 'variantchanged', 'adaptation']) {
    player.addEventListener(event, updateShownQuality)
  }

  if (props.format !== 'legacy') {
    player.addEventListener('streaming', () => {
      if (props.format === 'dash') {
        const firstVariant = player.getVariantTracks()[0]

        // force the player aspect ratio to 16:9 to avoid overflowing the layout
        forceAspectRatio.value = firstVariant.width / firstVariant.height < 1.5
      }
    })
  } else if (props.legacyFormats.length > 0) {
    // force the player aspect ratio to 16:9 to avoid overflowing the layout, when the video is too tall

    const firstFormat = props.legacyFormats[0]
    forceAspectRatio.value = firstFormat.width / firstFormat.height < 1.5
  }

  if (useSponsorBlock.value && sponsorSkips.value.seekBar.length > 0) {
    setupSponsorBlock()
  }

  window.addEventListener('beforeunload', stopPowerSaveBlocker)

  // shaka-player doesn't start with the cursor hidden, so hide it here for instances in which the
  // cursor is in the video player area when the video first loads
  container.value.classList.add('no-cursor')

  await performFirstLoad()
  // Whatever runs after `performFirstLoad` might be after switching to another page due to SABR backoff

  player?.addEventListener('ratechange', () => {
    emit('playback-rate-updated', player.getPlaybackRate())
  })
})
onUnmounted(() => {
  initLoadWaitTimeToastAC.abort()
})

async function performFirstLoad() {
  if (sabrStream) {
    // Longer timeout for receiving larger responses
    player.configure({
      streaming: {
        retryParameters: {
          timeout: 30 * 1000 * 2,
        }
      }
    })
  } else {
    // Reset to default value
    player.configure({
      streaming: {
        retryParameters: {
          timeout: 30 * 1000,
        }
      }
    })
  }

  const initialLoadDelayMs = props.delayLoadUntilUnix - Date.now()
  if (initialLoadDelayMs > 0 && (props.format === 'legacy' || props.manifestMimeType !== MANIFEST_TYPE_SABR)) {
    showToast(
      ({ remainingMs }) => {
        // `+value` converts string back to float
        return t('Video.Watch.Remaining preroll-ad time: {remindingTimeSeconds}s', { remindingTimeSeconds: +(remainingMs / 1000).toFixed(1) })
      },
      // So that we don't see last countdown text like 0/N
      initialLoadDelayMs,
      null,
      initLoadWaitTimeToastAC.signal,
    )
    await new Promise((resolve) => setTimeout(resolve, initialLoadDelayMs))
  }

  if (props.format === 'dash' || props.format === 'audio') {
    try {
      await player.load(props.manifestSrc, props.startTime, props.manifestMimeType)

      if (defaultQuality.value !== 'auto') {
        if (props.format === 'dash') {
          setDashQuality(defaultQuality.value)
        } else {
          let variants = player.getVariantTracks()

          if (hasMultipleAudioTracks.value) {
            // default audio track
            variants = variants.filter(variant => variant.audioRoles.includes('main'))
          }

          const highestBandwidth = Math.max(...variants.map(variant => variant.audioBandwidth))
          variants = variants.filter(variant => variant.audioBandwidth === highestBandwidth)

          player.selectVariantTrack(variants[0])
        }
      }
    } catch (error) {
      handleError(error, 'loading dash/audio manifest and setting default quality in mounted')
    }
  } else {
    await setLegacyQuality(props.startTime)
  }
}

/**
 * Adds the captions and thumbnail tracks, also restores the previously selected captions track,
 * if this was triggered by a format change and the user had the captions enabled.
 */
async function handleLoaded() {
  hasLoaded.value = true
  qualityChangedAt = Date.now()
  // The limits of the start would hold back the "auto" quality later
  player.configure({ abr: { restrictToElementSize: true, restrictions: { maxHeight: Infinity, maxWidth: Infinity } } })
  emit('loaded')

  // ideally we would set this in the `streaming` event handler, but for HLS this is only set to true after the loaded event fires.
  isLive.value = player.isLive()
  // getAudioTracks() returns an empty array when no variant is active, so we can't do this in the `streaming` event
  hasMultipleAudioTracks.value = deduplicateAudioTracks(player.getAudioTracks()).size > 1

  if (props.format !== 'legacy' && props.manifestMimeType === MANIFEST_TYPE_SABR) {
    sabrManifest = player.getManifest()
    if (props.format === 'dash') { rememberFormats(player.getVariantTracks().find(track => track.active)) }
  }

  // For SABR we include the thumbnails, chapters and subtitles in the manifest
  if (props.format === 'legacy' || props.manifestMimeType !== MANIFEST_TYPE_SABR) {
    const promises = []

    for (const caption of props.captions) {
      if (props.format === 'legacy') {
        const url = new URL(caption.url)

        if (url.hostname.endsWith('.youtube.com') && url.pathname === '/api/timedtext' &&
          url.searchParams.get('caps') === 'asr' && url.searchParams.get('kind') === 'asr' && url.searchParams.get('fmt') === 'vtt') {
          promises.push((async () => {
            try {
              const response = await fetch(caption.url)
              let text = await response.text()

              // position:0% for LTR text and position:100% for RTL text
              text = text.replaceAll(/ align:start position:(?:10)?0%$/gm, '')

              const url = `data:${caption.mimeType};charset=utf-8,${encodeURIComponent(text)}`

              await player.addTextTrackAsync(
                url,
                caption.language,
                'captions',
                caption.mimeType,
                undefined, // codec, only needed if the captions are inside a container (e.g. mp4)
                caption.label
              )
            } catch (error) {
              if (error instanceof shaka.util.Error) {
                handleError(error, 'addTextTrackAsync', caption)
              } else {
                console.error(error)
              }
            }
          })())
        } else {
          promises.push(
            player.addTextTrackAsync(
              caption.url,
              caption.language,
              'captions',
              caption.mimeType,
              undefined, // codec, only needed if the captions are inside a container (e.g. mp4)
              caption.label
            )
              .catch(error => handleError(error, 'addTextTrackAsync', caption))
          )
        }
      } else {
        promises.push(
          player.addTextTrackAsync(
            caption.url,
            caption.language,
            'captions',
            caption.mimeType,
            undefined, // codec, only needed if the captions are inside a container (e.g. mp4)
            caption.label
          )
            .catch(error => handleError(error, 'addTextTrackAsync', caption))
        )
      }
    }

    if (!isLive.value && props.storyboardSrc) {
      promises.push(
        // Only log the error, as the thumbnails are a nice to have
        // If an error occurs with them, it's not critical
        player.addThumbnailsTrack(props.storyboardSrc, 'text/vtt')
          .catch(error => logShakaError(error, 'addThumbnailsTrack', props.videoId, props.storyboardSrc))
      )
    }

    if (!isLive.value && props.chaptersSrc.length > 0) {
      promises.push(
        // Only log the error, as the chapters are a nice to have (we have our own UI outside of the player too)
        // If an error occurs with them, it is not critical
        player.addChaptersTrack(props.chaptersSrc, 'und', 'text/vtt')
          .catch(error => logShakaError(error, 'addChaptersTrack', props.videoId, props.chaptersSrc))
      )
    }

    await Promise.all(promises)
  }

  if (restoreCaptionIndex !== null) {
    const index = restoreCaptionIndex
    restoreCaptionIndex = null

    const textTrack = player.getTextTracks()[index]

    if (textTrack) {
      player.selectTextTrack(textTrack)
    }
  }

  if (props.chapters.length > 0) {
    createChapterMarkers()
  }

  if (startInFullscreen) {
    startInFullscreen = false
    window.ftElectron.requestFullscreen()
  }
}

watch(
  () => props.format,
  /**
   * Handles changing between formats. It tries its best to backup and restore the settings:
   * - playback position
   * - paused state
   * - audio track
   * - captions track
   * - video quality
   * @param {'dash'|'audio'|'legacy'} newFormat
   * @param {'dash'|'audio'|'legacy'} oldFormat
   */
  async (newFormat, oldFormat) => {
    ignoreErrors = true

    // format switch happened before the player loaded, probably because of an error
    // as there are no previous player settings to restore, we should treat it like this was the original format
    if (!hasLoaded.value) {
      try {
        await player.unload()
      } catch { }

      ignoreErrors = false

      player.configure(getPlayerConfig(newFormat, defaultQuality.value === 'auto'))

      await performFirstLoad()
      return
    }

    const video_ = video.value

    const wasPaused = video_.paused

    let useAutoQuality = oldFormat === 'legacy' ? defaultQuality.value === 'auto' : player.getConfiguration().abr.enabled

    if (!wasPaused) {
      video_.pause()
    }

    const playbackPosition = video_.currentTime

    const activeCaptionIndex = player.getTextTracks().findIndex(caption => caption.active)

    if (activeCaptionIndex >= 0) {
      restoreCaptionIndex = activeCaptionIndex

      // hide captions before switching as shaka/the browser doesn't clean up the displayed captions
      // when switching away from the legacy formats
      player.selectTextTrack(null)
    } else {
      restoreCaptionIndex = null
    }

    if (newFormat === 'audio' || newFormat === 'dash') {
      let label
      let audioBandwidth
      let dimension

      if (oldFormat === 'legacy' && newFormat === 'dash') {
        const legacyFormat = activeLegacyFormat.value

        if (!useAutoQuality) {
          dimension = legacyFormat.height > legacyFormat.width ? legacyFormat.width : legacyFormat.height
        }
      } else if (oldFormat !== 'legacy') {
        const track = player.getVariantTracks().find(track => track.active)

        if (typeof track.audioBandwidth === 'number') {
          audioBandwidth = track.audioBandwidth
        }

        if (track.label) {
          label = track.label
        }
      }

      if (oldFormat === 'audio' && newFormat === 'dash' && !useAutoQuality) {
        if (defaultQuality.value !== 'auto') {
          dimension = defaultQuality.value
        } else {
          // Use auto as we don't know what resolution to pick
          useAutoQuality = true
        }
      }

      try {
        await player.unload()
      } catch { }

      ignoreErrors = false

      player.configure(getPlayerConfig(newFormat, useAutoQuality))

      try {
        await player.load(props.manifestSrc, playbackPosition, props.manifestMimeType)

        if (useAutoQuality) {
          if (label) {
            const audioTracks = deduplicateAudioTracks(player.getAudioTracks()).values()

            for (const track of audioTracks) {
              if (label === track.label) {
                player.selectAudioTrack(track)
                break
              }
            }
          }
        } else {
          if (dimension) {
            setDashQuality(dimension, audioBandwidth, label)
          } else {
            let variants = player.getVariantTracks()

            if (label) {
              variants = variants.filter(variant => variant.label === label)
            } else if (variants.length > 1) {
              // default audio track
              const filteredVariants = variants.filter(variant => variant.audioRoles.includes('main'))
              // Sometimes there is nothing marked as main, don't filter in this case
              if (filteredVariants.length > 0) {
                variants = filteredVariants
              }
            }

            let chosenVariant

            if (typeof audioBandwidth === 'number') {
              chosenVariant = findMostSimilarAudioBandwidth(variants, audioBandwidth)
            } else {
              chosenVariant = variants.reduce((previous, current) => {
                return previous === null || current.bandwidth > previous.bandwidth ? current : previous
              }, null)
            }

            player.selectVariantTrack(chosenVariant)
          }
        }
      } catch (error) {
        handleError(error, 'loading dash/audio manifest for format switch', `${oldFormat} -> ${newFormat}`)
      }
      activeLegacyFormat.value = null
    } else {
      let previousQuality

      if (oldFormat === 'dash') {
        const previousTrack = player.getVariantTracks().find(track => track.active)

        previousQuality = previousTrack.height > previousTrack.width ? previousTrack.width : previousTrack.height
      }

      try {
        await player.unload()
      } catch { }

      ignoreErrors = false

      await setLegacyQuality(playbackPosition, previousQuality)
    }

    if (wasPaused) {
      video_.pause()
    }
  }
)

// #endregion setup

// #region tear down

onBeforeUnmount(() => {
  hasLoaded.value = false
  clearInterval(followTimer)
  releaseSound(video.value)

  document.removeEventListener('keydown', keyboardShortcutHandler)
  document.removeEventListener('fullscreenchange', fullscreenChangeHandler)

  if (videoResizeObserver) {
    videoResizeObserver.disconnect()
  }

  cleanUpCustomPlayerControls()

  stopPowerSaveBlocker()
  window.removeEventListener('beforeunload', stopPowerSaveBlocker)

  if ('mediaSession' in navigator) {
    navigator.mediaSession.playbackState = 'none'
  }

  skippedSponsorBlockSegments.value.forEach(segment => clearTimeout(segment.timeoutId))

  window.removeEventListener('online', onlineHandler)
  window.removeEventListener('offline', offlineHandler)
})

// #endregion tear down

// #region functions used by the watch page

/**
 * Vue's lifecycle hooks are synchonous, so if we destroy the player in {@linkcode onBeforeUnmount},
 * it won't be finished in time, as the player destruction is asynchronous.
 * To workaround that we destroy the player first and wait for it to finish before we unmount this component.
 *
 * @returns {Promise<{ startNextVideoInFullscreen: boolean, startNextVideoInPip: boolean }>}
 */
async function destroyPlayer() {
  ignoreErrors = true

  let uiState = { startNextVideoInFullscreen: false, startNextVideoInPip: false }

  if (ui) {
    if (ui.getControls()) {
      // save the state of player settings to reinitialize them upon next creation
      const controls = ui.getControls()
      uiState = {
        startNextVideoInFullscreen: controls.isFullScreenEnabled(),
        startNextVideoInPip: controls.isPiPEnabled()
      }
    }

    // destroying the ui also destroys the player
    await ui.destroy()
    ui = null
    player = null
  } else if (player) {
    await player.destroy()
    player = null
  }

  if (sabrStream) {
    sabrStream.cleanup()
    sabrAbortController?.abort()
  }

  // shaka-player doesn't clear these itself, which prevents shaka.ui.Overlay from being garbage collected
  // Should really be fixed in shaka-player but it's easier just to do it ourselves
  if (container.value) {
    container.value.ui = null
  }

  if (video.value) {
    video.value.ui = null
  }

  return uiState
}

defineExpose({
  hasLoaded,

  getVideo: () => video.value,
  isPaused: () => video.value.paused,
  pause: () => video.value.pause(),
  play: () => video.value.play(),
  getCurrentTime: () => video.value.currentTime,
  /**
   * @param {number} time
   */
  setCurrentTime: (time) => {
    video.value.currentTime = time
  },
  exitFullscreen: () => {
    const controls = ui?.getControls()
    if (controls?.isFullScreenEnabled()) { controls.toggleFullScreen() }
  },
  destroyPlayer
})

// #endregion functions used by the watch page

const showValueChangePopup = ref(false)
const valueChangeMessage = ref('')
const valueChangeIcon = ref(null)
const invertValueChangeContentOrder = ref(false)
let valueChangeTimeout = null

function showOverlayControls() {
  ui.getControls().showUI()
}

/** The seconds of the taps at a side of the video, negative to the left, 0: nothing to show */
const tapSeek = ref(0)
const tapSeekText = computed(() => new Intl.NumberFormat(locale.value, { style: 'unit', unit: 'second' }).format(Math.abs(tapSeek.value)))
let tapSeekTimeout

/**
 * @param {1 | -1} side
 * @param {number} steps
 */
function handleTaps(side, steps) {
  if (!canSeek()) { return false }

  seekBySeconds(side * defaultSkipInterval.value, true)
  // As in the YouTube app: only the seconds, without the buttons over the picture
  ui.getControls().hideUI()

  tapSeek.value = side * steps * defaultSkipInterval.value
  clearTimeout(tapSeekTimeout)
  tapSeekTimeout = setTimeout(() => { tapSeek.value = 0 }, 650)
  return true
}

/**
 * Shows a popup with a message and an icon on top of the video player.
 * @param {string} message - The message to display.
 * @param {string} icon - The icon to display.
 * @param {boolean} invertContentOrder - Whether to invert the order of the icon and message.
 */
function showValueChange(message, icon = null, invertContentOrder = false) {
  valueChangeMessage.value = message
  valueChangeIcon.value = icon
  showValueChangePopup.value = true
  invertValueChangeContentOrder.value = invertContentOrder

  if (valueChangeTimeout) {
    clearTimeout(valueChangeTimeout)
  }

  valueChangeTimeout = setTimeout(() => {
    showValueChangePopup.value = false
  }, 2000)

  showOverlayControls()
}
</script>

<style src="shaka-player/dist/controls.css" />
<style scoped src="./FtShakaVideoPlayer.css" />
