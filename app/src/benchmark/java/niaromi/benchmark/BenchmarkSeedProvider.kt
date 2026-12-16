package niaromi.benchmark

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import niaromi.app.di.appGraph
import java.io.ByteArrayOutputStream

/**
 * Benchmark-only provider used to populate a realistic 450-title library with local JPEG covers
 * without touching user builds or production releases.
 */
class BenchmarkSeedProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method != "seed") return Bundle()
        val count = arg?.toIntOrNull() ?: DEFAULT_TITLE_COUNT
        val ctx = checkNotNull(context)
        val graph = ctx.appGraph
        val coverCache = graph.coverCache

        graph.basePreferences.shownOnboardingFlow.set(true)
        graph.basePreferences.donationCampaignShown.set(true)

        val coverPool = generateRealisticJpegCovers(32)
        val seeded = runBlocking {
            graph.benchmarkSeeder.seed(count) { coverUrl, i ->
                coverCache.getCoverFile(coverUrl)?.let { file ->
                    if (!file.exists() || file.length() == 0L) {
                        file.parentFile?.mkdirs()
                        file.writeBytes(coverPool[i % coverPool.size])
                    }
                }
            }
        }
        return Bundle().apply { putInt("seeded", seeded) }
    }

    private fun generateRealisticJpegCovers(poolSize: Int): List<ByteArray> {
        val width = 720
        val height = 1080
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val out = ByteArrayOutputStream(64 * 1024)
        return List(poolSize) { idx ->
            val hue1 = (idx * 37f) % 360f
            val hue2 = (hue1 + 110f) % 360f
            val c1 = Color.HSVToColor(floatArrayOf(hue1, 0.65f, 0.85f))
            val c2 = Color.HSVToColor(floatArrayOf(hue2, 0.75f, 0.35f))
            paint.shader = LinearGradient(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                c1,
                c2,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
            for (shape in 0 until 12) {
                paint.color = Color.argb(
                    120,
                    ((idx * 53 + shape * 29) % 255),
                    ((idx * 97 + shape * 41) % 255),
                    ((idx * 17 + shape * 67) % 255),
                )
                val cx = ((idx * 89 + shape * 131) % width).toFloat()
                val cy = ((idx * 113 + shape * 173) % height).toFloat()
                canvas.drawCircle(cx, cy, 40f + (shape * 14f), paint)
            }
            out.reset()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        }.also {
            bitmap.recycle()
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        const val DEFAULT_TITLE_COUNT = 450
    }
}
