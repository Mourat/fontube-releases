/**
 * A made-up TV of LG (Dlna.kt) for a debug build in the emulator, where it is in the list as "Test LG (HD)" while this runs.
 * It loads the whole file from the phone, checks with ffmpeg that every picture and sound can be decoded, and then only counts the time.
 *
 *   node tests/offline/dlna-tv.mjs <serial of the emulator>
 *
 * Enter "stop" is the remote of the TV, "gone" switches it off, "refuse" makes it a TV that plays nothing. Needs `adb` and `ffmpeg`.
 */
import { execFile, execFileSync } from 'node:child_process'
import { createServer } from 'node:http'
import { createInterface } from 'node:readline'
import { promisify } from 'node:util'

/** What the TV got to hear, for a look at the voice-over */
const SOUND = '/tmp/fontube-tv.wav'
const PORT = 18010
const PLAYER = 'urn:schemas-upnp-org:service:AVTransport:1'
const VOLUME = 'urn:schemas-upnp-org:service:RenderingControl:1'
const service = (type, path) => `<service><serviceType>${type}</serviceType><controlURL>${path}</controlURL></service>`
const ABOUT = `<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><friendlyName>Test LG</friendlyName><manufacturer>LG Electronics</manufacturer><UDN>uuid:test-lg</UDN><serviceList>${service(VOLUME, '/sound')}${service(PLAYER, '/player')}</serviceList></device></root>`

const tv = { file: '', state: 'NO_MEDIA_PRESENT', position: 0, since: 0, duration: 0, volume: 12, refuses: false }
const now = () => Math.min(tv.position + (tv.state === 'PLAYING' ? (Date.now() - tv.since) / 1000 : 0), tv.duration)
const change = (state, position = now()) => Object.assign(tv, { position, since: Date.now(), state })
const time = (seconds) => [seconds / 3600, seconds / 60 % 60, seconds % 60].map(part => String(Math.floor(part)).padStart(2, '0')).join(':')
const unescape = (text) => text.replaceAll('&lt;', '<').replaceAll('&gt;', '>').replaceAll('&quot;', '"').replaceAll('&amp;', '&')

async function load() {
  const { file } = tv
  const url = new URL(file)
  execFileSync('adb', ['-s', process.argv[2], 'forward', `tcp:${PORT}`, `tcp:${url.port}`])
  url.host = `127.0.0.1:${PORT}`
  const started = Date.now()
  const head = await fetch(url, { method: 'HEAD' })
  const { stderr } = await promisify(execFile)('ffmpeg', ['-hide_banner', '-nostats', '-i', url.href, '-map', '0', '-stats', '-f', 'null', '-', '-map', '0:a', '-y', SOUND], { timeout: 120_000 }).catch(error => ({ stderr: String(error) }))
  console.log('TV decoded', Date.now() - started, 'ms', stderr.split('\n').filter(line => /Stream #0|error|invalid|Duration|frame=/i.test(line)).map(line => line.trim().split('\r').at(-1)).join('\n   '))
  // TVs ask for any place, and from anywhere to the end
  const whole = new Uint8Array(await (await fetch(url)).arrayBuffer())
  const size = Number(head.headers.get('content-length'))
  const [from, to] = [Math.round(size / 3), Math.round(size / 3) + 700_000]
  const part = await fetch(url, { headers: { Range: `bytes=${from}-${to}` } })
  const same = Buffer.compare(new Uint8Array(await part.arrayBuffer()), whole.subarray(from, to + 1)) === 0
  const behind = await fetch(url, { headers: { Range: `bytes=${size}-` } })
  const strange = await fetch(url.origin + '/other/1.mp4')
  console.log('TV file', size === whole.length, 'range', part.status, part.headers.get('content-range'), same, 'behind the end', behind.status, 'without the key', strange.status)
  if (tv.file === file && tv.state === 'TRANSITIONING') { change('PLAYING', 0) }
}

setInterval(() => { if (tv.state === 'PLAYING' && now() >= tv.duration) { change('STOPPED', 0) } }, 200)

const ACTIONS = {
  Stop: () => { change('STOPPED', 0) },
  SetAVTransportURI: (body) => {
    const about = unescape(/<CurrentURIMetaData>(.*?)<\/CurrentURIMetaData>/s.exec(body)[1])
    tv.file = unescape(/<CurrentURI>(.*?)<\/CurrentURI>/.exec(body)[1])
    tv.duration = /duration="(\d+):(\d+):(\d+)"/.exec(about).slice(1).reduce((sum, part) => sum * 60 + Number(part), 0)
    console.log('TV gets', about)
  },
  Play: () => {
    if (tv.state === 'PAUSED_PLAYBACK') { change('PLAYING') } else if (!tv.refuses) { change('TRANSITIONING', 0); load().catch(console.error) }
  },
  Pause: () => { change('PAUSED_PLAYBACK') },
  GetTransportInfo: () => `<CurrentTransportState>${tv.state}</CurrentTransportState>`,
  GetPositionInfo: () => `<TrackDuration>${time(tv.duration)}</TrackDuration><RelTime>${time(now())}</RelTime>`,
  GetVolume: () => `<CurrentVolume>${tv.volume}</CurrentVolume>`,
  SetVolume: (body) => { tv.volume = Number(/<DesiredVolume>(\d+)/.exec(body)[1]) }
}

const server = createServer(async (request, response) => {
  if (request.method === 'GET') {
    response.writeHead(request.url === '/tv.xml' ? 200 : 404, { 'Content-Type': 'text/xml' }).end(ABOUT)
    return
  }
  let body = ''
  for await (const part of request) { body += part }
  const name = /#(\w+)"$/.exec(request.headers.soapaction)?.[1]
  if (!name?.startsWith('Get')) { console.log('TV hears', name, tv.state, time(now())) }
  const answer = ACTIONS[name]?.(body) ?? ''
  response.writeHead(name in ACTIONS ? 200 : 500, { 'Content-Type': 'text/xml' })
    .end(`<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${name}Response xmlns:u="${PLAYER}">${answer}</u:${name}Response></s:Body></s:Envelope>`)
}).listen(8010, '127.0.0.1', () => console.log('TV is on'))

createInterface({ input: process.stdin }).on('line', (line) => {
  if (line === 'stop') { change('STOPPED', 0) }
  if (line === 'refuse') { tv.refuses = !tv.refuses }
  if (line === 'gone') { server.close(); server.closeAllConnections(); process.exit() }
})
