<template>
  <FtSettingsSection :title="$t('YouDesk.Yandex voice-over')">
    <VoiceOverSettings />
  </FtSettingsSection>
</template>

<script setup>
import FtSettingsSection from '../FtSettingsSection/FtSettingsSection.vue'
import VoiceOverSettings from './VoiceOverSettings.vue'
</script>
