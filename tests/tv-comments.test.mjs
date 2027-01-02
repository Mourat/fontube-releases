import assert from 'node:assert/strict'
import { test } from 'node:test'

import { commentsToken, readComments, repliesToken } from '../src/renderer/helpers/api/tv-comments.js'

const comment = { commentId: 'c', detailViewEndpoint: { showEngagementPanelEndpoint: { engagementPanel: { engagementPanelSectionListRenderer: {
  content: { sectionListRenderer: { contents: [{ itemSectionRenderer: { continuations: [{ reloadContinuationData: { continuation: 'replies' } }] } }] } }
} } } } }

test('the token of the comments is the one that YouTube.js builds', () => {
  // Innertube.getComments('abcdefghijk', 'NEWEST_FIRST', 'id')
  const plain = Buffer.from(decodeURIComponent(commentsToken('abcdefghijk', { isNewest: true, commentId: 'id' })), 'base64').toString('latin1')
  assert.equal(plain, '\x12\r\x12\x0babcdefghijk\x18\x062*"\x16"\x0babcdefghijk0\x01x\x02\x82\x01\x02idB\x10comments-section')
})

test('comments, the next page and the replies are found', () => {
  const contents = [{ handoffInstructionRenderer: {} }, { commentThreadRenderer: { comment: { commentRenderer: comment } } }, { commentRenderer: { commentId: 'd' } }]
  const { comments, next } = readComments({ continuationContents: { itemSectionContinuation: { contents, continuations: [{ nextContinuationData: { continuation: 'more' } }] } } })
  assert.deepEqual(comments.map(({ commentId }) => commentId), ['c', 'd'])
  assert.equal(next, 'more')
  assert.equal(repliesToken(comment), 'replies')
  assert.equal(repliesToken({}), undefined)
  assert.deepEqual(readComments({}), { comments: [], next: undefined })
})
