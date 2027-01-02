/**
 * One MP4 file with picture and sound, for the player that TVs of LG and Samsung have for films from the home network. YouTube has the two
 * apart, in fragments. The file is never there as a whole: its size is known before, and each part is made when the TV asks for it (Relay.kt).
 * For another place in the video the TV gets a new file that begins there, so it does not have to find the place itself.
 */

const view = (data) => new DataView(data.buffer, data.byteOffset, data.byteLength)
const typeOf = (box) => String.fromCharCode(...box.subarray(4, 8))

/** @param {Uint8Array} data @param {number} [from] @returns {Uint8Array[]} the boxes in it, which share its memory */
function boxesIn(data, from = 0) {
  const boxes = []
  for (let at = from; at + 8 <= data.length;) {
    const size = view(data).getUint32(at)
    if (size < 8 || at + size > data.length) { throw new Error('Broken MP4 file') }
    boxes.push(data.subarray(at, at + size))
    at += size
  }
  return boxes
}

/** @param {Uint8Array} box @param {...string} path @returns {Uint8Array} */
function find(box, ...path) {
  const found = path.reduce((parent, type) => parent && boxesIn(parent, 8).find(child => typeOf(child) === type), box)
  if (!found) { throw new Error(`No ${path.join('/')} in the MP4 file`) }
  return found
}

/** @param {string} type @param {Uint8Array[]} children */
function makeBox(type, children) {
  const box = new Uint8Array(children.reduce((size, child) => size + child.length, 8))
  view(box).setUint32(0, box.length)
  box.set([...type].map(char => char.charCodeAt(0)), 4)
  let at = 8
  for (const child of children) {
    box.set(child, at)
    at += child.length
  }
  return box
}

/** @param {Uint8Array} box that begins with two times, which are longer in version 1 @param {number} gap between the scale and the duration */
function setDuration(box, gap, duration) {
  const at = 12 + (box[8] === 1 ? 16 : 8) + gap
  if (box[8] === 1) { view(box).setBigUint64(at, BigInt(duration)) } else { view(box).setUint32(at, duration) }
}
const timescaleOf = (box) => view(box).getUint32(box[8] === 1 ? 28 : 20)

/**
 * @param {Uint8Array} init the start of a file of YouTube
 * @param {number} id of the track in the new file
 * @param {number} duration of the new file in seconds
 */
function readHead(init, id, duration) {
  const boxes = boxesIn(init.slice())
  const moov = boxes.find(box => typeOf(box) === 'moov')
  const trak = find(moov, 'trak')
  const trex = find(moov, 'mvex', 'trex')
  const tkhd = find(trak, 'tkhd')
  const mdhd = find(trak, 'mdia', 'mdhd')
  const mvhd = find(moov, 'mvhd')
  view(tkhd).setUint32(tkhd[8] === 1 ? 28 : 20, id)
  view(trex).setUint32(12, id)
  setDuration(mvhd, 4, Math.round(duration * timescaleOf(mvhd)))
  setDuration(tkhd, 8, Math.round(duration * timescaleOf(mvhd)))
  setDuration(mdhd, 4, Math.round(duration * timescaleOf(mdhd)))
  return { ftyp: boxes.find(box => typeOf(box) === 'ftyp'), mvhd, trak, trex, track: { id, timescale: timescaleOf(mdhd), frame: view(trex).getUint32(20) } }
}

/** More than the sound with the voice ever needs (TvVoice.kt): 320 kbit/s, and the description of its frames */
const roomFor = ({ startTime, endTime }) => Math.ceil((endTime - startTime) * 41_000) + 4096

/**
 * @typedef {{ pieces: { startTime: number, endTime: number, startByte: number, endByte: number }[], init: Uint8Array | ArrayBuffer, original?: object }} Track as in relay.js
 * @param {Track} sound
 * @param {Track} picture
 * @param {number} position in seconds. The file begins with the piece of the picture that has it
 * @returns {{ start: number, head: Uint8Array, parts: { track: 0 | 1, number: number, size: number, id: number, timescale: number, frame: number }[] }}
 */
