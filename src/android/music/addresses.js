import { shallowRef } from 'vue'

/** @param {{ browseId: string, params?: string }} page */
export const pageAddress = ({ browseId, params }) => ({ path: `/music/page/${browseId}`, query: params ? { params } : {} })

/** The menu of a song is open, see SongMenu.vue @type {import('vue').ShallowRef<import('./parse').Song | null>} */
export const songOfMenu = shallowRef(null)
