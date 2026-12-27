import assert from 'node:assert/strict'
import test from 'node:test'

import { decodeTranslation, encodeRequest, parseToken, sign, translate } from '../src/main/voice-over-api.js'

// The bytes come from a script that the live service answered on 2026-12-24
const REQUEST = '1a1c68747470733a2f2f796f7574752e62652f61697263417275766e4b6b28013100000000008091403801720272757801800102'

test('encodes and signs a request', async () => {
  const body = encodeRequest('aircAruvnKk', 1120, false)

  assert.equal(body.toString('hex'), REQUEST)
  assert.equal(await sign(body), 'c310fac29ae2a0dba4fda651a676c32d3010d2bf793de536d3b71173db6ac3d9')
  assert.equal(encodeRequest('aircAruvnKk', 1120, true).toString('hex'), REQUEST + '900101')
})

test('decodes a translation', () => {
  const answer = Buffer.from('0a1968747470733a2f2f6578616d706c652e636f6d2f612e6d703311d34d6210d87f91402005282c30003a093531323034383530324202656e', 'hex')

  assert.deepEqual(decodeTranslation(answer), {
    status: 5, url: 'https://example.com/a.mp3', remaining: 44, language: 'en', isLive: false
  })
})

test('drops a link without https and rejects a cut message', () => {
  assert.equal(decodeTranslation(Buffer.from('0a08687474703a2f2f61', 'hex')).url, null)
  assert.throws(() => decodeTranslation(Buffer.from('0a1968747470', 'hex')))
})

test('takes the ordinary voice when the live ones need an account', async () => {
  const session = Buffer.from('0a036b657910e807', 'hex') // key, 1000 seconds
  const needsAccount = Buffer.from('2007', 'hex')
  const ordinary = Buffer.from('0a0b68747470733a2f2f612f622001', 'hex') // https://a/b, finished
  const answers = [session, needsAccount, ordinary]

  const result = await translate(async () => new Response(answers.shift()), { videoId: 'aircAruvnKk', duration: 1120, isLive: true })

  assert.equal(result.url, 'https://a/b')
  assert.equal(result.needsAccount, true)
  assert.equal(result.isLater, false)
})

test('tells a token from a code', () => {
  const token = 'y0_AgAAAAA-example_token-0123456789abcdef'

  assert.equal(parseToken('1234567'), null)
  assert.equal(parseToken('abcdefgh12345678'), null)
  assert.deepEqual(parseToken(token), { token, expiresIn: 365 * 24 * 3600 })
  assert.deepEqual(
    parseToken(`https://oauth.yandex.ru/verification_code#access_token=${token}&token_type=bearer&expires_in=100`),
    { token, expiresIn: 100 }
  )
})
