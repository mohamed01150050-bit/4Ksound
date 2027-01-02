package com.example.equalizer

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.ImageView
import java.io.File
import java.io.FileOutputStream

/** Names of the drawn wallpapers; number 1 is the first one here. */
val WALL_NAMES = listOf("متدرج", "فضاء ونجوم", "البحر", "الجبال", "الغروب", "نيون")
val DIM_NAMES = listOf("خفيف", "متوسط", "غامق")

/** 0 = none, -1 = a picture from the phone, 1.. = drawn. */
fun wallKind(prefs: SharedPreferences): Int = prefs.getInt("wall", 0)

fun wallSignature(prefs: SharedPreferences): String =
    "${wallKind(prefs)}/${prefs.getInt("wall_dim", 1)}/${prefs.getInt("wall_stamp", 0)}"

private fun photoFile(context: Context) = File(context.filesDir, "wallpaper.jpg")

/** The view to put behind the screen, or null when there is no wallpaper. */
fun makeWallpaper(context: Context, prefs: SharedPreferences): View? {
    val kind = wallKind(prefs)
    if (kind > 0) return WallpaperView(context, kind)
    if (kind == 0) return null
    val picture = BitmapFactory.decodeFile(photoFile(context).absolutePath) ?: return null
    return ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setImageBitmap(picture)
    }
}

/** Keeps a smaller copy of the chosen picture inside the app. */
fun saveWallpaperPhoto(context: Context, uri: Uri): Boolean = try {
    val picture: Bitmap? = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            if (longest > 1600) {
                decoder.setTargetSize(info.size.width * 1600 / longest, info.size.height * 1600 / longest)
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        val options = BitmapFactory.Options()
        options.inSampleSize = 2
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }
    if (picture == null) {
        false
    } else {
        FileOutputStream(photoFile(context)).use { picture.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    }
} catch (_: Exception) {
    false
}

/** Wallpapers drawn by the app itself. */
class WallpaperView(context: Context, private val kind: Int) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun sky(canvas: Canvas, top: String, bottom: String) {
        paint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(), Color.parseColor(top), Color.parseColor(bottom), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
    }

    // The same "random" places every time, so the picture does not jump.
    private fun dots(canvas: Canvas, count: Int, color: String, biggest: Float, lowest: Float) {
        val random = java.util.Random(7L + kind)
        paint.color = Color.parseColor(color)
        for (i in 0 until count) {
            val size = (0.3f + random.nextFloat()) * biggest
            canvas.drawCircle(random.nextFloat() * width, random.nextFloat() * height * lowest, size, paint)
        }
    }

    // A filled line of hills or waves across the screen.
    private fun land(canvas: Canvas, start: Float, rise: Float, steps: Int, color: String, smooth: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val path = Path()
        path.moveTo(0f, h * start)
        val step = w / steps
        for (i in 0 until steps) {
            val up = if (i % 2 == 0) -rise * h else rise * h * 0.4f
            if (smooth) {
                path.quadTo(step * i + step / 2f, h * start + up, step * (i + 1), h * start)
            } else {
                path.lineTo(step * i + step / 2f, h * start + up * 2f)
                path.lineTo(step * (i + 1), h * start)
            }
        }
        path.lineTo(w, h)
        path.lineTo(0f, h)
        path.close()
        paint.color = Color.parseColor(color)
        canvas.drawPath(path, paint)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val unit = w / 360f
        when (kind) {
            1 -> {
                paint.shader = LinearGradient(
                    0f, 0f, w, h, Color.parseColor("#7C3AED"), Color.parseColor("#06B6D4"), Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, paint)
                paint.shader = null
            }
            2 -> {
                sky(canvas, "#02010A", "#1E1B4B")
                dots(canvas, 180, "#FFFFFF", 1.6f * unit, 1f)
                paint.color = Color.parseColor("#F59E0B")
                canvas.drawCircle(w * 0.76f, h * 0.22f, 42f * unit, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 5f * unit
                paint.color = Color.parseColor("#FDE68A")
                canvas.drawLine(w * 0.76f - 66f * unit, h * 0.22f + 18f * unit, w * 0.76f + 66f * unit, h * 0.22f - 18f * unit, paint)
                paint.style = Paint.Style.FILL
            }
            3 -> {
                sky(canvas, "#38BDF8", "#02253F")
                land(canvas, 0.22f, 0.025f, 6, "#550EA5E9", true)
                land(canvas, 0.45f, 0.035f, 4, "#660369A1", true)
                land(canvas, 0.72f, 0.04f, 5, "#99023E63", true)
                dots(canvas, 60, "#66FFFFFF", 3f * unit, 1f)
            }
            4 -> {
                sky(canvas, "#0F172A", "#64748B")
                dots(canvas, 50, "#CCFFFFFF", 1.4f * unit, 0.4f)
                land(canvas, 0.62f, 0.1f, 3, "#475569", false)
                land(canvas, 0.74f, 0.07f, 5, "#1E293B", false)
                land(canvas, 0.88f, 0.03f, 4, "#0B1120", true)
            }
            5 -> {
                sky(canvas, "#3B0764", "#FB923C")
                paint.color = Color.parseColor("#FDE047")
                canvas.drawCircle(w * 0.5f, h * 0.64f, 70f * unit, paint)
                land(canvas, 0.70f, 0.03f, 3, "#7C2D12", true)
                land(canvas, 0.82f, 0.05f, 4, "#2A0A05", true)
            }
            else -> {
                sky(canvas, "#09001F", "#2E0249")
                paint.strokeWidth = 2f * unit
                paint.color = Color.parseColor("#F000FF")
                val horizon = h * 0.6f
                var gap = 8f * unit
                var y = horizon
                while (y < h) {
                    canvas.drawLine(0f, y, w, y, paint)
                    y += gap
                    gap *= 1.35f
                }
                paint.color = Color.parseColor("#00F0FF")
                for (i in -6..6) canvas.drawLine(w / 2f + i * 18f * unit, horizon, w / 2f + i * 110f * unit, h, paint)
                dots(canvas, 40, "#00F0FF", 1.5f * unit, 0.5f)
            }
        }
    }
}
