import assert from 'node:assert/strict'
import { test } from 'node:test'

const store = new Map()
globalThis.localStorage = { getItem: key => store.get(key) ?? null, setItem: (key, value) => store.set(key, value), removeItem: key => store.delete(key) }
const { changeOwnComment, dropOwnComment, getOwnComments, isOwnComment, keepOwnComment } = await import('../src/renderer/helpers/api/own-comments.js')

test('own comments are kept for each video, the newest first, without replies and twins', () => {
  const comment = id => ({ id, author: '@me', text: id })
  keepOwnComment('a', comment('1'), 5)
  keepOwnComment('a', comment('2'))
  keepOwnComment('a', comment('2.reply'))
  keepOwnComment('a', comment('1'))
  keepOwnComment('b', comment('3'))
  assert.deepEqual(getOwnComments('a').map(({ id }) => id), ['2', '1'])

  changeOwnComment('1', 'new')
  assert.deepEqual(getOwnComments('a')[1].text, 'new')
  dropOwnComment('2')
  assert.deepEqual(getOwnComments('a').map(({ id, sentAt }) => [id, sentAt]), [['1', 5]])
})

test('a comment is own by the name of the account, and only when signed in', () => {
  assert.equal(isOwnComment({ author: '@Me' }, { signedIn: true, handle: '@me' }), true)
  assert.equal(isOwnComment({ author: '' }, { signedIn: true, handle: '' }), false)
  assert.equal(isOwnComment({ author: '@me', isOwn: true }, { signedIn: false }), false)
})
