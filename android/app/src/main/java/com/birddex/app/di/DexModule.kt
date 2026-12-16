package com.birddex.app.di

import android.content.Context
import com.birddex.app.ui.components.PhotoSaver
import com.birddex.app.ui.dex.SightingPhotoSaver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DexModule {

    @Provides
    @Singleton
    fun provideSightingPhotoSaver(@ApplicationContext context: Context): SightingPhotoSaver {
        val saver = PhotoSaver(context)
        return SightingPhotoSaver(saver::save)
    }
}
