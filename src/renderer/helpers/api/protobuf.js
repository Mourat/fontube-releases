/** Small protobufs, the form of YouTube's parameters and tokens. shortcut: numbers up to 127, lengths up to 16383 */

const size = (value) => value < 128 ? [value] : [value & 127 | 128, value >> 7]

export const number = (field, value) => [...size(field << 3), value]
export const bytes = (field, content) => [...size(field << 3 | 2), ...size(content.length), ...content]
export const string = (field, text) => bytes(field, [...new TextEncoder().encode(text)])

export function encode(...fields) {
  return encodeURIComponent(btoa(String.fromCharCode(...fields.flat())))
}
