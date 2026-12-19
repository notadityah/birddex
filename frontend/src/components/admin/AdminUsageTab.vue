<script setup>
import { computed, onMounted, ref } from 'vue'
import ConfirmModal from './ConfirmModal.vue'

const endpoint = import.meta.env.VITE_API_URL + '/api/admin/'
const data = ref(null)
const busy = ref(false)
const error = ref('')
const pending = ref(null)
const updated = ref('')
const services = computed(() => [
  { key: 'detection', name: 'Identification', paused: data.value?.detectionPaused },
  { key: 'uploads', name: 'Photo uploads', paused: data.value?.uploadsPaused },
])
const meters = computed(() => [
  ['Identifications', data.value.detections, (n) => n.toLocaleString()],
  ['Upload requests', data.value.uploads, (n) => n.toLocaleString()],
  [
    'Upload volume',
    data.value.bytes,
    (n) => {
      return (n / 1048576).toLocaleString(undefined, { maximumFractionDigits: 1 }) + ' MiB'
    },
  ],
  [
    'Monthly AWS spend',
    data.value.budget,
    (n) => {
      return 'US$' + n.toFixed(2)
    },
  ],
])

async function refresh(change = null) {
  if (busy.value) return
  busy.value = true
  pending.value = null
  error.value = ''
  try {
    if (change) {
      const res = await fetch(endpoint + 'services', {
        method: 'POST',
        credentials: 'include',
        headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'BirdDex' },
        body: JSON.stringify({ service: change.key, paused: !change.paused }),
      })
      if (!res.ok) throw new Error()
    }
    const res = await fetch(endpoint + 'usage', { credentials: 'include' })
    if (!res.ok) throw new Error()
    data.value = await res.json()
    updated.value = new Date().toLocaleTimeString()
  } catch {
    error.value = 'Could not verify the current service state. Refresh before making changes.'
  } finally {
    busy.value = false
  }
}
onMounted(() => refresh())
</script>

<template>
  <section class="rounded-xl border border-gray-200 bg-white shadow-sm" :aria-busy="busy">
    <header class="flex items-center justify-between gap-3 border-b border-gray-100 p-5">
      <div>
        <h2 class="text-lg font-semibold text-forest-green">Usage &amp; costs</h2>
        <p class="text-sm text-gray-600">Daily limits reset at 00:00 UTC.</p>
      </div>
      <button
        class="cursor-pointer rounded-lg border border-gray-300 px-3 py-2 text-sm font-medium disabled:opacity-60"
        :disabled="busy"
        @click="refresh()"
      >
        {{ busy ? 'Updating…' : 'Refresh' }}
      </button>
    </header>
    <p v-if="error" role="alert" class="p-5 text-red-700">{{ error }}</p>
    <div v-if="data" class="grid gap-8 p-5 md:grid-cols-[3fr_2fr]">
      <div class="space-y-5">
        <div v-for="[label, meter, format] in meters" :key="label">
          <div class="flex flex-wrap justify-between gap-1 text-sm">
            <span class="font-medium">{{ label }}</span>
            <span v-if="meter" class="tabular-nums"
              >{{ format(meter.used) }} / {{ format(meter.limit) }}</span
            >
            <span v-else>Unavailable</span>
          </div>
          <div v-if="meter" class="mt-2 h-2 overflow-hidden rounded-full bg-gray-100">
            <div
              class="h-full rounded-full"
              :class="meter.used >= meter.limit * 0.9 ? 'bg-amber-600' : 'bg-primary-green'"
              :style="{ width: Math.min(100, (meter.used / meter.limit) * 100) + '%' }"
            ></div>
          </div>
        </div>
        <p class="text-xs leading-5 text-gray-600">
          Upload volume includes pending reservations. AWS reports delayed spending for the entire
          account. The budget sends alerts and does not stop charges.
        </p>
      </div>
      <div class="rounded-xl bg-gray-50 p-4">
        <h3 class="font-semibold text-forest-green">Service controls</h3>
        <div
          v-for="service in services"
          :key="service.key"
          class="flex items-center justify-between gap-2 border-b border-gray-200 py-4"
        >
          <div>
            <p class="text-sm font-medium">{{ service.name }}</p>
            <p class="text-sm" :class="service.paused ? 'text-amber-800' : 'text-green-800'">
              {{ service.paused ? 'Paused' : 'Enabled' }}
            </p>
          </div>
          <button
            class="cursor-pointer rounded-lg bg-white border border-gray-300 px-3 py-2 text-sm font-medium disabled:opacity-50"
            :aria-label="(service.paused ? 'Resume ' : 'Pause ') + service.name"
            :disabled="busy || !!error"
            @click="pending = service"
          >
            {{ service.paused ? 'Resume' : 'Pause' }}
          </button>
        </div>
        <p class="mt-4 text-xs text-gray-600" role="status">Last checked {{ updated }}</p>
      </div>
    </div>
    <ConfirmModal
      v-if="pending"
      open
      :title="(pending.paused ? 'Resume ' : 'Pause ') + pending.name.toLowerCase() + '?'"
      :message="
        pending.paused
          ? 'This restores access for everyone on the website and Android app.'
          : 'This pauses new requests for everyone on the website and Android app. Requests already in progress may finish.'
      "
      :confirm-label="pending.paused ? 'Resume' : 'Pause'"
      @confirm="refresh(pending)"
      @cancel="pending = null"
    />
  </section>
</template>
