/**
 * Writing comments with the sign-in of the TV app, as a phone app does it.
 * The TV app itself only reads comments, so the parameters are built here as YouTube's web page sends them.
 */

import { bytes, encode, number, string } from './protobuf.js'

const SUCCEEDED = 'STATUS_SUCCEEDED'

/**
 * @param {string} videoId
 * @param {string} text
 */
export function commentRequest(videoId, text) {
  return { commentText: text, createCommentParams: encode(string(2, videoId), bytes(5, []), number(10, 7)) }
}

/**
 * @param {string} videoId
 * @param {string} commentId of a comment, not of a reply
 * @param {string} text
 */
export function replyRequest(videoId, commentId, text) {
  return {
    commentText: text,
    createReplyParams: encode(string(2, videoId), string(4, commentId), bytes(5, number(1, 0)), number(10, 7))
  }
}

/**
 * @param {string} videoId
 * @param {string} commentId
 */
export function deleteRequest(videoId, commentId) {
  return { actions: [encode(number(1, 6), number(2, 2), string(3, commentId), string(5, videoId))] }
}

/**
 * Of the parameters only the id of the comment is known from open programs. When YouTube gave them with the
 * comment, those are sent back.
 * @param {{id: string, editParams?: string}} comment
 * @param {string} text
 */
export function editRequest({ id, editParams = encode(string(1, id)) }, text) {
  return isReply(id)
    ? ['comment/update_comment_reply', { replyText: text, updateReplyParams: editParams }]
    : ['comment/update_comment', { commentText: text, updateCommentParams: editParams }]
}

/** The id of a reply is "comment.reply" */
const isReply = (id) => id.includes('.')

/**
 * @param {object} data the answer to a new comment or reply
 * @returns {{id: string, author: string, authorId: string, authorThumb: string, editParams: string | undefined} | null} null when YouTube took the
 * comment but does not describe it: this must not look like an error, or people send it twice
 */
export function parseCreated(data) {
  const result = findFirst(data, 'actionResult')
  if (result?.status && result.status !== SUCCEEDED) { throw refusal(result) }

  const comment = findFirst(data, 'commentRenderer', ({ commentId }) => commentId)
  if (!comment) {
    if (result?.status === SUCCEEDED) { return null }
    throw new Error('No comment in the answer')
  }

  return {
    id: comment.commentId,
    author: getText(comment.authorText),
    authorId: comment.authorEndpoint?.browseEndpoint?.browseId ?? '',
    authorThumb: comment.authorThumbnail?.thumbnails?.at(-1)?.url ?? '',
    editParams: findFirst(comment, isReply(comment.commentId) ? 'updateReplyParams' : 'updateCommentParams')
  }
}

/** @param {object} data the answer to a deletion or a change */
export function checkDone(data) {
  const result = (findFirst(data, 'removeCommentAction') ?? data).actionResult ?? findFirst(data, 'actionResult')
  if (result?.status !== SUCCEEDED) { throw result ? refusal(result) : new Error('No result in the answer') }
}

/** The words of YouTube are for the user, `cause` tells them from other errors */
function refusal(result) {
  return new Error(getText(result.feedbackText) || result.status, { cause: 'youtube' })
}

function getText(text) {
  return text?.simpleText ?? text?.runs?.map(run => run.text).join('') ?? ''
}

function findFirst(node, key, isRight = () => true) {
  if (node === null || typeof node !== 'object') { return undefined }
  if (node[key] && isRight(node[key])) { return node[key] }

  for (const value of Object.values(node)) {
    const found = findFirst(value, key, isRight)
    if (found) { return found }
  }
}
