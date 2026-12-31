<template>
  <div>
    <nav
      class="chips"
      :aria-label="$t('App.Explore')"
    >
      <RouterLink
        v-for="{ path, label } in topics"
        :key="path"
        class="chip"
        :to="path"
        replace
        :aria-current="topicPath === path ? 'page' : null"
      >
        {{ label }}
      </RouterLink>
    </nav>
    <TvFeed
      v-for="(feed, index) in feeds"
      v-show="index === 0"
      :key="feed"
      :load="load"
      @loaded="isLoaded => showFeed(feed, isLoaded)"
    />
    <PullRefresh
      v-if="PullRefresh"
      :is-loading="feeds.length > 1"
      @refresh="feeds.push(++lastFeed)"
    />
  </div>
</template>

<script setup>
import { computed, onActivated, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'

import TvFeed from '../../components/TvFeed/TvFeed.vue'

import store from '../../store/index'

import { getTvPage, TV_PAGES } from '../../helpers/api/account'
import { getSignedOutHome } from '../../helpers/api/signed-out-home'
import { showToast } from '../../helpers/utils'

const PullRefresh = process.env.IS_ANDROID ? require('../../../android/PullRefresh.vue').default : null

const TOPICS = {
  music: TV_PAGES.MUSIC,
  gaming: TV_PAGES.GAMING,
  sports: TV_PAGES.SPORTS,
  live: TV_PAGES.LIVE
}

const { t } = useI18n()
const route = useRoute()

const signedIn = computed(() => store.getters.getSignedIn)

const topic = ref(route.params.topic)
// The page stays alive while another one is shown, and must not change then
watch(route, () => {
  if (route.path.startsWith('/home')) { topic.value = route.params.topic }
})

const topicPath = computed(() => topic.value in TOPICS ? `/home/${topic.value}` : '/home')

/** While the page is refreshed there is a second one, out of sight until its videos are there */
const feeds = ref([0])
let lastFeed = 0

function startAgain() {
  feeds.value = [++lastFeed]
}

watch([topicPath, signedIn], startAgain)

/**
 * @param {number} feed
 * @param {boolean} isLoaded
 */
function showFeed(feed, isLoaded) {
  if (feed === feeds.value[0]) { return }

  if (isLoaded) {
    feeds.value = [feed]
    // The page can be left before the videos come
    if (route.path.startsWith('/home')) { window.scrollTo(0, 0) }
  } else {
    feeds.value.pop()
    showToast(t('App.Load error'))
  }
}

/** The way back shows the same videos in the same place, a click on Home asks for new ones */
let isFirstVisit = true
onActivated(() => {
  if (!isFirstVisit && !window.history.state?.forward) { startAgain() }
  isFirstVisit = false
})

const topics = computed(() => [
  { path: '/home', label: t('App.All') },
  { path: '/home/music', label: t('App.Music') },
  { path: '/home/gaming', label: t('App.Gaming') },
  { path: '/home/sports', label: t('App.Sports') },
  { path: '/home/live', label: t('App.Live') }
])

/** @param {string | null} continuation */
async function load(continuation) {
  const page = TOPICS[topic.value]

  if (page) {
    // The playlists of these pages are only a small part of them
    return { ...await getTvPage(page, continuation), playlists: [] }
  } else if (signedIn.value) {
    return { ...await getTvPage(TV_PAGES.HOME, continuation), playlists: [] }
  } else {
    return await getSignedOutHome()
  }
}
</script>

<style scoped src="./Home.css" />
