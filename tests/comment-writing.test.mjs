import assert from 'node:assert/strict'
import { test } from 'node:test'

import { checkDone, commentRequest, deleteRequest, editRequest, parseCreated, replyRequest } from '../src/renderer/helpers/api/comment-writing.js'

const VIDEO = 'dQw4w9WgXcQ'
const COMMENT = 'UgzABCDEFGHIJKLMNOPQ4AaABAg'
const decode = params => Buffer.from(decodeURIComponent(params), 'base64').toString('latin1')

test('the parameters have the layout of the web page', () => {
  assert.equal(decode(commentRequest(VIDEO, 'x').createCommentParams), `\x12\x0b${VIDEO}\x2a\x00\x50\x07`)
  assert.equal(decode(replyRequest(VIDEO, COMMENT, 'x').createReplyParams), `\x12\x0b${VIDEO}\x22\x1b${COMMENT}\x2a\x02\x08\x00\x50\x07`)
  assert.equal(decode(deleteRequest(VIDEO, COMMENT).actions[0]), `\x08\x06\x10\x02\x1a\x1b${COMMENT}\x2a\x0b${VIDEO}`)
})

test('the new comment is found next to empty ones', () => {
  const answer = {
    actionResult: { status: 'STATUS_SUCCEEDED' },
    actions: [{ a: { commentRenderer: { trackingParams: 'x' } } }, {
      b: { commentRenderer: { commentId: COMMENT, authorText: { simpleText: '@me' }, authorThumbnail: { thumbnails: [{ url: 's' }, { url: 'l' }] } } }
    }]
  }
  assert.deepEqual(parseCreated(answer), { id: COMMENT, author: '@me', authorId: '', authorThumb: 'l', editParams: undefined })
  assert.equal(parseCreated({ actionResult: { status: 'STATUS_SUCCEEDED' } }), null)
})

test('a refusal gives the reason of YouTube', () => {
  const refused = { actionResult: { status: 'STATUS_FAILED', feedbackText: { runs: [{ text: 'Comment ' }, { text: 'failed' }] } } }
  assert.throws(() => parseCreated(refused), /^Error: Comment failed$/)
  assert.throws(() => parseCreated({}), /No comment/)
  assert.throws(() => checkDone(refused), /Comment failed/)
  assert.throws(() => checkDone({}), /No result/)
  checkDone({ actions: [{ removeCommentAction: { actionResult: { status: 'STATUS_SUCCEEDED' }, commentId: COMMENT } }] })
})

test('a changed comment and a changed reply have addresses of their own', () => {
  const [path, body] = editRequest({ id: COMMENT }, 'new')
  assert.deepEqual([path, body.commentText, decode(body.updateCommentParams)], ['comment/update_comment', 'new', `\x0a\x1b${COMMENT}`])
  assert.deepEqual(editRequest({ id: `${COMMENT}.reply`, editParams: 'given' }, 'new'), ['comment/update_comment_reply', { replyText: 'new', updateReplyParams: 'given' }])
})
