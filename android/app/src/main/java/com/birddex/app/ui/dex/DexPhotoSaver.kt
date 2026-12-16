package com.birddex.app.ui.dex

/** Saves a sighting photo to the device gallery; delegates to [com.birddex.app.ui.components.PhotoSaver] in production. */
fun interface SightingPhotoSaver {
    suspend fun save(imageKey: String, imageUrl: String?, fileName: String): Boolean
}
