<template>
  <div class="voiceOverSettings">
    <label
      v-for="{ value, label } in modes"
      :key="value"
      class="mode"
    >
      <input
        type="radio"
        :name="id"
        :value="value"
        :checked="value === mode"
        @change="mode = value"
      >
      {{ label }}
    </label>
    <label
      v-for="{ label, value, update } in volumes"
      :key="update"
      class="volume"
    >
      <span>{{ label }}</span>
      <span>{{ `${value}%` }}</span>
      <input
        type="range"
        min="0"
        max="100"
        step="5"
        :value="value"
        @input="store.dispatch(update, Number($event.target.value))"
      >
    </label>
    <div class="account">
      <template v-if="account.signedIn">
        <span>{{ $t('YouDesk.Yandex account') }}</span>
        <bdi>{{ account.login }}</bdi>
        <button
          class="tonalButton"
          type="button"
          :data-settings-search-label="$t('YouDesk.Yandex account')"
          @click="signOut"
        >
          {{ $t('YouDesk.Sign out') }}
        </button>
      </template>
      <template v-else-if="!isSigningIn">
        <span class="hint">{{ $t('YouDesk.Yandex account hint') }}</span>
        <button
          class="tonalButton"
          type="button"
          :data-settings-search-label="$t('YouDesk.Yandex account')"
          @click="signIn"
        >
          {{ $t('YouDesk.Yandex sign in') }}
        </button>
      </template>
      <template v-else>
        <form
          class="codeForm"
          @submit.prevent="sendCode"
        >
          <label :for="`${id}-code`">{{ $t('YouDesk.Yandex code hint') }}</label>
          <input
            :id="`${id}-code`"
            v-model.trim="code"
            class="code"
            type="text"
            autocomplete="off"
            required
          >
          <button
            class="filledButton"
            type="submit"
          >
            {{ $t('YouDesk.Sign in') }}
          </button>
        </form>
        <details class="refused">
          <summary>{{ $t('YouDesk.Yandex refused.Question') }}</summary>
          <p>{{ $t('YouDesk.Yandex refused.Account') }}</p>
          <button
            class="tonalButton"
            type="button"
            @click="openSignIn()"
          >
            {{ $t('YouDesk.Yandex refused.Again') }}
          </button>
          <p>{{ $t('YouDesk.Yandex refused.Own app') }}</p>
          <button
            class="tonalButton"
            type="button"
            @click="createApp"
          >
            {{ $t('YouDesk.Yandex refused.Create button') }}
          </button>
          <form
            class="codeForm"
            @submit.prevent="openSignIn(ownClientId)"
          >
            <label :for="`${id}-client`">{{ $t('YouDesk.Yandex refused.Client id') }}</label>
            <input
              :id="`${id}-client`"
              v-model.trim="ownClientId"
              class="code"
              type="text"
              autocomplete="off"
              pattern="[0-9a-f]{32}"
              required
            >
            <button
              class="tonalButton"
              type="submit"
            >
              {{ $t('YouDesk.Yandex refused.Get token') }}
            </button>
          </form>
        </details>
      </template>
      <span
        v-if="error"
        class="error"
        role="alert"
      >{{ error }}</span>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, useId } from 'vue'
import { useI18n } from 'vue-i18n'

import store from '../../store/index'

import { copyToClipboard, openExternalLink } from '../../helpers/utils'

const REDIRECT_URI = 'https://oauth.yandex.ru/verification_code'

const { t } = useI18n()
const id = useId()

/**
 * Of the open video. The settings page has no video, so it does not show the choice
 * @type {import('vue').ModelRef<'off' | 'yandex' | 'live' | undefined>}
 */
const mode = defineModel({ type: String, default: undefined })

const modes = computed(() => mode.value === undefined
  ? []
  : [
      { value: 'off', label: t('YouDesk.Original sound') },
      { value: 'yandex', label: t('YouDesk.Yandex translation') },
      { value: 'live', label: t('YouDesk.Yandex live voices') }
    ])

const volumes = computed(() => [
  { label: t('YouDesk.Original volume'), value: store.getters.getVoiceOverOriginalVolume, update: 'updateVoiceOverOriginalVolume' },
  { label: t('YouDesk.Voice volume'), value: store.getters.getVoiceOverVolume, update: 'updateVoiceOverVolume' }
])

const account = ref({ signedIn: false, login: '' })
const isSigningIn = ref(false)
const code = ref('')
const ownClientId = ref('')
const error = ref('')

async function loadAccount() {
  account.value = await window.ftElectron.getYandexAccount()
}

onMounted(loadAccount)

async function signIn() {
  error.value = ''
  code.value = ''
  isSigningIn.value = true
  await openSignIn()
}

async function createApp() {
  await copyToClipboard(REDIRECT_URI)
  openExternalLink('https://oauth.yandex.ru/client/new/id/')
}

/** @param {string} [clientId] without it: the app of voice-over-translation */
async function openSignIn(clientId) {
  error.value = ''
  await window.ftElectron.startYandexSignIn(clientId)
}

async function sendCode() {
  error.value = ''
  try {
    if (!await window.ftElectron.finishYandexSignIn(code.value)) {
      error.value = t('YouDesk.Yandex wrong code')
      return
    }
    isSigningIn.value = false
    await loadAccount()
  } catch (reason) {
    console.error(reason)
    error.value = t('YouDesk.Sign in failed')
  }
}

async function signOut() {
  await window.ftElectron.signOutOfYandex()
  await loadAccount()
}
</script>

<style scoped src="./VoiceOverSettings.css" />
