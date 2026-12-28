<template>
  <div class="signIn">
    <h1>{{ $t('YouDesk.Sign in title') }}</h1>
    <div class="columns">
      <ol class="steps">
        <li>
          {{ steps[0] }}
          <a
            class="address"
            :href="url"
          >{{ url.replace(/^https:\/\/(www\.)?/, '') }}</a>
        </li>
        <li>
          {{ steps[1] }}
          <template v-if="error">
            <p
              class="error"
              role="alert"
            >
              {{ error }}
            </p>
            <button
              class="filledButton"
              type="button"
              @click="start"
            >
              {{ $t('YouDesk.New code') }}
            </button>
          </template>
          <strong
            v-else
            class="code"
            aria-live="polite"
          >{{ code || '···' }}</strong>
          <span
            v-if="isSlow"
            class="error"
            role="alert"
          >{{ $t('YouDesk.Sign in slow') }}</span>
        </li>
        <li>{{ steps[2] }}</li>
      </ol>
      <img
        class="qrCode"
        :src="qrCode"
        :alt="url"
      >
    </div>
    <div
      v-if="!error"
      class="buttons"
    >
      <a
        class="filledButton"
        :href="url"
        @click="copyCode"
      >{{ $t('YouDesk.Open sign in page') }}</a>
      <button
        class="tonalButton"
        type="button"
        :disabled="!code"
        @click="copyCode"
      >
        {{ $t('YouDesk.Copy code') }}
      </button>
    </div>
    <p class="note">
      {{ $t('YouDesk.Sign in note') }}
    </p>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'

import store from '../../store/index'

import qrCode from '../../assets/img/google-device-qr.svg'
import { copyToClipboard } from '../../helpers/utils'

const { t, tm, rt } = useI18n()
const router = useRouter()

/** The same address is in the QR code */
const url = 'https://www.google.com/device'
const code = ref('')
const error = ref('')
/** No code for ten seconds: the connection to YouTube is bad or closed */
const isSlow = ref(false)

const steps = computed(() => tm('YouDesk.Sign in steps').map(step => rt(step)))
const account = computed(() => store.getters.getAccount)

watch(account, ({ signedIn, error: reason }) => {
  if (signedIn) {
    router.replace('/home')
  } else if (reason) {
    error.value = {
      denied: t('YouDesk.Sign in denied'),
      expired: t('YouDesk.Sign in expired')
    }[reason] ?? t('YouDesk.Sign in failed')
  }
})

onMounted(start)
onBeforeUnmount(() => window.ftElectron.cancelSignIn())

async function start() {
  error.value = ''
  code.value = ''
  const timer = setTimeout(() => { isSlow.value = true }, 10_000)

  try {
    ({ code: code.value } = await window.ftElectron.startSignIn())
  } catch (reason) {
    console.error(reason)
    error.value = t('YouDesk.No sign in code')
  } finally {
    clearTimeout(timer)
    isSlow.value = false
  }
}

function copyCode() {
  if (code.value) { copyToClipboard(code.value, { messageOnSuccess: t('YouDesk.Copied') }) }
}
</script>

<style scoped src="./SignIn.css" />
