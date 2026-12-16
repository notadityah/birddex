package com.birddex.app.ui.components

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.compositionLocalOf

/**
 * The main tabs' [SnackbarHostState], provided by [com.birddex.app.ui.BirdDexApp].
 * Null in standalone previews or tests outside the main scaffold.
 */
val LocalSnackbarHostState = compositionLocalOf<SnackbarHostState?> { null }
