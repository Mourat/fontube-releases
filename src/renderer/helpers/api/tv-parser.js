/**
 * Reads the pages of YouTube's TV app. They come as "tiles": a picture, a title and lines of text.
 * This file has no imports, so that the tests can use it without a build.
 */

/**
 * @typedef {object} TvVideo
 * @property {'video'} type
 * @property {boolean} isShort
 * @property {string} videoId
 * @property {string} title
 * @property {string} author
 * @property {string | undefined} authorId
 * @property {number | undefined} viewCount
 * @property {string | undefined} publishedText
 * @property {number | ''} lengthSeconds
 * @property {boolean} liveNow
 * @property {boolean} isUpcoming
 * @property {number | undefined} percentWatched
 */

/**
 * @typedef {object} TvPage
 * @property {TvVideo[]} videos
 * @property {{type: 'playlist', playlistId: string, title: string, thumbnail: string, channelName: string, videoCount: number | undefined}[]} playlists
 * @property {{id: string, name: string, thumbnail: string}[]} channels
 * @property {string | null} continuation
 */

/** @returns {TvPage} */
export function parseTvPage(data) {
  const tiles = findAll(data, 'tileRenderer')

  return {
    videos: uniqueBy(tiles.map(parseVideo).filter(Boolean), 'videoId'),
    playlists: uniqueBy(tiles.map(parsePlaylist).filter(Boolean), 'playlistId'),
    channels: uniqueBy(findAll(data, 'tabRenderer').map(parseChannelTab).filter(Boolean), 'id'),
    continuation: findContinuation(data)
  }
}

/**
 * Videos, playlists and channels in the order of YouTube. Below the results stand rows that do not belong to them,
 * so a row counts only until there are enough
 * @returns {{results: object[], continuation: string | null}}
 */
export function parseTvSearch(data) {
  const shelves = findAll(data, 'shelfRenderer')
  const results = []
  let row = data
  for (row of shelves.length > 0 ? shelves : [data]) {
    results.push(...findAll(row, 'tileRenderer').map(tile => parsePlaylist(tile) ?? parseChannel(tile) ?? parseVideo(tile)).filter(Boolean))
    if (results.length >= 10) { break }
  }
  return { results: uniqueBy(results.map(result => ({ key: result.videoId ?? result.playlistId ?? result.id, result })), 'key').map(({ result }) => result), continuation: findToken(row, false) }
}

/** What stands beside the videos of a playlist */
export function parsePlaylistInfo(data) {
  const info = findAll(data, 'entityMetadataRenderer')[0]
  const count = findAll(info?.bylines, 'text').map(text => getText(text).match(/^([\d,]+) videos?$/)).find(Boolean)

  return {
    title: getText(info?.title),
    thumbnail: info?.thumbnail?.thumbnails?.at(-1)?.url ?? '',
    videoCount: count ? Number(count[1].replaceAll(',', '')) : undefined
  }
}

/** @returns {'LIKE' | 'DISLIKE' | 'INDIFFERENT' | undefined} */
export function parseLikeStatus(data) {
  // The other places hold what a press of a button would set
  return findAll(data, 'likeButtonRenderer')[0]?.likeStatus
}

/** @returns {string | undefined} from the menu of an open short */
export function parseNotInterested(data) {
  const item = findAll(data, 'compactLinkRenderer').find(({ icon }) => icon?.iconType === 'NOT_INTERESTED')
  return findAll(item, 'feedbackToken')[0]
}

/**
 * What the menus of the tiles offer, in English as the app asks for it
 * @returns {{videoId: string, notInterested: string | undefined, channel: string | undefined}[]}
 */
export function parseFeedbackTokens(data) {
  return findAll(data, 'tileRenderer').flatMap((tile) => {
    const videoId = (tile.onSelectCommand?.reelWatchEndpoint ?? tile.onSelectCommand?.watchEndpoint)?.videoId
    const items = findAll([tile.menu, tile.onLongPressCommand], 'menuServiceItemRenderer')
    const getToken = (name) => findAll(items.find(({ text }) => getText(text) === name), 'feedbackToken')[0]
    const notInterested = getToken('Not interested')
    const channel = getToken("Don't recommend channel")
    return videoId && (notInterested || channel) ? [{ videoId, notInterested, channel }] : []
  })
}

/** @returns {{playlistId: string, title: string, added: boolean}[]} */
export function parseAddToPlaylist(data) {
  return findAll(data, 'playlistAddToOptionRenderer')
    .map(({ playlistId, title, containsSelectedVideos }) => ({ playlistId, title: getText(title), added: containsSelectedVideos === 'ALL' }))
    .filter(({ playlistId }) => playlistId)
}

function parseVideo(tile) {
  const command = tile.onSelectCommand ?? {}
  const reel = command.reelWatchEndpoint
  const videoId = (reel ?? command.watchEndpoint)?.videoId
  if (!videoId) { return null }

  const metadata = tile.metadata?.tileMetadataRenderer
  // The music page has a few tiles without any text
  if (!getText(metadata?.title)) { return null }

  const lines = (metadata?.lines ?? []).map(line => {
    return (line.lineRenderer?.items ?? []).map(item => getLine(item.lineItemRenderer?.text)).filter(Boolean)
  })
  const texts = lines.flat()
  const overlays = tile.header?.tileHeaderRenderer?.thumbnailOverlays ?? []
  const status = overlays.map(overlay => overlay.thumbnailOverlayTimeStatusRenderer).find(Boolean)
  // Without the author, shorts have only the views there
  const author = texts[0] && !/ (?:views?|watching)$/.test(texts[0]) ? texts[0] : ''

  return {
    type: 'video',
    isShort: Boolean(reel) || status?.style === 'SHORTS' || tile.style === 'TILE_STYLE_YTLR_SHORTS',
    videoId,
    title: getText(metadata?.title),
    author,
    authorId: findAll([tile.menu, tile.onLongPressCommand], 'browseId').find(id => id.startsWith('UC')),
    viewCount: parseCount(texts.slice(author ? 1 : 0).find(isViews)),
    publishedText: texts.find(text => / ago$/.test(text)),
    lengthSeconds: status?.style === 'DEFAULT' ? parseLength(getText(status.text)) : '',
    liveNow: status?.style === 'LIVE',
    isUpcoming: status?.style === 'UPCOMING',
    percentWatched: overlays.map(overlay => overlay.thumbnailOverlayResumePlaybackRenderer?.percentDurationWatched).find(Boolean)
  }
}

