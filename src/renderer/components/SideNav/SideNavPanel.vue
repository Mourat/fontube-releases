<template>
  <div
    ref="panel"
    class="panel"
    :class="{ open }"
  >
    <div
      v-for="(section, index) in sections"
      :key="index"
      class="section"
    >
      <RouterLink
        v-for="{ to, label, icon } in section.entries"
        :key="to"
        class="entry"
        :to="to"
        :title="label"
        :aria-label="label"
        :aria-current="isCurrent(to) ? 'page' : null"
      >
        <img
          v-if="to === '/library' && photo"
          class="icon accountPhoto"
          :src="photo"
          alt=""
        >
        <FontAwesomeIcon
          v-else
          class="icon"
          :icon="['fas', isCurrent(to) && FILLED_ICONS.includes(icon) ? `${icon}-filled` : icon]"
        />
        <span class="label">{{ label }}</span>
      </RouterLink>
      <template v-if="section.channels">
        <RouterLink
          v-for="channel in shownChannels"
          :key="channel.id"
          class="entry"
          :to="`/channel/${channel.id}`"
          :title="channel.name"
          :aria-current="route.params.id === channel.id ? 'page' : null"
        >
          <img
            v-if="channel.thumbnail"
            class="channelThumbnail"
            loading="lazy"
            :src="channel.thumbnail"
            alt=""
          >
          <FontAwesomeIcon
            v-else
            class="icon"
            :icon="['fas', 'circle-user']"
          />
          <span
            class="label"
            dir="auto"
          >{{ channel.name }}</span>
        </RouterLink>
        <button
          v-if="channels.length > SHOWN_CHANNELS"
          class="entry"
          type="button"
          @click="showAllChannels = !showAllChannels"
        >
          <FontAwesomeIcon
            class="icon"
            :icon="['fas', showAllChannels ? 'angle-up' : 'angle-down']"
          />
          <span class="label">{{ showAllChannels ? t('App.Show fewer') : t('App.Show more') }}</span>
        </button>
      </template>
    </div>
  </div>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed, ref, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'

import store from '../../store/index'

const SHOWN_CHANNELS = 7
const FILLED_ICONS = ['yt-home', 'yt-shorts', 'yt-subscriptions', 'yt-person-circle', 'yt-gear', 'yt-music-video', 'yt-gaming', 'yt-trophy', 'yt-bookmark', 'yt-thumb-up', 'yt-clock']

const props = defineProps({
  open: Boolean
})

const { locale, t } = useI18n()
const route = useRoute()

/** @type {import('vue').ComputedRef<boolean>} */
const signedIn = computed(() => store.getters.getSignedIn)

const sections = computed(() => [
  // The closed menu shows only this section, at the same place, so that nothing moves under the mouse when it opens
  {
    entries: [
      { to: '/home', label: t('App.Home'), icon: 'yt-home' },
      { to: '/shorts', label: 'Shorts', icon: 'yt-shorts' },
      { to: '/music', label: t('App.Music'), icon: 'yt-music-video' },
      { to: '/subscriptions', label: t('App.Subscriptions'), icon: 'yt-subscriptions' },
      { to: '/library', label: t('App.Library'), icon: 'yt-person-circle' }
    ]
  },
  ...channels.value.length > 0 ? [{ channels: true }] : [],
  {
    entries: [
      { to: '/history', label: t('App.History'), icon: 'yt-history' },
      { to: '/userplaylists', label: t('App.Playlists'), icon: 'yt-playlist' },
      ...signedIn.value
        ? [
            { to: '/feed/WL', label: t('App.Watch later'), icon: 'yt-clock' },
            { to: '/feed/LL', label: t('App.Liked videos'), icon: 'yt-thumb-up' }
          ]
        : []
    ]
  },
  {
    entries: [
      { to: '/home/music', label: t('App.Music'), icon: 'yt-music-video' },
      { to: '/home/gaming', label: t('App.Gaming'), icon: 'yt-gaming' },
      { to: '/home/sports', label: t('App.Sports'), icon: 'yt-trophy' },
      { to: '/home/live', label: t('App.Live'), icon: 'yt-live' }
    ]
  },
  {
    entries: [
      { to: '/settings', label: t('App.Settings'), icon: 'yt-gear' },
      { to: '/about', label: t('About.About'), icon: 'circle-info' }
    ]
  }
])

const photo = computed(() => store.getters.getAccount.photo)

/** @param {string} path */
function isCurrent(path) {
  // The pages below an entry belong to it
  return route.path === path || route.path.startsWith(`${path}/`)
}

const showAllChannels = ref(false)
const panel = useTemplateRef('panel')

// The icons of the closed menu are at its top
watch(() => props.open, open => { if (!open) { panel.value.scrollTop = 0 } })

/** The channels of the account, or those saved on this computer */
const channels = computed(() => {
  if (signedIn.value) { return store.getters.getAccountChannels }

  return store.getters.getActiveProfile.subscriptions
    .map(({ id, name, thumbnail }) => ({ id, name, thumbnail: thumbnail?.replace(/=s\d+/, '=s48') }))
    .sort((a, b) => (a.name ?? '').localeCompare(b.name ?? '', locale.value))
})

const shownChannels = computed(() => showAllChannels.value ? channels.value : channels.value.slice(0, SHOWN_CHANNELS))
</script>

<style scoped src="./SideNavPanel.css" />
