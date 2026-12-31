<template>
  <nav
    class="topNav"
    :class="{ topNavBarColor: barColor, searchOpen: showSearchContainer }"
  >
    <template v-if="showSearchContainer || !isMainPage">
      <button
        class="navButton back"
        type="button"
        :aria-label="t('Back')"
        @click="goBack"
      >
        <FontAwesomeIcon :icon="['fas', 'arrow-left']" />
      </button>
      <button
        v-if="!showSearchContainer && route.params.query"
        class="searchField"
        type="button"
        @click="toggleSearchContainer"
      >
        <span dir="auto">{{ route.params.query }}</span>
      </button>
      <h1
        v-else-if="!showSearchContainer"
        class="pageTitle"
      >
        {{ pageTitle }}
      </h1>
    </template>
    <div class="side">
      <button
        v-if="!hideSearchBar"
        class="navSearchButton navButton"
        :aria-label="t('Search Bar.Open Search Container')"
        :title="t('Search Bar.Open Search Container')"
        @click="toggleSearchContainer"
      >
        <FontAwesomeIcon
          class="navIcon"
          :icon="['fas', 'search']"
        />
      </button>
      <button
        class="castButton navButton"
        type="button"
        :aria-label="t('App.Cast')"
        :title="t('App.Cast')"
        @click="isCastOpen = true"
      >
        <FontAwesomeIcon
          class="navIcon"
          :icon="['fas', cast.tv === null ? 'yt-cast' : 'yt-cast-connected']"
        />
      </button>
      <MenuButton />
    </div>
    <div class="middle">
      <div
        v-if="!hideSearchBar"
        v-show="showSearchContainer"
        class="searchContainer"
      >
        <FtInput
          ref="searchInput"
          :placeholder="route.path.startsWith('/music') ? t('App.Search music') : t('App.Search')"
          class="searchInput"
          is-search
          :action-button-label="t('Search Bar.Search')"
          :data-list="activeDataList"
          :data-list-properties="activeDataListProperties"
          show-clear-text-button
          show-data-when-empty
          @input="getSearchSuggestionsDebounce"
          @click="goToSearch"
          @clear="clearLastSuggestionQuery"
          @remove="removeSearchHistoryEntryInDbAndCache"
        />
        <button
          v-if="route.path.startsWith('/music')"
          class="listenOpen navButton"
          type="button"
          :aria-label="t('App.Recognise song')"
          @click="openListening"
        >
          <FontAwesomeIcon
            class="navIcon"
            :icon="['fas', 'microphone']"
          />
        </button>
      </div>
      <ListenSheet
        v-if="isListening"
        @close="isListening = false"
        @found="searchHeard"
      />
    </div>
    <AccountMenu class="side end" />
  </nav>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed, nextTick, ref, shallowRef, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'

import FtInput from '../FtInput/FtInput.vue'
import AccountMenu from '../AccountMenu/AccountMenu.vue'
import MenuButton from '../SideNav/MenuButton.vue'

import store from '../../store/index'

import { SEARCH_RESULTS_DISPLAY_LIMIT } from '../../../constants'
import { debounce, openInternalPath } from '../../helpers/utils'
import { clearLocalSearchSuggestionsSession, getLocalClip, getLocalSearchSuggestions } from '../../helpers/api/local'
import { cast, isCastOpen } from '../../../android/cast'
import ListenSheet from '../../../android/music/ListenSheet.vue'
import { closeWithBack } from '../../../android/navigation'

const { t } = useI18n()

const route = useRoute()
const router = useRouter()

const isMainPage = computed(() => /^\/(home|subscriptions$|library|music$)/.test(route.path))
const pageTitle = computed(() => {
  if (route.path.startsWith('/feed/')) { return route.params.id === 'WL' ? t('App.Watch later') : t('App.Liked videos') }
  const names = { '/history': t('App.History'), '/userplaylists': t('App.Playlists'), '/settings': t('App.Settings'), '/about': t('About.About') }
  return names[route.path] ?? ''
})

function goBack() {
  // The same as the button of the phone
  if (!window.fontubeBack()) { router.replace('/home') }
}

const showSearchContainer = ref(false)
/** @type {import('vue').ShallowRef<string[]>} */
const searchSuggestionsDataList = shallowRef([])
const lastSuggestionQuery = ref('')

/** @type {import('vue').ComputedRef<boolean>} */
const hideSearchBar = computed(() => store.getters.getHideSearchBar)
/** @type {import('vue').ComputedRef<boolean>} */
const enableSearchSuggestions = computed(() => store.getters.getEnableSearchSuggestions)
/** @type {import('vue').ComputedRef<string>} */
const barColor = computed(() => store.getters.getBarColor)

const usingOnlySearchHistoryResults = computed(() => lastSuggestionQuery.value.length === 0)

/** @type {import('vue').ComputedRef<string[]>} */
const latestMatchingSearchHistoryNames = computed(() => {
  return store.getters.getLatestMatchingSearchHistoryNames(lastSuggestionQuery.value)
})

/** @type {import('vue').ComputedRef<string[]>} */
const latestSearchHistoryNames = computed(() => store.getters.getLatestSearchHistoryNames)

const activeDataList = computed(() => {
  // show latest search history when the search bar is empty
  if (usingOnlySearchHistoryResults.value) {
    return latestSearchHistoryNames.value
  }

  const searchResults = [...latestMatchingSearchHistoryNames.value]

  if (enableSearchSuggestions.value) {
    for (const searchSuggestion of searchSuggestionsDataList.value) {
      // prevent duplicate results between search history entries and YT search suggestions
      if (latestMatchingSearchHistoryNames.value.includes(searchSuggestion)) {
        continue
      }

      searchResults.push(searchSuggestion)

      if (searchResults.length === SEARCH_RESULTS_DISPLAY_LIMIT) {
        break
      }
    }
  }

  return searchResults
})

