package de.oabos.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache

class OabosApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        AppUpdates.schedule(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .respectCacheHeaders(false)
        .diskCache {
            DiskCache.Builder().directory(cacheDir.resolve("image_cache"))
                .maxSizeBytes(128L * 1024 * 1024).build()
        }
        .build()
}
