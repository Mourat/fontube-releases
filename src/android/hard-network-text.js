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
      case 'failed': return t('App.No network settings found')
      case 'noList': return t('App.No list of network settings')
      default: return ''
    }
  })
}
