/**
 * The comments of the user. The list of a video is read without the account, so YouTube does not know which ones
 * are theirs: this remembers them, to show them first.
 * This file has no imports, so that the tests can use it without a build.
 */

const STORE = 'ownComments'
const MOST = 300

/** @typedef {{videoId: string, id: string, author: string, authorId: string, authorThumb: string, text: string, sentAt: number, editParams?: string}} OwnComment `text` is HTML */

/** @returns {OwnComment[]} of all tabs, the newest last */
const readAll = () => JSON.parse(localStorage.getItem(STORE) ?? '[]')
const saveAll = (comments) => localStorage.setItem(STORE, JSON.stringify(comments.slice(-MOST)))

/** @param {string} videoId @returns {OwnComment[]} the newest first */
export const getOwnComments = (videoId) => readAll().filter(comment => comment.videoId === videoId).reverse()

/**
 * Replies stay with the comment that they answer
 * @param {string} videoId
 * @param {object} written
 * @param {number} [sentAt] 0 when it was written in another place
 */
export function keepOwnComment(videoId, written, sentAt = 0) {
  const { id, author, authorId, authorThumb, text, editParams } = written
  const comments = readAll()
  if (id.includes('.') || comments.some(comment => comment.id === id)) { return }
  saveAll([...comments, { videoId, id, author, authorId, authorThumb, text, sentAt, editParams }])
}

/** @param {string} id @param {string} text */
export function changeOwnComment(id, text) {
  saveAll(readAll().map(comment => comment.id === id ? { ...comment, text } : comment))
}

/** @param {string} id */
export function dropOwnComment(id) {
  saveAll(readAll().filter(comment => comment.id !== id))
}

/** Another account has other ones */
export function forgetOwnComments() {
  localStorage.removeItem(STORE)
}

/**
 * @param {{author: string, isOwn?: boolean}} comment
 * @param {{signedIn: boolean, handle?: string}} account
 */
export function isOwnComment({ author, isOwn }, { signedIn, handle }) {
  return signedIn && (!!isOwn || (!!handle && author.toLowerCase() === handle.toLowerCase()))
}