function parsePlaylist(tile) {
  const command = tile.onSelectCommand ?? {}
  const browseId = command.browseEndpoint?.browseId
  const playlistId = tile.contentType === 'TILE_CONTENT_TYPE_PLAYLIST' || browseId?.startsWith('VL')
    ? browseId?.replace(/^VL/, '') ?? command.watchPlaylistEndpoint?.playlistId ?? command.watchEndpoint?.playlistId
    : undefined
  if (!playlistId) { return null }

  const metadata = tile.metadata?.tileMetadataRenderer
  const header = tile.header?.tileHeaderRenderer
  const texts = (metadata?.lines ?? []).flatMap(line => {
    return (line.lineRenderer?.items ?? []).map(item => getText(item.lineItemRenderer?.text).trim()).filter(Boolean)
  })
  const badge = header?.thumbnailOverlays?.map(overlay => overlay.thumbnailOverlayTimeStatusRenderer?.text).find(Boolean)
  const count = [getText(badge), ...texts].map(text => text.match(/([\d,]+)\s*(?:video|song|episode|$)/)).find(Boolean)

  return {
    type: 'playlist',
    playlistId,
    title: getText(metadata?.title),
    thumbnail: header?.thumbnail?.thumbnails?.at(-1)?.url ?? '',
    channelName: texts.find(text => !/\d+ (?:video|song|episode)/.test(text)) ?? '',
    videoCount: count ? Number(count[1].replaceAll(',', '')) : undefined
  }
}

function parseChannel(tile) {
  const id = tile.onSelectCommand?.browseEndpoint?.browseId
  if (!id?.startsWith('UC')) { return null }

  const texts = findAll(tile.metadata?.tileMetadataRenderer?.lines, 'text').map(text => getText(text).trim())
  return {
    type: 'channel',
    id,
    name: getText(tile.metadata?.tileMetadataRenderer?.title),
    thumbnail: (tile.header?.tileHeaderRenderer?.thumbnail?.thumbnails?.at(-1)?.url ?? '').replace(/^\/\//, 'https://'),
    handle: texts.find(text => text.startsWith('@')) ?? null,
    subscribers: parseCount(texts.find(text => / subscribers?$/.test(text))) ?? null
  }
}

/** The subscriptions page has a tab for every channel */
function parseChannelTab(tab) {
  const id = tab.endpoint?.browseEndpoint?.browseId
  return id?.startsWith('UC')
    ? { id, name: getText(tab.title), thumbnail: tab.thumbnail?.thumbnails?.at(-1)?.url ?? '' }
    : null
}

/** The page itself comes before its shelves, as their next part would only extend one row */
function findContinuation(data) {
  return findToken(data, true) ?? findToken(data, false)
}

function findToken(object, skipShelves) {
  /** Level by level, the token of the page is above those of its parts */
  let level = [object]
  while (level.length > 0) {
    const next = []
    for (const value of level) {
      const token = value.continuations?.[0]?.nextContinuationData?.continuation
      if (token) { return token }

      for (const [key, child] of Object.entries(value)) {
        if (child !== null && typeof child === 'object' && !(skipShelves && key === 'shelfRenderer')) { next.push(child) }
      }
    }
    level = next
  }
  return null
}

export function findAll(object, key) {
  if (object === null || typeof object !== 'object') { return [] }
  return Object.entries(object).flatMap(([name, value]) => name === key ? [value] : findAll(value, key))
}

function uniqueBy(items, key) {
  return [...new Map(items.map(item => [item[key], item])).values()]
}

function getText(text) {
  if (typeof text === 'string') { return text }
  return text?.simpleText ?? text?.runs?.map(run => run.text).join('') ?? ''
}

/** In other languages than English the views are only a number, "views" is said to screen readers. In English they hear "358 thousand views" */
function getLine(text) {
  const shown = getText(text).trim().replace(/^watching: ?(.+)/, '$1 watching')
  const spoken = text?.accessibility?.accessibilityData?.label ?? ''
  return / views$/.test(spoken) && !/ views$/.test(shown) ? spoken : shown
}

function isViews(text) {
  return /^(?:no|[\d.,]+[KMB]?)(?: views?| watching| waiting)?$/i.test(text)
}

/** @param {string | undefined} text for example "1.2M views" */
function parseCount(text) {
  const match = text?.match(/^([\d.,]+)([KMB])?/)
  return match
    ? Math.round(Number(match[1].replaceAll(',', '')) * ({ K: 1e3, M: 1e6, B: 1e9 }[match[2]] ?? 1))
    : undefined
}

/** @param {string} text for example "1:02:03" */
function parseLength(text) {
  return /^[\d:]+$/.test(text)
    ? text.split(':').reduce((seconds, part) => seconds * 60 + Number(part), 0)
    : ''
}
