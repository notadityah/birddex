export function remaining(meter) {
  return Math.max(0, meter.limit - meter.used)
}

export async function quotaMessage(response, detection = false) {
  const { reason, retryAfter } = await response.json().catch(() => ({}))
  const name = detection ? 'identifications' : 'photo uploads'
  if (reason === 'paused')
    return detection
      ? 'Identification is paused. Try again later.'
      : 'Photo uploads are paused. Try again later.'
  if (reason === 'storage')
    return 'You need 4 MiB free. Delete older photos or wait six minutes for pending uploads to expire.'
  if (reason === 'user_minute')
    return 'Too many identifications. Try again in ' + (retryAfter || 60) + ' seconds.'
  if (reason === 'user_day' || reason === 'global_day') {
    const scope = reason === 'user_day' ? 'You’ve' : 'BirdDex has'
    return scope + ' reached the daily limit for ' + name + '. Try again after 00:00 UTC.'
  }
  if (response.status === 429) return 'Too many requests. Wait a moment and try again.'
  if (response.status === 413) return 'Choose a smaller photo. Uploads are limited to 4 MiB.'
  return null
}
