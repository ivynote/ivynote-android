package app.ivynote.android.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.ivynote.android.editor.AttachmentLoader
import app.ivynote.core.IvyHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads images for [NativeMarkdownView] per `spec/render/README.md` §5.8 & §7:
 * - `ivy://res/<id>` goes through [AttachmentLoader] (authenticated Bearer token + disk cache).
 * - `https://` loads via OkHttp with bounded concurrency and a strict byte limit.
 * - Decoded bitmaps are downsampled to avoid OOM and cached in an LRU memory cache.
 * - Natural dimensions are remembered so revisiting an image reserves its exact aspect ratio.
 */
class RenderImageLoader(
    private val attachments: AttachmentLoader?,
) {
    private val semaphore = Semaphore(MAX_CONCURRENT)
    private val dimensions = ConcurrentHashMap<String, Pair<Int, Int>>()

    fun cacheKey(src: String, resId: String?): String = resId?.let { "res:$it" } ?: "url:$src"

    fun cached(src: String, resId: String?): ImageBitmap? {
        val key = cacheKey(src, resId)
        val bmp = memoryCache.get(key) ?: return null
        return bmp.asImageBitmap()
    }

    fun knownSize(src: String, resId: String?): Pair<Int, Int>? =
        dimensions[cacheKey(src, resId)]

    suspend fun load(src: String, resId: String?): ImageBitmap? {
        val key = cacheKey(src, resId)
        memoryCache.get(key)?.let { return it.asImageBitmap() }

        return semaphore.withPermit {
            memoryCache.get(key)?.let { return@withPermit it.asImageBitmap() }
            withContext(Dispatchers.IO) {
                val bmp = when {
                    resId != null -> decodeFromAttachment(resId)
                    src.startsWith("https://", ignoreCase = true) -> decodeFromHttps(src)
                    else -> null
                } ?: return@withContext null

                dimensions[key] = bmp.width to bmp.height
                memoryCache.put(key, bmp)
                bmp.asImageBitmap()
            }
        }
    }

    private fun decodeFromAttachment(resId: String): Bitmap? {
        val file = attachments?.fetch(resId, thumb = false) ?: return null
        return decodeFileBounded(file)
    }

    private fun decodeFromHttps(url: String): Bitmap? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", IvyHttp.userAgent)
            .build()
        return runCatching {
            IvyHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                val contentLen = body.contentLength()
                if (contentLen > MAX_REMOTE_BYTES) return@use null
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                body.byteStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_REMOTE_BYTES) return@use null
                        out.write(buf, 0, n)
                    }
                }
                decodeBytesBounded(out.toByteArray())
            }
        }.getOrNull()
    }

    private fun decodeFileBounded(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun decodeBytesBounded(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun computeSampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / sample > MAX_DECODE_DIM || height / sample > MAX_DECODE_DIM) {
            sample *= 2
        }
        return sample
    }

    companion object {
        private const val MAX_CONCURRENT = 4
        private const val MAX_REMOTE_BYTES = 12L * 1024L * 1024L
        private const val MAX_DECODE_DIM = 2048
        private const val CACHE_MAX_BYTES = 24 * 1024 * 1024

        private val memoryCache = object : LruCache<String, Bitmap>(CACHE_MAX_BYTES) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
        }
    }
}
