package com.example.equalizer

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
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
    private val top = LinearLayout(activity)
    private val bottom = LinearLayout(activity)
    private val hint = TextView(activity)
    private val title = TextView(activity)
    private val time = TextView(activity)
    private val seek = SeekBar(activity)
    private lateinit var playBtn: Button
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
        if (locked) flashUnlock() else showControls(top.visibility != View.VISIBLE)
    }
    private val hideUnlock = Runnable { unlockBtn.visibility = View.GONE }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private fun timeText(ms: Int): String {
        val total = ms / 1000
        return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
    }

    private fun button(text: String, size: Float, onClick: () -> Unit) = Button(activity).apply {
        this.text = text
        textSize = size
        isAllCaps = false
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(0, 0, 0, 0)
        setBackgroundColor(Color.TRANSPARENT)
        setTextColor(Color.WHITE)
        pressEffect(this)
        setOnClickListener {
            onClick()
            keepControls()
        }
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
        top.setBackgroundColor(Color.parseColor("#88000000"))
        top.layoutDirection = View.LAYOUT_DIRECTION_LTR
        top.addView(button("✕", 20f) { onClose() }, LinearLayout.LayoutParams(dp(52), dp(52)))
        title.textSize = 14f
        title.setTextColor(Color.WHITE)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        top.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(button("🔒", 18f) { lock(true) }, LinearLayout.LayoutParams(dp(48), dp(52)))
        top.addView(button("⤢", 22f) {
            fill = !fill
            fitPicture()
            say(if (fill) "ملء الشاشة" else "الحجم الأصلي")
        }, LinearLayout.LayoutParams(dp(48), dp(52)))
        top.addView(button("⟳", 22f) { rotate() }, LinearLayout.LayoutParams(dp(48), dp(52)))
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        bottom.orientation = LinearLayout.VERTICAL
        bottom.setBackgroundColor(Color.parseColor("#88000000"))
        bottom.layoutDirection = View.LAYOUT_DIRECTION_LTR
        bottom.setPadding(dp(8), dp(4), dp(8), dp(10))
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
        val size = LinearLayout.LayoutParams(0, dp(56), 1f)
        row.addView(button("⏮", 24f) { change(-1) }, size)
        row.addView(button("⏪ 10", 15f) { jump(-10_000) }, LinearLayout.LayoutParams(0, dp(56), 1f))
        playBtn = button("⏸", 32f) { toggle() }
        row.addView(playBtn, LinearLayout.LayoutParams(0, dp(56), 1f))
        row.addView(button("10 ⏩", 15f) { jump(10_000) }, LinearLayout.LayoutParams(0, dp(56), 1f))
        row.addView(button("⏭", 24f) { change(1) }, LinearLayout.LayoutParams(0, dp(56), 1f))
        bottom.addView(row)
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        hint.textSize = 20f
        hint.setTextColor(Color.WHITE)
        hint.setBackgroundColor(Color.parseColor("#99000000"))
        hint.setPadding(dp(20), dp(12), dp(20), dp(12))
        hint.visibility = View.GONE
        addView(hint, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        unlockBtn = button("🔓 افتح القفل", 16f) { lock(false) }
        unlockBtn.setBackgroundColor(Color.parseColor("#99000000"))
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

    private fun sync() {
        if (!loaded) return
        playBtn.text = if (screen.isPlaying) "⏸" else "▶"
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

    private fun showControls(show: Boolean) {
        val state = if (show && !locked) View.VISIBLE else View.GONE
        top.visibility = state
        bottom.visibility = state
        ui.removeCallbacks(hide)
        if (show && wantPlay) ui.postDelayed(hide, 3500L)
    }

    private fun keepControls() {
        if (!locked && top.visibility == View.VISIBLE) showControls(true)
    }

    private fun lock(on: Boolean) {
        locked = on
        unlockBtn.visibility = View.GONE
        showControls(!on)
        if (on) say("اللمس مقفول 🔒")
    }

    private fun flashUnlock() {
        unlockBtn.visibility = View.VISIBLE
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
                    val level = (startLevel + dy / (height * 0.7f)).coerceIn(0f, 1f)
                    if (downX > width / 2f) setVolume(level) else setBrightness(level)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (swiping) return true
                val now = SystemClock.elapsedRealtime()
                if (!locked && now - lastTap < 300L && right == lastTapRight) {
                    ui.removeCallbacks(singleTap)
                    jump(if (right) 10_000 else -10_000)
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

    private fun volumeLevel(): Float =
        audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
            maxOf(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))

    private fun setVolume(level: Float) {
        try {
            audio.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                Math.round(level * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0
            )
        } catch (_: Exception) {
        }
        say("🔊 ${Math.round(level * 100)}%")
    }

    private fun brightnessLevel(): Float {
        val now = activity.window.attributes.screenBrightness
        return if (now < 0f) 0.5f else now
    }

    private fun setBrightness(level: Float) {
        val settings = activity.window.attributes
        settings.screenBrightness = maxOf(0.02f, level)
        activity.window.attributes = settings
        say("☀ ${Math.round(level * 100)}%")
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
        if (locked) flashUnlock() else onClose()
    }

    fun pauseVideo() {
        if (!loaded) return
        remember()
        resumeAt = screen.currentPosition
        screen.pause()
        wantPlay = false
        showControls(true)
    }

    fun comeBack() {
        goFullScreen()
    }

    fun release() {
        remember()
        loaded = false
        ui.removeCallbacksAndMessages(null)
        screen.stopPlayback()
        val settings = activity.window.attributes
        settings.screenBrightness = -1f
        activity.window.attributes = settings
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}
