import assert from 'node:assert/strict'
import { test } from 'node:test'

import { Innertube } from 'youtubei.js'

import { searchParams } from '../src/renderer/helpers/api/search-params.js'

test('the filters of a search are the ones that YouTube.js sends', async () => {
  let sent
  const innertube = await Innertube.create({
    generate_session_locally: true,
    retrieve_player: false,
    retrieve_innertube_config: false,
    fetch: async (input, init) => {
      sent = JSON.parse(await new Request(input, init).text()).params
      return new Response('{}', { headers: { 'Content-Type': 'application/json' } })
    }
  })

  const all = [{}, { prioritize: 'relevance' }, { prioritize: 'popularity', time: 'week', type: 'playlist', duration: 'over_twenty_mins' }, { type: 'video', features: ['vr180', 'hd', 'live', '360', 'location', 'hdr', '4k', '3d', 'subtitles', 'creative_commons'] }]
  for (const filters of all) {
    await innertube.search('x', { ...filters, upload_date: filters.time }).catch(() => {})
    assert.equal(decodeURIComponent(searchParams(filters)), decodeURIComponent(sent), JSON.stringify(filters))
  }
})
