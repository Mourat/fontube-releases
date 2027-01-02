<template>
  <FtCard
    class="card"
  >
    <h3
      v-if="commentData.length > 0 && !isLoading && showComments"
      class="commentsTitle"
    >
      {{ $t("Comments.Comments") }}
      <span
        v-if="count"
        class="count"
      >{{ count }}</span>
    </h3>
    <h4
      v-if="canPerformInitialCommentLoading"
      class="getCommentsTitle"
      role="button"
      tabindex="0"
      @click="getCommentData"
      @keydown.enter.space.prevent="getCommentData"
    >
      {{ $t("Comments.Click to View Comments") }}
    </h4>
    <h4
      v-if="commentData.length > 0 && !isLoading && !showComments"
      class="getCommentsTitle"
      role="button"
      tabindex="0"
      @click="showComments = true"
      @keydown.enter.space.prevent="showComments = true"
    >
      {{ $t("Comments.Click to View Comments") }}
    </h4>
    <Teleport
      v-if="commentData.length > 0 && !isLoading && showComments"
      defer
      to=".shortsPanel .headerActions"
      :disabled="!inPanel"
    >
      <FtIconButton
        class="commentSort"
        :class="{ withLabel: !inPanel }"
        :title="$t('Global.Sort By')"
        :icon="['fas', 'yt-sort']"
        theme="base-no-default"
        :padding="6"
        :size="inPanel ? 20 : 14"
        :dropdown-options="sortOptions"
        @click="handleSortChange"
      >
        <template
          v-if="!inPanel"
          #label
        >
          {{ $t('Global.Sort By') }}
        </template>
      </FtIconButton>
    </Teleport>
    <CommentComposer
      v-if="canWrite && !inPanel"
      class="composer"
      :video-id="id"
      @created="addComment"
    />
    <div
      v-if="commentData.length > 0 && showComments"
    >
      <FtComment
        v-for="(comment, index) in commentData"
        :id="'comment' + index"
        :key="comment.id"
        :comment="comment"
        :channel-name="channelName"
        :channel-thumbnail="channelThumbnail"
        :autoload-this-reply-level="false"
        :video-id="isPostComments ? '' : id"
        @delete="removeComment(comment)"
        @timestamp-event="onTimestamp"
      />
    </div>
    <div
      v-else-if="showComments && !isLoading"
    >
      <h3
        v-if="areCommentsDisabled"
        class="noCommentMsg"
      >
        {{ $t("Comments.Comments are turned off") }}
      </h3>
      <h3
        v-else-if="isPostComments"
        class="noCommentMsg"
      >
        {{ $t("Comments.There are no comments available for this post") }}
      </h3>
      <h3
        v-else
        class="noCommentMsg"
      >
        {{ $t("Comments.There are no comments available for this video") }}
      </h3>
    </div>
    <h4
      v-if="canPerformMoreCommentLoading"
      class="getMoreComments"
      role="button"
      tabindex="0"
      @click="getMoreComments"
      @keydown.enter.space.prevent="getMoreComments"
    >
      {{ $t("Comments.Load More Comments") }}
    </h4>
    <FtLoader
      v-if="isLoading"
    />
    <div
      v-observe-visibility="observeVisibilityOptions"
    >
      <!--
        Dummy element to be observed by Intersection Observer
      -->
    </div>
    <CommentComposer
      v-if="canWrite && inPanel"
      class="composer atBottom"
      :video-id="id"
      @created="addComment"
    />
  </FtCard>
</template>

