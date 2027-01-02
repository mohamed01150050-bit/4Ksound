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

// Silhouettes in a 200 x 120 box: a start point, then curves.
private val WHALE = floatArrayOf(12f, 62f, 18f, 28f, 70f, 18f, 112f, 34f, 138f, 44f, 152f, 60f, 166f, 54f, 172f, 50f, 170f, 38f, 158f, 30f, 174f, 28f, 182f, 34f, 183f, 42f, 186f, 32f, 194f, 26f, 200f, 28f, 198f, 42f, 190f, 50f, 182f, 52f, 176f, 74f, 150f, 88f, 112f, 88f, 104f, 100f, 92f, 110f, 76f, 112f, 84f, 102f, 84f, 94f, 82f, 88f, 48f, 86f, 18f, 80f, 12f, 62f)
private val CAT = floatArrayOf(70f, 118f, 52f, 112f, 52f, 82f, 72f, 64f, 66f, 58f, 62f, 48f, 64f, 38f, 64f, 30f, 62f, 16f, 64f, 10f, 70f, 14f, 76f, 20f, 80f, 24f, 86f, 22f, 94f, 22f, 100f, 24f, 104f, 20f, 110f, 14f, 116f, 10f, 118f, 18f, 116f, 30f, 116f, 38f, 118f, 50f, 112f, 58f, 106f, 62f, 126f, 76f, 130f, 100f, 122f, 112f, 140f, 116f, 160f, 108f, 158f, 90f, 164f, 88f, 170f, 94f, 168f, 104f, 164f, 122f, 130f, 124f, 110f, 118f, 96f, 120f, 82f, 120f, 70f, 118f)

/** Names of the drawn wallpapers; number 1 is the first one here. */
val WALL_NAMES = listOf("متدرج", "فضاء ونجوم", "البحر", "الجبال", "الغروب", "نيون", "الحوت", "القطة والقمر", "الشفق", "الغابة", "المطر", "دواير")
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

    private fun shape(canvas: Canvas, points: FloatArray, left: Float, top: Float, scale: Float, color: String) {
        val path = Path()
        path.moveTo(left + points[0] * scale, top + points[1] * scale)
        var i = 2
        while (i + 5 < points.size) {
            path.cubicTo(
                left + points[i] * scale, top + points[i + 1] * scale,
                left + points[i + 2] * scale, top + points[i + 3] * scale,
                left + points[i + 4] * scale, top + points[i + 5] * scale
            )
            i += 6
        }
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
            7 -> {
                sky(canvas, "#1D8FC4", "#021526")
                dots(canvas, 70, "#55FFFFFF", 2.6f * unit, 1f)
                val scale = w * 0.82f / 200f
                shape(canvas, WHALE, w * 0.09f, h * 0.42f, scale, "#CC03101F")
                paint.color = Color.parseColor("#E0F2FE")
                canvas.drawCircle(w * 0.09f + 35f * scale, h * 0.42f + 60f * scale, 3f * unit, paint)
                shape(canvas, WHALE, w * 0.55f, h * 0.2f, scale * 0.35f, "#7703101F")
            }
            8 -> {
                sky(canvas, "#1E1145", "#C2567A")
                dots(canvas, 70, "#DDFFFFFF", 1.4f * unit, 0.5f)
                paint.color = Color.parseColor("#FEF3C7")
                canvas.drawCircle(w * 0.62f, h * 0.56f, 88f * unit, paint)
                val scale = w * 0.5f / 100f
                shape(canvas, CAT, w * 0.62f - 100f * scale, h * 0.56f - 50f * scale, scale, "#12081F")
                paint.color = Color.parseColor("#12081F")
                canvas.drawRect(0f, h * 0.56f + 68f * scale, w, h, paint)
            }
            9 -> {
                sky(canvas, "#020617", "#0F2A35")
                dots(canvas, 90, "#BBFFFFFF", 1.3f * unit, 0.7f)
                land(canvas, 0.26f, 0.08f, 2, "#3322C55E", true)
                land(canvas, 0.36f, 0.1f, 3, "#332DD4BF", true)
                land(canvas, 0.46f, 0.09f, 2, "#22A855F7", true)
                land(canvas, 0.84f, 0.05f, 4, "#04121A", false)
            }
            10 -> {
                sky(canvas, "#A7D7C5", "#1F4D3A")
                val random = java.util.Random(11L)
                for ((row, color) in listOf(0.62f to "#3F7A5C", 0.76f to "#275740", 0.92f to "#0F2E22").withIndex()) {
                    val (base, tone) = color
                    paint.color = Color.parseColor(tone)
                    var x = -20f * unit
                    while (x < w + 20f * unit) {
                        val tall = (60f + random.nextFloat() * 60f + row * 20f) * unit
                        val tree = Path()
                        tree.moveTo(x, h * base)
                        tree.lineTo(x + 22f * unit, h * base - tall)
                        tree.lineTo(x + 44f * unit, h * base)
                        tree.close()
                        canvas.drawPath(tree, paint)
                        x += 30f * unit
                    }
                    canvas.drawRect(0f, h * base - 1f, w, h, paint)
                }
            }
            11 -> {
                sky(canvas, "#1E293B", "#0B1220")
                val random = java.util.Random(5L)
                paint.strokeWidth = 1.6f * unit
                paint.color = Color.parseColor("#667DD3FC")
                for (i in 0 until 160) {
                    val x = random.nextFloat() * w * 1.1f
                    val y = random.nextFloat() * h
                    canvas.drawLine(x, y, x - 5f * unit, y + 22f * unit, paint)
                }
            }
            12 -> {
                sky(canvas, "#1F1147", "#3B0764")
                val random = java.util.Random(3L)
                val tones = listOf("#33F472B6", "#3338BDF8", "#33A78BFA", "#33FACC15")
                for (i in 0 until 26) {
                    paint.color = Color.parseColor(tones[i % tones.size])
                    canvas.drawCircle(random.nextFloat() * w, random.nextFloat() * h, (20f + random.nextFloat() * 70f) * unit, paint)
                }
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
