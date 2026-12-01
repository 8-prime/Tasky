package dev.tasky.android

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.request.crossfade

class TaskyApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.observeProcessLifecycle()
    }

    /**
     * Meal photos are plain links to other sites (the server stores no images), so they're loaded
     * without the session's headers and cached on disk for offline browsing of the catalog.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("meal_images")).maxSizeBytes(100L * 1024 * 1024).build() }
            .crossfade(true)
            .build()
}