<script setup>
import { computed, ref, shallowRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { ObserveVisibility as vObserveVisibility } from 'vue-observe-visibility'

import CommentComposer from '../CommentComposer/CommentComposer.vue'
import FtCard from '../ft-card/ft-card.vue'
import FtComment from '../FtComment/FtComment.vue'
import FtIconButton from '../FtIconButton/FtIconButton.vue'
import FtLoader from '../FtLoader/FtLoader.vue'

import store from '../../store/index'

import { copyToClipboard, getRelativeTimeFromDate, showToast } from '../../helpers/utils'
import { getAccountComments, getLocalCommunityPostComments, getLocalComments, parseLocalComment, parseLocalSubscriberCount } from '../../helpers/api/local'
import { getOwnComments, isOwnComment, keepOwnComment } from '../../helpers/api/own-comments'

const { t } = useI18n()

const props = defineProps({
  id: {
    type: String,
    required: true
  },
  channelName: {
    type: String,
    required: true
  },
  channelThumbnail: {
    type: String,
    required: true
  },
  videoPlayerReady: {
    type: Boolean,
    required: true
  },
  isPostComments: {
    type: Boolean,
    default: false,
  },
  postAuthorId: {
    type: String,
    default: null
  },
  count: {
    type: String,
    default: ''
  },
  /** In the panel beside a short: the field is at the bottom, the sorting in the header */
  inPanel: {
    type: Boolean,
    default: false
  }
})

const emit = defineEmits(['timestamp-event', 'count-change', 'count-loaded'])
/**
 * @param {number} timestamp
 */
function onTimestamp(timestamp) {
  emit('timestamp-event', timestamp)
}

const isLoading = ref(false)
const isMoreCommentsLoading = ref(false)
const showComments = ref(false)
const areCommentsDisabled = ref(false)
const nextPageToken = shallowRef(null)

/** @type {import('vue').ShallowRef<import('../FtComment/FtComment.vue').Comment[]>} */
const commentData = shallowRef([])

/** @type {import('youtubei.js').YT.Comments | undefined} */
let localCommentsInstance

/** @type {import('vue').ComputedRef<boolean>} */
const generalAutoLoadMorePaginatedItemsEnabled = computed(() => {
  return store.getters.getGeneralAutoLoadMorePaginatedItemsEnabled
})

const canPerformInitialCommentLoading = computed(() => {
  return commentData.value.length === 0 && !isLoading.value && !showComments.value
})

const canPerformMoreCommentLoading = computed(() => {
  return commentData.value.length > 0 && !isLoading.value && showComments.value && !!nextPageToken.value && !isMoreCommentsLoading.value
})

const observeVisibilityOptions = computed(() => {
  if (!generalAutoLoadMorePaginatedItemsEnabled.value) {
    return false
  }
  if (!props.videoPlayerReady && !props.isPostComments) { return false }

  return {
    /**
     * @param {boolean} isVisible
     */
    callback: (isVisible) => {
      // This is also fired when **hidden**
      // No point doing anything if not visible
      if (!isVisible) { return }
      // It's possible the comments are being loaded/already loaded
      if (canPerformInitialCommentLoading.value) {
        getCommentData()
      } else if (canPerformMoreCommentLoading.value) {
        getMoreComments()
      }
    },
    intersection: {
      // Only when it intersects with N% above bottom
      rootMargin: '0% 0% 0% 0%',
    },
    // Callback responsible for loading multiple comment pages
    once: false,
  }
})

const sortNewest = ref(false)

const sortOptions = computed(() => [
  { label: t('Comments.Top comments'), value: 'top', active: !sortNewest.value },
  { label: t('Comments.Newest first'), value: 'newest', active: sortNewest.value }
])

const canWrite = computed(() => showComments.value && !areCommentsDisabled.value && !props.isPostComments)

/** The user's own comments stand first, as on the site (owner's wish) @type {import('../FtComment/FtComment.vue').Comment[]} */
let ownComments = []

/** shortcut: more own comments under one video stay where YouTube puts them, raise it when somebody writes that many */
const MOST_OWN = 3

async function loadWithOwn() {
  const kept = getOwnComments(props.id).slice(0, MOST_OWN)
  const { comments, own } = await getLocalComments(props.id, kept.map(({ id }) => id))

  ownComments = kept.map((comment, index) => withAnswer(comment, own[index].comment, own[index].isHidden))
  return comments
}

/**
 * @param {import('../../helpers/api/own-comments').OwnComment} kept
 * @param {import('../FtComment/FtComment.vue').Comment | undefined} loaded the same one as YouTube gives it now
 * @param {boolean} isHidden
 */
function withAnswer(kept, loaded, isHidden) {
  return loaded
    ? { ...loaded, editParams: kept.editParams, isOwn: true }
    : { ...kept, dataType: 'local', isOwn: true, isHidden, time: getRelativeTimeFromDate(kept.sentAt), likes: 0, numReplies: 0 }
}

/**
 * All comments go through the account (owner). Without a sign-in, and when YouTube does not answer the account, as the site does
 * @returns {Promise<import('../../helpers/api/local').CommentPage | null>}
 */
async function loadFromAccount() {
  if (!store.getters.getSignedIn || props.isPostComments || localCommentsInstance) { return null }

  const kept = getOwnComments(props.id).slice(0, MOST_OWN)
  const page = await getAccountComments(props.id, { isNewest: sortNewest.value, commentId: kept[0]?.id })
  if (page && !sortNewest.value) {
    ownComments = kept.map((comment, index) => withAnswer(comment, page.comments.find(({ id }) => id === comment.id), index === 0))
  }
  return page
}

/**
 * @param {import('../FtComment/FtComment.vue').Comment[]} comments
 * @param {any} next
 * @param {boolean} more
 */
function showPage(comments, next, more) {
  findOwn(comments)
  const isOther = ({ id }) => !ownComments.some(own => own.id === id)
  commentData.value = [...ownComments, ...(more ? commentData.value : []).concat(comments).filter(isOther)]
  nextPageToken.value = next
  isLoading.value = false
  showComments.value = true
}

/**
 * Those that were written in another place are known only when they come in the list
 * @param {import('../FtComment/FtComment.vue').Comment[]} comments
 */
function findOwn(comments) {
  if (props.isPostComments) { return }

  const found = comments.filter(comment => isOwnComment(comment, store.getters.getAccount) && !ownComments.some(({ id }) => id === comment.id))
  found.forEach(comment => keepOwnComment(props.id, comment))
  ownComments = ownComments.concat(found)
}

/** @param {import('../FtComment/FtComment.vue').Comment} comment */
function addComment(comment) {
  ownComments = [comment, ...ownComments]
  commentData.value = [comment, ...commentData.value]
  emit('count-change', 1)
}

/** @param {import('../FtComment/FtComment.vue').Comment} comment */
function removeComment(comment) {
  ownComments = ownComments.filter(({ id }) => id !== comment.id)
  commentData.value = commentData.value.filter(({ id }) => id !== comment.id)
  emit('count-change', -1)
}

/** @param {'top' | 'newest'} value */
function handleSortChange(value) {
  if (sortNewest.value === (value === 'newest')) { return }
  sortNewest.value = value === 'newest'
  commentData.value = []
  nextPageToken.value = null
  getCommentData()
}

function getCommentData() {
  isLoading.value = true
  areCommentsDisabled.value = false

  getCommentDataLocal()
}

async function getMoreComments() {
  if (commentData.value.length === 0 || nextPageToken.value == null) {
    showToast(t('Comments.There are no more comments for this video'))
  } else {
    if (isMoreCommentsLoading.value) return

    isMoreCommentsLoading.value = true

    await getCommentDataLocal(true)

    isMoreCommentsLoading.value = false
  }
}

/**
 * @param {boolean | undefined} more
 */
async function getCommentDataLocal(more = false) {
  try {
    const page = more
      ? typeof nextPageToken.value === 'function' ? await nextPageToken.value() : null
      : await loadFromAccount()
    if (page) {
      showPage(page.comments, page.more, more)
      return
    }

    /** @type {import('youtubei.js').YT.Comments} */
    let comments
    if (more) {
      comments = await nextPageToken.value.getContinuation()
    } else if (localCommentsInstance) {
      comments = await localCommentsInstance.applySort(sortNewest.value ? 'NEWEST_FIRST' : 'TOP_COMMENTS')
      localCommentsInstance = comments
    } else {
      if (props.isPostComments) {
        comments = await getLocalCommunityPostComments(props.id, props.postAuthorId)
        sortNewest.value = comments.header?.sort_menu?.sub_menu_items?.[1].selected ?? false
        localCommentsInstance = comments
      } else {
        comments = await loadWithOwn()
        const count = comments.header?.count?.toString()
        if (count) { emit('count-loaded', parseLocalSubscriberCount(count)) }
        sortNewest.value = comments.header?.sort_menu?.sub_menu_items?.[1].selected ?? false
        localCommentsInstance = comments
      }
    }

    const parsedComments = comments.contents
      .map(commentThread => parseLocalComment(commentThread.comment, commentThread))

    showPage(parsedComments, comments.has_continuation ? comments : null, more)
  } catch (err) {
    // region No comment detection
    // No comment related info when video info requested earlier in parent component
    if (err.message.includes('The comments page did not have any content')) {
      // For videos without any comment (comment disabled?)
      // e.g. https://youtu.be/8NBSwDEf8a8
      commentData.value = []
      nextPageToken.value = null
      isLoading.value = false
      showComments.value = true
      areCommentsDisabled.value = true
      localCommentsInstance = undefined
      return
    }
    // endregion No comment detection

    console.error(err)
    const errorMessage = t('Local API Error (Click to copy)')
    showToast(`${errorMessage}: ${err}`, 10000, () => {
      copyToClipboard(err)
    })
    isLoading.value = false
  }
}
</script>

<style scoped src="./CommentSection.css" />
