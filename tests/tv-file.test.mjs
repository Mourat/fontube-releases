import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'

import { makePart, planFile } from '../src/android/tv-file.js'

const view = (data) => new DataView(data.buffer, data.byteOffset, data.byteLength)
const typeOf = (box) => String.fromCharCode(...box.subarray(4, 8))
function boxesIn(data, from = 0) {
  const boxes = []
  for (let at = from; at < data.length; at += view(data).getUint32(at)) { boxes.push(data.subarray(at, at + view(data).getUint32(at))) }
  return boxes
}
const find = (box, ...path) => path.reduce((parent, type) => boxesIn(parent, 8).find(child => typeOf(child) === type), box)
const timeOf = (moof) => { const tfdt = find(moof, 'traf', 'tfdt'); return tfdt[8] === 1 ? Number(view(tfdt).getBigUint64(12)) : view(tfdt).getUint32(12) }

/** As the index of YouTube gives it: a fragment is a piece */
function readTrack(name, duration) {
  const data = new Uint8Array(readFileSync(new URL(`offline/media/${name}`, import.meta.url)))
  const pieces = []
  let init = 0
  let at = 0
  let scale = 0
  for (const box of boxesIn(data)) {
    if (typeOf(box) === 'moov') {
      init = at + box.length
      const mdhd = find(box, 'trak', 'mdia', 'mdhd')
      scale = view(mdhd).getUint32(mdhd[8] === 1 ? 28 : 20)
    }
    if (typeOf(box) === 'moof') { pieces.push({ startTime: timeOf(box) / scale, startByte: at }) }
    if (typeOf(box) === 'mdat') { pieces.at(-1).endByte = at + box.length - 1 }
    at += box.length
  }
  pieces.forEach((piece, i) => { piece.endTime = pieces[i + 1]?.startTime ?? duration })
  return { data, init: data.slice(0, init), pieces }
}

const sound = readTrack('sound.m4a', 60)
const picture = readTrack('wide.mp4', 60)
const make = (plan) => plan.parts.map(part => makePart([sound, picture][part.track].data.slice(...(({ startByte, endByte }) => [startByte, endByte + 1])([sound, picture][part.track].pieces[part.number])), part, plan.start))

test('a file for a TV has both tracks, and exactly the size that was told', () => {
  const plan = planFile(sound, picture, 0)
  const parts = make(plan)
  assert.equal(plan.start, 0)
  assert.equal(plan.parts.length, sound.pieces.length + picture.pieces.length)
  assert.deepEqual(parts.map(part => part.length), plan.parts.map(({ size }) => size))
  const moov = boxesIn(plan.head)[1]
  assert.deepEqual(boxesIn(moov, 8).map(typeOf), ['mvhd', 'trak', 'trak', 'mvex'])
  assert.deepEqual(boxesIn(moov, 8).slice(1, 3).map(trak => view(find(trak, 'tkhd')).getUint32(find(trak, 'tkhd')[8] === 1 ? 28 : 20)), [1, 2])
})

test('a file from the middle begins with both tracks at 0', () => {
  const plan = planFile(sound, picture, 33)
  const parts = make(plan)
  assert.ok(plan.start > 25 && plan.start <= 33)
  for (const track of [0, 1]) {
    const i = plan.parts.findIndex(part => part.track === track)
    const moof = boxesIn(parts[i]).find(box => typeOf(box) === 'moof')
    const time = timeOf(moof) / plan.parts[i].timescale
    assert.ok(time >= 0 && time < 0.05, `track ${track} begins at ${time}`)
    // The boxes still fill the fragment without a gap
    assert.equal(boxesIn(find(moof, 'traf'), 8).reduce((size, box) => size + box.length, 8), find(moof, 'traf').length)
  }
})

test('a piece with the voice is filled up, and one that is too large is refused', () => {
  const plan = planFile({ ...sound, original: sound }, picture, 0)
  const part = plan.parts.find(({ track }) => track === 0)
  const { startByte, endByte } = sound.pieces[0]
  const made = makePart(sound.data.slice(startByte, endByte + 1), part, 0)
  assert.equal(made.length, part.size)
  assert.equal(typeOf(boxesIn(made).at(-1)), 'free')
  assert.throws(() => makePart(new Uint8Array(part.size + 1), part, 0))
})
