package tv.mazaj.player

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient

/** One image loader for the whole app: a big memory cache and a disk cache for posters, and a real User-Agent (Wikimedia refuses anonymous ones). */
class App : Application(), ImageLoaderFactory {
    override fun onCreate() { super.onCreate(); Tmdb.init(this); ParentsGuide.init(this); Prefetch.init(this) }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient {
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().header("User-Agent", "MokyIPTVPlayer/2.2 (Android TV IPTV player)").build())
                }
                .build()
        }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
        .allowRgb565(true)
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(500L * 1024 * 1024).build() }
        .crossfade(false)
        .respectCacheHeaders(false)
        .build()
}
