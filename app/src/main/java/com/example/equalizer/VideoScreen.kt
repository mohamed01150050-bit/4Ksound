package com.example.equalizer

import android.app.Activity
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView

/** The full screen video player with its own buttons and finger gestures. */
class VideoScreen(
    private val activity: Activity,
    private val videos: List<Video>,
    start: Int,
    private val onClose: () -> Unit
) : FrameLayout(activity) {

    private val ui = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val screen = VideoView(activity)
    private val look = LOOKS[activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("look", 0).coerceIn(0, LOOKS.size - 1)]
    private val accent = Color.parseColor(look.accent)
    private val level = LevelView(activity, accent)
    private val ring = View(activity)
    private val pulse = mutableListOf<ObjectAnimator>()
    private var shown = false
    private var closing = false
    private val top = LinearLayout(activity)
    private val bottom = LinearLayout(activity)
    private val hint = TextView(activity)
    private val title = TextView(activity)
    private val time = TextView(activity)
    private val seek = SeekBar(activity)
    private lateinit var playBtn: IconView
    private lateinit var unlockBtn: Button

    private var index = start
    private var resumeAt = 0      // where to continue when the video (re)loads
    private var wantPlay = true
    private var loaded = false
    private var locked = false
    private var fill = false
    private var landscape = false
    private var dragging = false
    private var videoW = 0
    private var videoH = 0

    // Finger state for taps and swipes.
    private var downX = 0f
    private var downY = 0f
    private var swiping = false
    private var startLevel = 0f
    private var lastTap = 0L
    private var lastTapRight = false

    private val tick = object : Runnable {
        override fun run() {
            sync()
            ui.postDelayed(this, 500L)
        }
    }
    private val hide = Runnable { showControls(false) }
    private val hideHint = Runnable { hint.visibility = View.GONE }
    private val singleTap = Runnable {
        if (locked) flashUnlock() else showControls(!shown)
    }
    private val hideUnlock = Runnable { unlockBtn.visibility = View.GONE }
    private val hideLevel = Runnable { level.visibility = View.GONE }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private fun timeText(ms: Int): String {
        val total = ms / 1000
        return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
    }

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun icon(kind: Int, onClick: () -> Unit) = IconView(activity, kind).apply {
        background = circle(Color.parseColor("#33FFFFFF"))
        pressEffect(this)
        setOnClickListener {
            onClick()
            keepControls()
        }
    }

    private fun slot(view: View, size: Int): FrameLayout {
        val box = FrameLayout(activity)
        box.clipChildren = false
        box.addView(view, LayoutParams(dp(size), dp(size), Gravity.CENTER))
        return box
    }

    init {
        setBackgroundColor(Color.BLACK)
        keepScreenOn = true
        addView(screen, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))

        // A clear sheet above the picture catches the finger.
        val touch = View(activity)
        touch.setOnTouchListener { _, event -> onFinger(event) }
        addView(touch, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.background = GradientDrawable().apply {
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            colors = intArrayOf(Color.parseColor("#DD000000"), Color.TRANSPARENT)
        }
        top.layoutDirection = View.LAYOUT_DIRECTION_LTR
        top.setPadding(dp(8), dp(8), dp(8), dp(24))
        fun small() = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(6) }
        top.addView(icon(IconView.CLOSE) { close() }, small())
        title.textSize = 14f
        title.setTextColor(Color.WHITE)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        top.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(icon(IconView.LOCK) { lock(true) }, small())
        top.addView(icon(IconView.FILL) {
            fill = !fill
            fitPicture()
            say(if (fill) "ملء الشاشة" else "الحجم الأصلي")
        }, small())
        top.addView(icon(IconView.ROTATE) { rotate() }, small())
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        bottom.orientation = LinearLayout.VERTICAL
        bottom.background = GradientDrawable().apply {
            orientation = GradientDrawable.Orientation.BOTTOM_TOP
            colors = intArrayOf(Color.parseColor("#EE000000"), Color.TRANSPARENT)
        }
        bottom.layoutDirection = View.LAYOUT_DIRECTION_LTR
        bottom.setPadding(dp(8), dp(28), dp(8), dp(12))
        bottom.clipChildren = false
        seek.progressTintList = ColorStateList.valueOf(accent)
        seek.thumbTintList = ColorStateList.valueOf(accent)
        seek.progressBackgroundTintList = ColorStateList.valueOf(Color.WHITE)
        seek.scaleY = 1.4f
        time.textSize = 12f
        time.setTextColor(Color.WHITE)
        time.gravity = Gravity.CENTER
        bottom.addView(time)
        seek.setPadding(dp(14), dp(10), dp(14), dp(10))
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                dragging = true
                ui.removeCallbacks(hide)
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                dragging = false
                if (loaded) screen.seekTo(seekBar?.progress ?: 0)
                keepControls()
            }
        })
        bottom.addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(activity)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        row.clipChildren = false
        fun cell() = LinearLayout.LayoutParams(0, dp(96), 1f)
        row.addView(slot(icon(IconView.PREVIOUS) { change(-1) }, 48), cell())
        row.addView(slot(icon(IconView.BACK10) { jump(-10_000) }, 52), cell())
        // The big play button with a ring that spreads while the video runs.
        playBtn = icon(IconView.PLAY) { toggle() }
        playBtn.background = circle(accent)
        playBtn.tint = Color.parseColor(look.onAccent)
        ring.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(dp(2), accent)
        }
        ring.alpha = 0f
        val middle = slot(ring, 70)
        middle.addView(playBtn, LayoutParams(dp(70), dp(70), Gravity.CENTER))
        row.addView(middle, cell())
        row.addView(slot(icon(IconView.FORWARD10) { jump(10_000) }, 52), cell())
        row.addView(slot(icon(IconView.NEXT) { change(1) }, 48), cell())
        bottom.addView(row)
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        top.visibility = View.GONE
        bottom.visibility = View.GONE
        for ((property, from, to) in listOf(Triple("scaleX", 1f, 1.35f), Triple("scaleY", 1f, 1.35f), Triple("alpha", 0.8f, 0f))) {
            val animator = ObjectAnimator.ofFloat(ring, property, from, to)
            animator.duration = 1400L
            animator.repeatCount = ValueAnimator.INFINITE
            pulse.add(animator)
        }

        level.visibility = View.GONE
        addView(level, LayoutParams(dp(56), dp(220), Gravity.CENTER))

        hint.textSize = 20f
        hint.setTextColor(Color.WHITE)
        hint.setBackgroundColor(Color.parseColor("#99000000"))
        hint.setPadding(dp(20), dp(12), dp(20), dp(12))
        hint.visibility = View.GONE
        addView(hint, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        unlockBtn = Button(activity)
        unlockBtn.text = "افتح القفل"
        unlockBtn.textSize = 16f
        unlockBtn.isAllCaps = false
        unlockBtn.setTextColor(Color.parseColor(look.onAccent))
        unlockBtn.background = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor(accent)
        }
        pressEffect(unlockBtn)
        unlockBtn.setOnClickListener { lock(false) }
        unlockBtn.visibility = View.GONE
        addView(unlockBtn, LayoutParams(dp(180), dp(52), Gravity.CENTER))

        screen.setOnPreparedListener { player ->
            loaded = true
            videoW = player.videoWidth
            videoH = player.videoHeight
            fitPicture()
            if (resumeAt > 0) screen.seekTo(resumeAt)
            if (wantPlay) screen.start()
            sync()
            keepControls()
        }
        screen.setOnCompletionListener {
            prefs.edit().remove(key()).apply()
            resumeAt = 0
            if (index < videos.size - 1) {
                index++
                load(0)
            } else {
                wantPlay = false
                showControls(true)
            }
        }
        screen.setOnErrorListener { _, _, _ ->
            loaded = false
            say("مش قادر أشغل الفيديو ده")
            true
        }

        goFullScreen()
        open(start)
        ui.post(tick)
        // Grows in from the middle.
        alpha = 0f
        scaleX = 0.8f
        scaleY = 0.8f
        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(280L).start()
    }

    private fun key() = "vpos_${videos[index].id}"

    /** Opens a video; if it was left in the middle, asks where to start. */
    private fun open(at: Int) {
        index = at
        val saved = prefs.getInt(key(), 0)
        if (saved <= 0) {
            load(0)
            return
        }
        screen.stopPlayback()
        loaded = false
        title.text = videos[index].title
        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(videos[index].title)
            .setMessage("كنت واقف عند ${timeText(saved)}")
            .setCancelable(false)
            .setPositiveButton("أكمل") { _, _ -> load(saved) }
            .setNegativeButton("من الأول") { _, _ -> load(0) }
            .show()
    }

    private fun load(from: Int) {
        loaded = false
        resumeAt = from
        wantPlay = true
        title.text = videos[index].title
        screen.setVideoURI(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, videos[index].id))
    }

    private fun remember() {
        if (!loaded) return
        val position = screen.currentPosition
        val length = screen.duration
        if (position > 5_000 && position < length - 5_000) prefs.edit().putInt(key(), position).apply()
        else prefs.edit().remove(key()).apply()
    }

    private fun change(by: Int) {
        val next = index + by
        if (next < 0 || next >= videos.size) {
            say(if (by > 0) "ده آخر فيديو" else "ده أول فيديو")
            return
        }
        remember()
        open(next)
    }

    private fun toggle() {
        if (!loaded) return
        if (screen.isPlaying) {
            screen.pause()
            wantPlay = false
        } else {
            screen.start()
            wantPlay = true
        }
        sync()
    }

    private fun jump(by: Int) {
        if (!loaded) return
        screen.seekTo((screen.currentPosition + by).coerceIn(0, maxOf(0, screen.duration)))
        say(if (by > 0) "⏩ 10 ثواني" else "⏪ 10 ثواني")
    }

    private fun beat(on: Boolean) {
        for (animator in pulse) {
            if (on && !animator.isStarted) animator.start()
            else if (!on && animator.isStarted) animator.cancel()
        }
        if (!on) ring.alpha = 0f
    }

    private fun sync() {
        if (!loaded) return
        playBtn.kind = if (screen.isPlaying) IconView.PAUSE else IconView.PLAY
        beat(screen.isPlaying)
        val position = screen.currentPosition
        seek.max = maxOf(1, screen.duration)
        if (!dragging) seek.progress = position
        time.text = "${timeText(position)} / ${timeText(screen.duration)}"
    }

    private fun say(text: String) {
        hint.text = text
        hint.visibility = View.VISIBLE
        ui.removeCallbacks(hideHint)
        ui.postDelayed(hideHint, 900L)
    }

    // The bars slide in from the top and the bottom.
    private fun slide(view: View, show: Boolean, from: Float) {
        view.animate().cancel()
        if (show) {
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
                view.alpha = 0f
                view.translationY = from
            }
            view.animate().alpha(1f).translationY(0f).setDuration(220L).withEndAction { }.start()
        } else if (view.visibility == View.VISIBLE) {
            view.animate().alpha(0f).translationY(from).setDuration(200L)
                .withEndAction { view.visibility = View.GONE }.start()
        }
    }

    private fun showControls(show: Boolean) {
        shown = show && !locked
        slide(top, shown, -dp(80).toFloat())
        slide(bottom, shown, dp(140).toFloat())
        ui.removeCallbacks(hide)
        if (show && wantPlay) ui.postDelayed(hide, 3500L)
    }

    private fun keepControls() {
        if (!locked && shown) showControls(true)
    }

    private fun lock(on: Boolean) {
        locked = on
        unlockBtn.visibility = View.GONE
        showControls(!on)
        if (on) {
            say("اللمس مقفول 🔒")
            flashUnlock()
        }
    }

    private fun flashUnlock() {
        unlockBtn.visibility = View.VISIBLE
        // It shakes so the eye finds it.
        ObjectAnimator.ofFloat(unlockBtn, "translationX", 0f, -30f, 30f, -18f, 18f, 0f).apply { duration = 420L }.start()
        unlockBtn.translationY = dp(120).toFloat()
        ui.removeCallbacks(hideUnlock)
        ui.postDelayed(hideUnlock, 2500L)
    }

    // ---- fingers: tap, double tap, and swipe up or down

    private fun onFinger(event: MotionEvent): Boolean {
        val right = event.x > width / 2f
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                swiping = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (locked) return true
                val dy = downY - event.y
                if (!swiping && kotlin.math.abs(dy) > dp(24) && kotlin.math.abs(dy) > kotlin.math.abs(event.x - downX)) {
                    swiping = true
                    downY = event.y
                    startLevel = if (downX > width / 2f) volumeLevel() else brightnessLevel()
                } else if (swiping) {
                    val value = (startLevel + dy / (height * 0.7f)).coerceIn(0f, 1f)
                    if (downX > width / 2f) setVolume(value) else setBrightness(value)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (swiping) return true
                val now = SystemClock.elapsedRealtime()
                if (!locked && now - lastTap < 300L && right == lastTapRight) {
                    ui.removeCallbacks(singleTap)
                    jump(if (right) 10_000 else -10_000)
                    ripple(event.x, event.y)
                    // A third quick tap jumps again.
                    lastTap = now
                } else {
                    lastTap = now
                    lastTapRight = right
                    ui.removeCallbacks(singleTap)
                    ui.postDelayed(singleTap, 300L)
                }
            }
        }
        return true
    }

    private fun ripple(x: Float, y: Float) {
        val wave = View(activity)
        wave.background = circle(Color.parseColor("#55FFFFFF"))
        val size = dp(220)
        addView(wave, LayoutParams(size, size, Gravity.TOP or Gravity.LEFT))
        wave.translationX = x - size / 2f
        wave.translationY = y - size / 2f
        wave.scaleX = 0.1f
        wave.scaleY = 0.1f
        wave.animate().scaleX(1f).scaleY(1f).alpha(0f).setDuration(450L)
            .withEndAction { removeView(wave) }.start()
    }

    private fun showLevel(symbol: String, value: Float) {
        level.set(symbol, value)
        level.visibility = View.VISIBLE
        ui.removeCallbacks(hideLevel)
        ui.postDelayed(hideLevel, 900L)
    }

    private fun close() {
        if (closing) return
        closing = true
        animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setDuration(200L).withEndAction { onClose() }.start()
    }

    private fun volumeLevel(): Float =
        audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
            maxOf(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))

    private fun setVolume(value: Float) {
        try {
            audio.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                Math.round(value * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0
            )
        } catch (_: Exception) {
        }
        showLevel("🔊", value)
    }

    private fun brightnessLevel(): Float {
        val now = activity.window.attributes.screenBrightness
        return if (now < 0f) 0.5f else now
    }

    private fun setBrightness(value: Float) {
        val settings = activity.window.attributes
        settings.screenBrightness = maxOf(0.02f, value)
        activity.window.attributes = settings
        showLevel("☀", value)
    }

    // ---- picture size, rotation, full screen

    private fun fitPicture() {
        val params = if (fill && videoW > 0 && videoH > 0 && width > 0 && height > 0) {
            val scale = maxOf(width.toFloat() / videoW, height.toFloat() / videoH)
            LayoutParams((videoW * scale).toInt(), (videoH * scale).toInt(), Gravity.CENTER)
        } else {
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
        }
        screen.layoutParams = params
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { fitPicture() }
    }

    private fun rotate() {
        landscape = !landscape
        activity.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    @Suppress("DEPRECATION")
    private fun goFullScreen() {
        activity.window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    // ---- called by the screen that shows this player

    fun back() {
        if (locked) flashUnlock() else close()
    }

    fun pauseVideo() {
        if (!loaded) return
        remember()
        resumeAt = screen.currentPosition
        screen.pause()
        wantPlay = false
        beat(false)
        showControls(true)
    }

    fun comeBack() {
        goFullScreen()
    }

    fun release() {
        remember()
        loaded = false
        ui.removeCallbacksAndMessages(null)
        beat(false)
        screen.stopPlayback()
        val settings = activity.window.attributes
        settings.screenBrightness = -1f
        activity.window.attributes = settings
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}

/** The player's icons, drawn so they all look alike. */
class IconView(context: Context, kind: Int) : View(context) {

    var kind = kind
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var tint = Color.WHITE

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun triangle(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        path.reset()
        path.moveTo(x1, y1)
        path.lineTo(x2, y2)
        path.lineTo(x3, y3)
        path.close()
        canvas.drawPath(path, paint)
    }

    private fun line(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float) {
        canvas.drawLine(x1, y1, x2, y2, paint)
    }

    override fun onDraw(canvas: Canvas) {
        // Everything is drawn in a square of 24 units in the middle.
        val u = minOf(width, height) * 0.6f / 24f
        val left = width / 2f - 12f * u
        val top = height / 2f - 12f * u
        fun x(v: Float) = left + v * u
        fun y(v: Float) = top + v * u
        paint.color = tint
        paint.style = Paint.Style.FILL
        paint.strokeWidth = 2.2f * u
        paint.textSize = 9f * u
        paint.textAlign = Paint.Align.CENTER
        when (kind) {
            CLOSE -> {
                line(canvas, x(5f), y(5f), x(19f), y(19f))
                line(canvas, x(19f), y(5f), x(5f), y(19f))
            }
            PLAY -> triangle(canvas, x(7f), y(4f), x(21f), y(12f), x(7f), y(20f))
            PAUSE -> {
                canvas.drawRect(x(6f), y(4f), x(10f), y(20f), paint)
                canvas.drawRect(x(14f), y(4f), x(18f), y(20f), paint)
            }
            PREVIOUS -> {
                canvas.drawRect(x(4f), y(5f), x(7f), y(19f), paint)
                triangle(canvas, x(20f), y(5f), x(8f), y(12f), x(20f), y(19f))
            }
            NEXT -> {
                canvas.drawRect(x(17f), y(5f), x(20f), y(19f), paint)
                triangle(canvas, x(4f), y(5f), x(16f), y(12f), x(4f), y(19f))
            }
            BACK10 -> {
                triangle(canvas, x(11f), y(2f), x(4f), y(7f), x(11f), y(12f))
                triangle(canvas, x(19f), y(2f), x(12f), y(7f), x(19f), y(12f))
                canvas.drawText("10", x(12f), y(23f), paint)
            }
            FORWARD10 -> {
                triangle(canvas, x(5f), y(2f), x(12f), y(7f), x(5f), y(12f))
                triangle(canvas, x(13f), y(2f), x(20f), y(7f), x(13f), y(12f))
                canvas.drawText("10", x(12f), y(23f), paint)
            }
            LOCK -> {
                canvas.drawRect(x(5f), y(11f), x(19f), y(21f), paint)
                paint.style = Paint.Style.STROKE
                canvas.drawCircle(x(12f), y(9f), 4.5f * u, paint)
            }
            FILL -> {
                for ((cx, cy) in listOf(3f to 3f, 21f to 3f, 3f to 21f, 21f to 21f)) {
                    line(canvas, x(cx), y(cy), x(if (cx < 12f) 10f else 14f), y(cy))
                    line(canvas, x(cx), y(cy), x(cx), y(if (cy < 12f) 10f else 14f))
                }
            }
            ROTATE -> {
                paint.style = Paint.Style.STROKE
                canvas.drawCircle(x(12f), y(12f), 8f * u, paint)
                paint.style = Paint.Style.FILL
                triangle(canvas, x(15f), y(1f), x(23f), y(8f), x(14f), y(10f))
            }
        }
    }

    companion object {
        const val CLOSE = 0
        const val PLAY = 1
        const val PAUSE = 2
        const val PREVIOUS = 3
        const val NEXT = 4
        const val BACK10 = 5
        const val FORWARD10 = 6
        const val LOCK = 7
        const val FILL = 8
        const val ROTATE = 9
    }
}

/** A standing bar that shows the volume or the brightness while swiping. */
class LevelView(context: Context, private val color: Int) : View(context) {

    private var symbol = ""
    private var value = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun set(symbol: String, value: Float) {
        this.symbol = symbol
        this.value = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val top = h * 0.17f
        val bottom = h * 0.83f
        paint.color = Color.parseColor("#AA000000")
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.color = Color.parseColor("#55FFFFFF")
        canvas.drawRect(w * 0.4f, top, w * 0.6f, bottom, paint)
        paint.color = color
        canvas.drawRect(w * 0.4f, bottom - (bottom - top) * value, w * 0.6f, bottom, paint)
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = w * 0.38f
        canvas.drawText(symbol, w / 2f, h * 0.12f, paint)
        paint.textSize = w * 0.25f
        canvas.drawText("${Math.round(value * 100)}%", w / 2f, h * 0.93f, paint)
    }
}
