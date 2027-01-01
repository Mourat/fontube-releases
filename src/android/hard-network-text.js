import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { hardNetwork } from './hard-network'

export function useStateText() {
  const { t } = useI18n()
  return computed(() => {
    const { state, done, total } = hardNetwork
    switch (state) {
      case 'tuning': return total ? t('App.Looking for network settings', { done, total }) : t('App.Looking for network settings first')
      case 'ready': return t('App.Network settings found')
      case 'partly': return t('App.Some network settings found')
      case 'failed': return t('App.No network settings found')
      default: return ''
    }
  })
}
