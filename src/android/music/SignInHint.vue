<template>
  <div class="musicMessage">
    <p>{{ $t('YouDesk.Playlists need account') }}</p>
    <RouterLink
      class="headerButton filled"
      to="/sign-in"
      @click="$emit('leave')"
    >
      {{ $t('YouDesk.Sign in') }}
    </RouterLink>
  </div>
</template>

<script setup>
defineEmits(['leave'])
</script>
