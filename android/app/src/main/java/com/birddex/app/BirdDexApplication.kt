package com.birddex.app

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.birddex.app.data.UserDataCleaner
import com.birddex.app.di.NetworkModule
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import okhttp3.CookieJar
import okhttp3.OkHttpClient

/** Root of the Hilt dependency graph. */
@HiltAndroidApp
class BirdDexApplication : Application(), SingletonImageLoader.Factory {

    @Inject lateinit var userDataCleaner: UserDataCleaner
    @Inject lateinit var okHttpClient: OkHttpClient

    override fun onCreate() {
        super.onCreate() // Hilt injects the fields here
        userDataCleaner.start()
    }

    override fun newImageLoader(context: Context): ImageLoader {
        // Share OkHttp's connection pool/dispatcher without API interceptors or session cookies.
        val imageClient = okHttpClient.newBuilder()
            .apply {
                interceptors().clear()
                addInterceptor { chain ->
                    chain.proceed(
                        chain.request().newBuilder()
                            .header("User-Agent", NetworkModule.USER_AGENT)
                            .build(),
                    )
                }
            }
            .cookieJar(CookieJar.NO_COOKIES)
            .build()
        return ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { imageClient }))
            }
            .build()
    }
}
