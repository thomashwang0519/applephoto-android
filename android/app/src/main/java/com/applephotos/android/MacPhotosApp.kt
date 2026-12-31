package com.applephotos.android

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.applephotos.android.data.local.AppDatabase
import com.applephotos.android.data.local.LocalMediaManager
import com.applephotos.android.data.local.SettingsStore
import com.applephotos.android.data.network.BonjourScanner
import com.applephotos.android.data.network.PhotosApiClient
import com.applephotos.android.data.repository.PhotosRepository
import okio.Path.Companion.toOkioPath

class MacPhotosApp : Application(), SingletonImageLoader.Factory {

    lateinit var settingsStore: SettingsStore
        private set
    lateinit var apiClient: PhotosApiClient
        private set
    lateinit var database: AppDatabase
        private set
    lateinit var localMediaManager: LocalMediaManager
        private set
    lateinit var bonjourScanner: BonjourScanner
        private set
    lateinit var repository: PhotosRepository
        private set
    lateinit var imageLoader: ImageLoader
        private set

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(this)
        apiClient = PhotosApiClient(settingsStore)
        database = AppDatabase.getInstance(this)
        localMediaManager = LocalMediaManager(this)
        bonjourScanner = BonjourScanner(this)
        repository = PhotosRepository(
            context = this,
            settingsStore = settingsStore,
            apiClient = apiClient,
            database = database,
            localMediaManager = localMediaManager,
            bonjourScanner = bonjourScanner
        )
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val loader = ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { apiClient.okHttpClient }))
                add(VideoFrameDecoder.Factory())
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("photos_thumb_cache").toOkioPath())
                    .maxSizeBytes(256L * 1024L * 1024L) // 256 MB offline thumbnail cache
                    .build()
            }
            .crossfade(true)
            .build()
        imageLoader = loader
        return loader
    }
}
