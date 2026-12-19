package tv.mazaj.player

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Shared OkHttpClient for the whole app: one connection pool and dispatcher instead of 7 separate thread pools. */
object Http {
    val client: OkHttpClient by lazy {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}

/** One image loader for the whole app: a big memory cache and a disk cache for posters, and a real User-Agent (Wikimedia refuses anonymous ones). */
class App : Application(), ImageLoaderFactory {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        Tmdb.init(this)
        ParentsGuide.init(this)
        Prefetch.init(this)
        // Start loading the cached catalog from disk immediately, before MainActivity finishes its first frame.
        appScope.launch {
            if (Repo.ensure(this@App) && Repo.hasCache(this@App)) {
                runCatching { Repo.load(this@App, network = false) }
            }
        }
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient {
            Http.client.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    chain.proceed(chain.request().newBuilder().header("User-Agent", "MokyIPTVPlayer/3.12 (Android TV IPTV player)").build())
                }
                .build()
        }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.20).build() }
        .allowRgb565(true)
        .bitmapFactoryMaxParallelism(4)
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(500L * 1024 * 1024).build() }
        .crossfade(false)
        .respectCacheHeaders(false)
        .build()
}
