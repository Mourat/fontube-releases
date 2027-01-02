<template>
  <form
    class="composer"
    @submit.prevent="submit"
    @keydown.esc="handleEscape"
  >
    <img
      v-if="account.photo"
      class="photo"
      :src="account.photo"
      alt=""
    >
    <FontAwesomeIcon
      v-else
      class="photo"
      :icon="['fas', 'circle-user']"
    />
    <!-- "ft-input" keeps the shortcuts of the player away -->
    <textarea
      ref="field"
      v-model="text"
      class="ft-input text"
      dir="auto"
      rows="1"
      maxlength="10000"
      :placeholder="placeholder"
      :aria-label="placeholder"
      :readonly="isSending || !account.signedIn"
      @focus="open"
      @keydown.ctrl.enter="submit"
      @keydown.meta.enter="submit"
    />
    <div
      v-if="isOpen"
      class="buttons"
    >
      <button
        class="tonalButton cancel"
        type="button"
        :disabled="isSending"
        @click="close"
      >
        {{ $t('Cancel') }}
      </button>
      <button
        class="tonalButton"
        type="submit"
        :disabled="isSending || !text.trim()"
      >
        {{ editing ? $t('App.Save') : $t('App.Send') }}
      </button>
    </div>
  </form>
</template>

<script setup>
import { FontAwesomeIcon } from '@fortawesome/vue-fontawesome'
import { computed, onMounted, ref, useTemplateRef } from 'vue'
import { useI18n } from 'vue-i18n'

import store from '../../store/index'

import { createComment, editComment } from '../../helpers/api/account'
import { showToast } from '../../helpers/utils'

const props = defineProps({
  videoId: {
    type: String,
    required: true
  },
  /** The comment to answer. Its composer opens at once */
  replyTo: {
    type: Object,
    default: null
  },
  /** The own comment that gets another text */
  editing: {
    type: Object,
    default: null
  }
})

const emit = defineEmits(['created', 'edited', 'close'])

const { t } = useI18n()

const account = computed(() => store.getters.getAccount)
const placeholder = computed(() => props.replyTo ? t('App.Write a reply') : t('App.Write a comment'))

const field = useTemplateRef('field')
// A reply to a reply lands under the same comment, so the name tells whom it answers
const answeredName = props.replyTo?.id.includes('.') ? `${props.replyTo.author} ` : ''
const startText = props.editing ? readText(props.editing.text) : answeredName
const text = ref(startText)
const isOpen = ref(false)
const isSending = ref(false)

onMounted(() => {
  if (props.replyTo || props.editing) { field.value.focus() }
})

/** @param {string} html of a comment: its links are shortened there, its emojis can be pictures */
function readText(html) {
  const { body } = new DOMParser().parseFromString(html, 'text/html')
  for (const image of body.querySelectorAll('img')) { image.replaceWith(image.alt) }
  for (const link of body.querySelectorAll('a[href^="http"]')) {
    // A name and a topic are links only for the reader
    if (!/^[@#]/.test(link.textContent)) { link.replaceWith(link.getAttribute('href')) }
  }
  return body.textContent
}

function open() {
  if (account.value.signedIn) {
    isOpen.value = true
  } else {
    field.value.blur()
    showToast(t('App.Sign in hint'))
    emit('close')
  }
}

function close() {
  text.value = startText
  isOpen.value = false
  field.value.blur()
  emit('close')
}

/** @param {KeyboardEvent} event */
function handleEscape(event) {
  // The panel of a short closes with the same key
  if (!isOpen.value) { return }
  event.stopPropagation()
  if (!isSending.value) { close() }
}

async function submit() {
  const comment = text.value.trim()
  if (!comment || isSending.value) { return }
  isSending.value = true

  try {
    if (props.editing) {
      emit('edited', await editComment(props.editing, comment))
    } else {
      const created = await createComment(props.videoId, comment, props.replyTo?.id)
      // Without a description of the comment there is nothing to show in the list
      if (created) { emit('created', created) } else { showToast(t('App.Comment sent')) }
    }
    close()
  } catch (error) {
    // The text stays in the field
    console.error(error)
    const reason = error.cause === 'youtube' ? `: ${error.message}` : ''
    showToast((props.editing ? t('App.Comment edit error') : t('App.Comment error')) + reason)
  } finally {
    isSending.value = false
  }
}
</script>

<style scoped src="./CommentComposer.css" />
