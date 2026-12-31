import assert from 'node:assert/strict'
import { test } from 'node:test'

import { feedWidth, videoColumns } from '../src/renderer/helpers/grid-rows.js'

test('counts the columns of a window', () => {
  assert.equal(videoColumns(200), 1)
  assert.equal(videoColumns(1400), 4)
  assert.equal(videoColumns(3300), 9)
})

test('gives the rows of the site: 3 videos in a window of 1536', () => {
  assert.equal(videoColumns(feedWidth(1536)), 3)
  assert.equal(videoColumns(feedWidth(1311)), 3)
  assert.equal(videoColumns(feedWidth(1312)), 3)
  assert.equal(videoColumns(feedWidth(1920)), 4)
  assert.equal(videoColumns(feedWidth(600)), 1)
})
