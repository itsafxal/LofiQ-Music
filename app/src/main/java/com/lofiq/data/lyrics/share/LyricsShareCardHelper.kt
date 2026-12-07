package com.lofiq.data.lyrics.share

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.model.LyricsLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Renders an anonymized local Liquid Glass styled Lyrics Excerpt Share Card PNG
 * into `cacheDir/shared_lyrics/` and shares it via Android's standard `ACTION_SEND` chooser.
 * Enforces an excerpt cap (`MAX_SELECTED_LINES = 6`) respecting lyrics sharing boundaries.
 */
object LyricsShareCardHelper {

    const val MAX_SELECTED_LINES = 6
    private const val CARD_WIDTH = 1080
    private const val PADDING = 72f

    suspend fun renderAndShareLyricCard(
        context: Context,
        song: Song,
        selectedLines: List<LyricsLine>,
        accentColorArgb: Int,
        includeTranslations: Boolean
    ): Boolean {
        val excerpt = selectedLines.filter { it.text.isNotBlank() }.take(MAX_SELECTED_LINES)
        if (excerpt.isEmpty()) return false

        val pngFile = withContext(Dispatchers.IO) {
            val bitmap = renderCardBitmap(
                context = context,
                song = song,
                lines = excerpt,
                accentColorArgb = accentColorArgb,
                includeTranslations = includeTranslations
            )
            try {
                val shareDir = File(context.cacheDir, "shared_lyrics").apply { mkdirs() }
                val outFile = File(shareDir, "lofiq_lyrics_card.png")
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
                }
                outFile
            } finally {
                bitmap.recycle()
            }
        }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pngFile)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "${song.title} — ${song.artist}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share Lyrics Card").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        return true
    }

    internal fun renderCardBitmap(
        context: Context,
        song: Song,
        lines: List<LyricsLine>,
        accentColorArgb: Int,
        includeTranslations: Boolean
    ): Bitmap {
        val textWidth = (CARD_WIDTH - PADDING * 2).toInt()
        val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 52f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val transPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 210, 220, 235)
            textSize = 34f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }

        val layouts = lines.map { line ->
            val mainLayout = StaticLayout.Builder.obtain(line.text, 0, line.text.length, lyricPaint, textWidth)
                .setAlignment(if (line.isRtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(8f, 1.08f)
                .build()
            val tx = if (includeTranslations && !line.translation.isNullOrBlank()) {
                StaticLayout.Builder.obtain(line.translation, 0, line.translation.length, transPaint, textWidth)
                    .setAlignment(if (line.isRtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(4f, 1.05f)
                    .build()
            } else null
            mainLayout to tx
        }

        val bodyHeight = layouts.sumOf { (main, tx) ->
            main.height + (tx?.let { it.height + 10 } ?: 0) + 28
        }
        val cardHeight = (240 + bodyHeight + 230).coerceIn(720, 1920)

        val bitmap = Bitmap.createBitmap(CARD_WIDTH, cardHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // Rich atmospheric gradient background
        val r = Color.red(accentColorArgb)
        val g = Color.green(accentColorArgb)
        val b = Color.blue(accentColorArgb)
        val topTint = Color.rgb((r * 0.28f).toInt(), (g * 0.28f).toInt(), (b * 0.28f).toInt().coerceAtLeast(18))
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, CARD_WIDTH.toFloat(), cardHeight.toFloat(),
                intArrayOf(topTint, Color.rgb(16, 17, 24), Color.rgb(10, 10, 16)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), cardHeight.toFloat(), bgPaint)

        // Inner Liquid Glass frosted frame
        val frameRect = RectF(32f, 32f, CARD_WIDTH - 32f, cardHeight - 32f)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(28, 255, 255, 255)
        }
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = Color.argb(64, 255, 255, 255)
        }
        canvas.drawRoundRect(frameRect, 48f, 48f, fillPaint)
        canvas.drawRoundRect(frameRect, 48f, 48f, rimPaint)

        // Header: LofiQ Music mark
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 255, 255, 255)
            textSize = 30f
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("LOFIQ MUSIC", PADDING, 118f, brandPaint)

        // Selected Lyric Excerpt
        var y = 200f
        for ((main, tx) in layouts) {
            canvas.save()
            canvas.translate(PADDING, y)
            main.draw(canvas)
            canvas.restore()
            y += main.height
            if (tx != null) {
                y += 10f
                canvas.save()
                canvas.translate(PADDING, y)
                tx.draw(canvas)
                canvas.restore()
                y += tx.height
            }
            y += 28f
        }

        // Footer: Artwork + Song Title & Artist
        val footerTop = (cardHeight - 168).toFloat()
        val thumbSize = 96f
        val artworkUrl = song.highResArtworkUrl.ifBlank { song.artworkUrl }
        val artBmp = loadArtworkSync(context, artworkUrl)
        val thumbRect = RectF(PADDING, footerTop, PADDING + thumbSize, footerTop + thumbSize)
        if (artBmp != null) {
            val scaled = Bitmap.createScaledBitmap(artBmp, thumbSize.toInt(), thumbSize.toInt(), true)
            canvas.drawBitmap(scaled, null, thumbRect, null)
            if (scaled !== artBmp) scaled.recycle()
            artBmp.recycle()
        } else {
            val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(90, r, g, b)
            }
            canvas.drawRoundRect(thumbRect, 18f, 18f, fallbackPaint)
        }

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val artistPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 220, 224, 232)
            textSize = 28f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val metaX = PADDING + thumbSize + 24f
        canvas.drawText(ellipsize(song.title, titlePaint, CARD_WIDTH - metaX - PADDING), metaX, footerTop + 42f, titlePaint)
        canvas.drawText(ellipsize(song.artist, artistPaint, CARD_WIDTH - metaX - PADDING), metaX, footerTop + 82f, artistPaint)

        return bitmap
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var trimmed = text
        while (trimmed.isNotEmpty() && paint.measureText("$trimmed…") > maxWidth) {
            trimmed = trimmed.dropLast(1)
        }
        return "$trimmed…"
    }

    private fun loadArtworkSync(context: Context, artworkUrl: String): Bitmap? {
        if (artworkUrl.isBlank()) return null
        return runCatching {
            when {
                artworkUrl.startsWith("http://") || artworkUrl.startsWith("https://") -> {
                    var conn: HttpURLConnection? = null
                    try {
                        conn = (URL(artworkUrl).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 3000
                            readTimeout = 4000
                        }
                        val bytes = conn.inputStream.use { it.readBytes() }
                        decodeSampledBitmapFromBytes(bytes, reqSizePx = 192)
                    } finally {
                        conn?.disconnect()
                    }
                }
                artworkUrl.startsWith("content://") -> {
                    val uri = android.net.Uri.parse(artworkUrl)
                    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, boundsOpts)
                    }
                    val decodeOpts = BitmapFactory.Options().apply {
                        inSampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, 192, 192)
                    }
                    context.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, decodeOpts)
                    }
                }
                else -> {
                    val f = File(artworkUrl.removePrefix("file://"))
                    if (!f.isFile) return null
                    val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(f.absolutePath, boundsOpts)
                    val decodeOpts = BitmapFactory.Options().apply {
                        inSampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, 192, 192)
                    }
                    BitmapFactory.decodeFile(f.absolutePath, decodeOpts)
                }
            }
        }.getOrNull()
    }

    private fun decodeSampledBitmapFromBytes(bytes: ByteArray, reqSizePx: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, reqSizePx, reqSizePx)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    private fun calculateInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (width > reqWidth || height > reqHeight) {
            val halfWidth = width / 2
            val halfHeight = height / 2
            while (halfWidth / inSampleSize >= reqWidth && halfHeight / inSampleSize >= reqHeight) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }
}