const activeDataListProperties = computed(() => {
  const searchHistoryEntriesCount = usingOnlySearchHistoryResults.value
    ? latestSearchHistoryNames.value.length
    : latestMatchingSearchHistoryNames.value.length

  const properties = []

  for (let i = 0; i < activeDataList.value.length; i++) {
    properties.push(i < searchHistoryEntriesCount
      ? { isRemoveable: true, iconName: 'clock-rotate-left' }
      : { isRemoveable: false, iconName: 'magnifying-glass' }
    )
  }

  return properties
})

const searchInput = useTemplateRef('searchInput')

/** @type {import('vue').ComputedRef<any>} */
const searchSettings = computed(() => store.getters.getSearchSettings)

const isListening = ref(false)

function openListening() {
  // The keyboard would lie over the sheet
  searchInput.value.blur()
  isListening.value = true
}

/** @param {string} text the song that was recognised */
function searchHeard(text) {
  isListening.value = false
  goToSearch(text)
}

/** @param {string} queryText */
function goToSearch(queryText) {
  searchInput.value.blur()
  showSearchContainer.value = false

  clearLocalSearchSuggestionsSession()

  if (route.path.startsWith('/music') && queryText.trim()) {
    openInternalPath({ path: `/music/search/${encodeURIComponent(queryText.trim())}` })
    return
  }

  store.dispatch('getYoutubeUrlInfo', queryText).then(async (result) => {
    switch (result.urlType) {
      case 'clip':
      case 'video': {
        let videoId, timestamp, playlistId

        if (result.urlType === 'video') {
          videoId = result.videoId
          timestamp = result.timestamp
          playlistId = result.playlistId
        } else if (result.urlType === 'clip') {
          const clipResult = await getLocalClip(result.clipId)
          videoId = clipResult.videoId
          timestamp = clipResult.startTime
        }

        const query = {}
        if (timestamp) {
          query.timestamp = timestamp
        }
        if (playlistId && playlistId.length > 0) {
          query.playlistId = playlistId
        }

        openInternalPath({
          path: `/watch/${videoId}`,
          query
        })
        break
      }

      case 'playlist': {
        const { playlistId, query } = result

        openInternalPath({
          path: `/playlist/${playlistId}`,
          query
        })
        break
      }

      case 'search': {
        const { searchQuery, query } = result

        openInternalPath({
          path: `/search/${encodeURIComponent(searchQuery)}`,
          query
        })
        break
      }

      case 'hashtag': {
        const { hashtag } = result
        openInternalPath({
          path: `/hashtag/${encodeURIComponent(hashtag)}`
        })

        break
      }

      case 'post': {
        const { postId, query } = result

        openInternalPath({
          path: `/post/${postId}`,
          query
        })
        break
      }

      case 'channel': {
        const { channelId, subPath, url } = result

        openInternalPath({
          path: `/channel/${channelId}/${subPath}`,
          query: {
            url,
          }
        })
        break
      }

      case 'subscriptions':
      case 'history':
      case 'userplaylists':
        openInternalPath({
          path: `/${result.urlType}`
        })
        break

      case 'invalid_url':
      default: {
        openInternalPath({
          path: `/search/${encodeURIComponent(queryText)}`,
          query: {
            prioritize: searchSettings.value.prioritize,
            time: searchSettings.value.time,
            type: searchSettings.value.type,
            duration: searchSettings.value.duration,
            // Array proxy cannot be cloned during IPC call
            features: [...searchSettings.value.features],
          }
        })
      }
    }
  })
}

function clearLastSuggestionQuery() {
  lastSuggestionQuery.value = ''
}

/**
 * @param {string} text
 */
function updateSearchInputText(text) {
  searchInput.value?.setText(text)
}

/**
 * @param {string} query
 */
function getSearchSuggestionsDebounce(query) {
  if (query === lastSuggestionQuery.value) {
    return
  }

  lastSuggestionQuery.value = query

  if (enableSearchSuggestions.value) {
    debounceSearchResults(query.trim())
  }
}

const debounceSearchResults = debounce(/** @param {string} query */(query) => {
  getSearchSuggestionsLocal(query)
}, 200)

/**
 * @param {string} query
 */
async function getSearchSuggestionsLocal(query) {
  searchSuggestionsDataList.value = query.length > 0
    ? await getLocalSearchSuggestions(query)
    : []
}

/**
 * @param {string} query
 */
function removeSearchHistoryEntryInDbAndCache(query) {
  store.dispatch('removeSearchHistoryEntry', query)
  store.commit('removeFromSessionSearchHistory', query)
}

function toggleSearchContainer() {
  showSearchContainer.value = !showSearchContainer.value
}

let forgetBack = null

watch(showSearchContainer, async (isOpen) => {
  forgetBack?.()
  forgetBack = isOpen ? closeWithBack(() => { showSearchContainer.value = false }) : null
  if (isOpen) {
    // The query of the page below, not the one of an earlier search
    const query = route.params.query ?? ''
    updateSearchInputText(query)
    lastSuggestionQuery.value = query
    await nextTick()
    searchInput.value?.focus()
  }
})
// `route` is the page below a video
watch(() => router.currentRoute.value.fullPath, () => { showSearchContainer.value = false })
</script>

<style scoped lang="scss" src="./TopNav.scss" />
