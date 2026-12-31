package de.oabos.app

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import coil.disk.DiskCache

// Some TV boxes expose only the standard Android launcher and report a normal UI mode.
internal fun Context.isTelevision() = BuildConfig.TV_BUILD ||
    getSystemService(UiModeManager::class.java).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
    packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

class OabosApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        AppUpdates.schedule(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(SvgDecoder.Factory()) }
        .respectCacheHeaders(false)
        .diskCache {
            DiskCache.Builder().directory(cacheDir.resolve("image_cache"))
                .maxSizeBytes(128L * 1024 * 1024).build()
        }
        .build()
}
