<template>
  <FtPrompt
    v-if="hardNetwork.offered && (wasAccepted || !hardNetwork.on)"
    :label="wasAccepted ? stateText : t('App.YouTube does not answer')"
    :option-names="wasAccepted ? [t('Close')] : [t('Yes'), t('No')]"
    :option-values="wasAccepted ? ['close'] : ['yes', 'close']"
    @click="answer"
  />
</template>

<script setup>
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import FtPrompt from '../renderer/components/FtPrompt/FtPrompt.vue'
import { showToast } from '../renderer/helpers/utils'
import { hardNetwork, switchHardNetwork } from './hard-network'
import { useStateText } from './hard-network-text'
import { pageRoute } from './navigation'

const { t } = useI18n()
const stateText = useStateText()
const wasAccepted = ref(false)

/** @param {'yes' | 'close' | null} option */
function answer(option) {
  if (option === 'yes') {
    wasAccepted.value = true
    switchHardNetwork(true)
  } else {
    hardNetwork.offered = false
  }
}

watch(() => hardNetwork.state, (state, before) => {
  if (wasAccepted.value && hardNetwork.offered) {
    // What the page could not load comes now
    if (state === 'ready') { window.location.reload() }
  } else if ((state === 'tuning' || before === 'tuning') && state && !pageRoute.path.startsWith('/settings')) {
    // The settings show it themselves
    showToast(stateText.value, 5000)
  }
})
</script>
