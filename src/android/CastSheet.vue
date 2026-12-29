<template>
  <FtPrompt
    v-if="isCastOpen"
    :label="cast.tv ?? $t('YouDesk.Choose TV')"
    @click="isCastOpen = false"
  >
    <div class="castSheet">
      <template v-if="cast.tv !== null">
        <label v-if="cast.volume >= 0">
          {{ $t('YouDesk.TV volume') }}
          <input
            type="range"
            min="0"
            max="100"
            :value="cast.volume"
            @change="setTvVolume(Number($event.target.value))"
          >
        </label>
        <p v-if="cast.relay">
          {{ $t('YouDesk.Through the phone note') }}
        </p>
        <button
          class="castAction"
          type="button"
          @click="stop"
        >
          {{ $t('YouDesk.Stop casting') }}
        </button>
      </template>
      <template v-else>
        <button
          v-for="tv in tvs"
          :key="tv.id"
          class="castTv"
          type="button"
          :disabled="connecting !== null"
          @click="connect(tv.id)"
        >
          <FontAwesomeIcon :icon="['fas', 'yt-tv']" />
          <span>
            {{ tv.name }}
            <small v-if="connecting === tv.id || tv.isGoogle">{{ connecting === tv.id ? $t('YouDesk.TV connecting') : $t('YouDesk.Through the phone') }}</small>
          </span>
        </button>
        <p
          v-if="isSearching || tvs.length === 0"
          role="status"
        >
          {{ isSearching ? $t('YouDesk.Searching TVs') : $t('YouDesk.No TVs') }}
        </p>
        <form @submit.prevent="link">
          <input
            v-model="code"
            type="text"
            inputmode="numeric"
            autocomplete="off"
            :placeholder="$t('YouDesk.TV code')"
            :aria-label="$t('YouDesk.TV code')"
          >
          <button
            class="castAction"
            type="submit"
            :disabled="digits.length < 8 || connecting !== null"
          >
            {{ connecting === 'code' ? $t('YouDesk.TV connecting') : $t('YouDesk.Connect TV') }}
          </button>
        </form>
        <p>{{ $t('YouDesk.TV code hint') }}</p>
      </template>
      <p
        v-if="error"
        class="castError"
        role="alert"
      >
        {{ error }}
      </p>
    </div>
  </FtPrompt>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import FtPrompt from '../renderer/components/FtPrompt/FtPrompt.vue'

import { ask } from './bridge'
import { cast, connectTv, disconnectTv, isCastOpen, setTvVolume, tvs } from './cast'

const { t } = useI18n()
const isSearching = ref(false)
/** Id of a TV, or "code" @type {import('vue').Ref<string | null>} */
const connecting = ref(null)
const code = ref('')
const digits = computed(() => code.value.replaceAll(/\D/g, ''))
const error = ref('')

watch(isCastOpen, async (isOpen) => {
  error.value = code.value = ''
  if (!isOpen || cast.tv !== null || isSearching.value) { return }

  isSearching.value = true
  try {
    await ask('castFind')
  } catch (error) {
    console.error('The search for TVs failed', error)
  } finally {
    isSearching.value = false
  }
})

async function connect(id) {
  error.value = ''
  connecting.value = id
  try {
    await connectTv(id)
    isCastOpen.value = false
  } catch (reason) {
    console.error('The TV did not connect', reason)
    error.value = tvs.value.find(tv => tv.id === id)?.isGoogle ? t('YouDesk.TV with Google Cast does not answer') : t('YouDesk.TV does not answer')
  } finally {
    connecting.value = null
  }
}

async function link() {
  error.value = ''
  connecting.value = 'code'
  let id
  try {
    id = await ask('castLink', { code: digits.value })
  } catch (reason) {
    console.error('The code of the TV does not work', reason)
    error.value = t('YouDesk.TV code wrong')
    connecting.value = null
    return
  }
  await connect(id)
}

function stop() {
  disconnectTv()
  isCastOpen.value = false
}
</script>
