/**
 * The comments as YouTube's TV app reads them, with the account: YouTube then knows who asks and puts the user's own ones first.
 * This file imports nothing of the app, so that the tests can use it without a build.
 */

import { bytes, encode, number, string } from './protobuf.js'

/**
 * @param {string} videoId
 * @param {{isNewest?: boolean, commentId?: string}} [options] `commentId` comes before the others
 */
export function commentsToken(videoId, { isNewest = false, commentId = '' } = {}) {
  return encode(
    bytes(2, string(2, videoId)),
    number(3, 6),
    bytes(6, [
      ...bytes(4, [...string(4, videoId), ...number(6, Number(isNewest)), ...number(15, 2), ...commentId ? string(16, commentId) : []]),
      ...string(8, 'comments-section')
    ])
  )
}

/**
 * @param {object} data
 * @returns {{comments: object[], next: string | undefined}} `comments` are YouTube's renderers. Above replies stands the comment that they answer
 */
export function readComments(data) {
  const { contents = [], continuations = [] } = data.continuationContents?.itemSectionContinuation ?? {}
  return {
    comments: contents.map(item => item.commentThreadRenderer?.comment.commentRenderer ?? item.commentRenderer).filter(Boolean),
    next: continuations.map(({ nextContinuationData }) => nextContinuationData?.continuation).find(Boolean)
  }
}

/** @param {object} comment */
export function repliesToken(comment) {
  const panel = comment.detailViewEndpoint?.showEngagementPanelEndpoint?.engagementPanel.engagementPanelSectionListRenderer
  return panel?.content.sectionListRenderer?.contents[0].itemSectionRenderer?.continuations?.[0].reloadContinuationData?.continuation
}