export function planFile(sound, picture, position) {
  const first = picture.pieces.findLast(({ startTime }) => startTime <= position) ?? picture.pieces[0]
  const start = first.startTime
  const end = Math.max(picture.pieces.at(-1).endTime, sound.pieces.at(-1).endTime)
  const heads = [readHead(new Uint8Array(sound.init), 2, end - start), readHead(new Uint8Array(picture.init), 1, end - start)]
  // The number of the next track is the last field
  view(heads[1].mvhd).setUint32(heads[1].mvhd.length - 4, 3)

  const head = [heads[1].ftyp, makeBox('moov', [heads[1].mvhd, heads[1].trak, heads[0].trak, makeBox('mvex', [heads[1].trex, heads[0].trex])])]
  const parts = [sound, picture].flatMap(({ pieces, original }, track) => pieces.flatMap((piece, number) => piece.endTime <= start + 0.001
    ? []
    : [{ track, number, time: piece.startTime, size: original ? roomFor(piece) : piece.endByte - piece.startByte + 1, ...heads[track].track }]))
  // In the order of time, the picture first
  parts.sort((a, b) => a.time - b.time || b.track - a.track)
  return { start, head: new Uint8Array(makeBox('file', head).subarray(8)), parts }
}

/**
 * @param {Uint8Array} data a piece of YouTube, or one with the voice
 * @param {ReturnType<typeof planFile>['parts'][number]} part
 * @param {number} start of the file in the video, in seconds
 * @returns {Uint8Array} of exactly the size that the plan names
 */
export function makePart(data, { id, timescale, frame, size }, start) {
  const room = size - data.length
  if (room < 0 || (room > 0 && room < 8)) { throw new Error(`A piece has ${data.length} bytes instead of ${size}`) }

  const part = new Uint8Array(size)
  part.set(data)
  for (const box of boxesIn(part.subarray(0, data.length))) {
    if (typeOf(box) === 'moof') { move(find(box, 'traf'), id, Math.round(start * timescale), frame) }
  }
  if (room > 0) {
    view(part).setUint32(data.length, room)
    part.set([0x66, 0x72, 0x65, 0x65], data.length + 4) // free
  }
  return part
}

/** The fragment begins earlier by `start`. What lies before the start of the file is left out: a piece of the sound can begin before the picture */
function move(traf, id, start, usualFrame) {
  const tfhd = find(traf, 'tfhd')
  const tfdt = find(traf, 'tfdt')
  const flags = view(tfhd).getUint32(8) & 0xFFFFFF
  // Places from the start of the file would be wrong in the new one
  if (flags & 1) { throw new Error('Unsupported MP4 file') }
  view(tfhd).setUint32(12, id)
  const frame = flags & 8 ? view(tfhd).getUint32(16 + (flags & 2 ? 4 : 0)) : usualFrame

  const isLong = tfdt[8] === 1
  let time = (isLong ? Number(view(tfdt).getBigUint64(12)) : view(tfdt).getUint32(12)) - start
  if (time < 0) { time += leaveOut(boxesIn(traf, 8).filter(box => typeOf(box) === 'trun'), -time, frame) }
  time = Math.max(time, 0)
  if (isLong) { view(tfdt).setBigUint64(12, BigInt(time)) } else { view(tfdt).setUint32(12, time) }
}

/** Only for sound, where each frame can be played alone @returns {number} how long that is what was left out */
function leaveOut(truns, wanted, usualFrame) {
  let left = 0
  for (const trun of truns) {
    const data = view(trun)
    const flags = data.getUint32(8) & 0xFFFFFF
    const count = data.getUint32(12)
    const fields = [0x100, 0x200, 0x400, 0x800].filter(flag => flags & flag)
    if (!(flags & 1) || !fields.includes(0x200)) { return left }
    const table = 20 + (flags & 4 ? 4 : 0)
    const row = fields.length * 4
    let out = 0
    let bytes = 0
    // An empty box fills the place of the rows that are gone, so nothing behind it moves. It needs 8 bytes
    while (out < count && (left < wanted || (out > 0 && out * row < 8))) {
      left += flags & 0x100 ? data.getUint32(table + out * row) : usualFrame
      bytes += data.getUint32(table + out * row + fields.indexOf(0x200) * 4)
      out++
    }
    if (out * row < 8) { continue }

    data.setUint32(12, count - out)
    data.setInt32(16, data.getInt32(16) + bytes)
    trun.copyWithin(table, table + out * row)
    const size = trun.length - out * row
    data.setUint32(0, size)
    data.setUint32(size, out * row)
    trun.set([0x66, 0x72, 0x65, 0x65], size + 4)
  }
  return left
}
