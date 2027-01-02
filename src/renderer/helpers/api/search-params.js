/** The filters of a search in the form that YouTube wants, for the search with the account */

import { bytes, encode, number } from './protobuf.js'

const VALUES = {
  prioritize: { relevance: 0, popularity: 3 },
  time: { today: 2, week: 3, month: 4, year: 5 },
  type: { video: 1, channel: 2, playlist: 3, movie: 4, shorts: 9 },
  duration: { over_twenty_mins: 2, under_three_mins: 4, three_to_twenty_mins: 5 },
  features: { hd: 4, subtitles: 5, creative_commons: 6, '3d': 7, live: 8, purchased: 9, '4k': 14, 360: 15, location: 23, hdr: 25, vr180: 26 }
}

/** @param {{prioritize?: string, time?: string, type?: string, duration?: string, features?: string[]}} [filters] as YouTube.js names them */
export function searchParams(filters = {}) {
  const value = name => VALUES[name][filters[name]]
  const fields = [['time', 1], ['type', 2], ['duration', 3]].flatMap(([name, field]) => value(name) ? number(field, value(name)) : [])
  const features = (filters.features ?? []).map(name => VALUES.features[name]).filter(Boolean).sort((a, b) => a - b).flatMap(field => number(field, 1))

  return encode(filters.prioritize ? number(1, value('prioritize')) : [], bytes(2, [...fields, ...features]))
}
