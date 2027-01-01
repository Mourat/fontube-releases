<template>
  <template v-if="hardNetwork.possible">
    <FtToggleSwitch
      :label="t('App.Difficult networks')"
      :default-value="hardNetwork.on"
      :tooltip="t('App.Difficult networks hint')"
      @change="switchHardNetwork"
    />
    <template v-if="hardNetwork.on">
      <p
        class="state"
        role="status"
      >
        {{ stateText }}
      </p>
      <FtFlexBox v-if="hardNetwork.state !== 'tuning'">
        <FtButton
          :label="t('App.Look for settings again')"
          @click="tuneAgain"
        />
        <FtButton
          :label="t('App.Send network report')"
          @click="report"
        />
      </FtFlexBox>
    </template>
  </template>
</template>

<script setup>
import FtButton from '../renderer/components/FtButton/FtButton.vue'
import FtFlexBox from '../renderer/components/ft-flex-box/ft-flex-box.vue'
import FtToggleSwitch from '../renderer/components/FtToggleSwitch/FtToggleSwitch.vue'
import { useI18n } from 'vue-i18n'
import { hardNetwork, sendReport, switchHardNetwork, tuneAgain } from './hard-network'
import { useStateText } from './hard-network-text'
import { showToast } from '../renderer/helpers/utils'

const { t } = useI18n()
const stateText = useStateText()

function report() {
  // It waits for servers that may not answer
  showToast(t('App.Preparing network report'))
  sendReport()
}
</script>

<style scoped>
.state {
  margin-block: 0 8px;
}
</style>
