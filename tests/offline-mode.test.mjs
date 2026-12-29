import assert from 'node:assert/strict'
import { test } from 'node:test'

import { chooseFormat, filesOf, findOrphans, isMusicTitle, mayLoad, nextItem, savedList, wantedSongs, withMark, withoutMark } from '../src/android/offline/rules.js'

const item = (kind, id, state) => ({ kind, id, state })

test('a video goes before the songs, and only one that waits', () => {
  const items = [item('video', 'a', 'done'), item('song', 'b', 'waiting'), item('video', 'c', 'failed'), item('video', 'd', 'waiting')]
  assert.equal(nextItem(items).id, 'd')
  assert.equal(nextItem(items.slice(0, 3)).id, 'b')
  assert.equal(nextItem([]), undefined)
})

test('files that nothing ready needs are found', () => {
  const [kept, broken] = [item('song', 'a', 'done'), item('song', 'b', 'waiting')]
  assert.deepEqual(findOrphans([...filesOf(kept), ...filesOf(broken)], [kept, broken]), filesOf(broken))
  // The same video is kept once as a video and once as a song
  assert.equal(filesOf(item('video', 'a')).some(file => filesOf(kept).includes(file)), false)
})

test('mobile internet only with the consent of the user', () => {
  assert.equal(mayLoad({ online: true, metered: false }, false), true)
  assert.equal(mayLoad({ online: true, metered: true }, false), false)
  assert.equal(mayLoad({ online: true, metered: true }, true), true)
  assert.equal(mayLoad({ online: false, metered: false }, true), false)
})

test('the quality is never above the wish, except when there is nothing else', () => {
  const wide = [1080, 720, 360].map(height => ({ height, width: height * 16 / 9 }))
  assert.equal(chooseFormat(wide, 720).height, 720)
  assert.equal(chooseFormat(wide, 480).height, 360)
  assert.equal(chooseFormat(wide, 144).height, 360)
  assert.equal(chooseFormat([{ width: 720, height: 1280 }], 720).height, 1280)
})

test('a song that two lists need is wanted once', () => {
  const songs = ['a', 'b'].map(videoId => ({ videoId }))
  assert.deepEqual([...wantedSongs([{ isOffline: true, songs }, { isOffline: true, songs: songs.slice(1) }, { isOffline: false, songs: [{ videoId: 'c' }] }]).keys()], ['a', 'b'])
})

test('the mark is put before the name and taken away', () => {
  assert.equal(withMark(' Дорога '), '♪ Дорога')
  assert.equal(isMusicTitle(withMark('x')), true)
  assert.equal(isMusicTitle('Music ♪'), false)
  assert.equal(withoutMark('♪Дорога'), 'Дорога')
  assert.equal(withoutMark('Видео'), 'Видео')
})

test('the list names both files with their places', () => {
  const list = savedList(60.5, [
    { mimeType: 'video/mp4; codecs="avc1.64001f"', bitrate: 1000.4, width: 1280, height: 720, frameRate: 30, init: '0-739', index: '740-1200', address: 'https://x/v.mp4' },
    { mimeType: 'audio/mp4; codecs="mp4a.40.2"', bitrate: 128000, init: '0-631', index: '632-900', address: 'https://x/s.mp4' }
  ])
  assert.match(list, /PT60\.5S/)
  assert.match(list, /codecs="avc1\.64001f" bandwidth="1000" width="1280"/)
  assert.match(list, /<BaseURL>https:\/\/x\/s\.mp4<\/BaseURL>\s*<SegmentBase indexRange="632-900"><Initialization range="0-631"\/>/)
})
