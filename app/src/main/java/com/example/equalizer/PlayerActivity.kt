package com.example.equalizer

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.view.animation.LinearInterpolator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.net.Uri
import android.provider.MediaStore
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val folder: String,
    val duration: Int,
    val albumId: Long,
    val added: Long
)

/** Keeps the screen below the notification bar and above the gesture bar. */
@Suppress("DEPRECATION")
fun keepClearOfSystemBars(view: View) {
    view.setOnApplyWindowInsetsListener { v, insets ->
        v.setPadding(
            insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
            insets.systemWindowInsetRight, insets.systemWindowInsetBottom
        )
        insets.consumeSystemWindowInsets()
    }
    view.post { view.requestApplyInsets() }
}

/** Buttons shrink a little while the finger is on them. */
@Suppress("ClickableViewAccessibility")
fun pressEffect(view: View) {
    view.setOnTouchListener { v, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(70L).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
        }
        false
    }
}

/** A new page rises into place. */
fun slideIn(view: View) {
    view.alpha = 0f
    view.translationY = 60f * view.resources.displayMetrics.density
    view.animate().alpha(1f).translationY(0f).setDuration(260L).start()
}

private val SORTS = arrayOf(
    "الاسم: أ ← ي", "الاسم: ي ← أ", "الأحدث الأول", "الأقدم الأول", "الفنان",
    "الألبوم", "الأطول الأول", "الأقصر الأول", "ترتيبي أنا ✋"
)
private const val MANUAL_SORT = 8

private class Playlist(var name: String, val ids: MutableList<Long>)

class Video(val id: Long, val title: String, val folder: String, val duration: Int)

/** One line in a list: a song, or a group (artist, album, folder). */
private class Row(
    val title: String,
    val sub: String,
    val icon: String,
    val track: Track? = null,
    val video: Long? = null,
    val onLong: (() -> Unit)? = null,
    val onClick: () -> Unit
)

private const val FAVORITES = "المفضلة"
private const val RECENT = "المضافة حديثاً"

private fun timeText(ms: Int): String {
    val total = ms / 1000
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

class PlayerActivity : AppCompatActivity() {

    private lateinit var look: Look
    private var lookIndex = 0
    private lateinit var frame: FrameLayout
    private lateinit var titleText: TextView
    private lateinit var backBtn: Button
    private lateinit var chips: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var miniBar: LinearLayout
    private lateinit var miniTitle: TextView
    private lateinit var miniArtist: TextView
    private lateinit var miniPlay: Button
    private val tabButtons = mutableListOf<Button>()

    private var tracks: List<Track> = emptyList()
    private var videos: List<Video> = emptyList()
    private var videoScreen: VideoScreen? = null
    private var shownScreen = ""
    private lateinit var sortBtn: Button
    private var wallShown = ""
    private val moving = mutableListOf<ObjectAnimator>()
    private val miniMoving = mutableListOf<ObjectAnimator>()
    private lateinit var miniExtra: LinearLayout
    private lateinit var miniSeek: SeekBar
    private lateinit var miniTime: TextView
    private var miniOpen = false
    private var miniDownY = 0f
    private var tab = 0        // 0 library, 1 playlists, 2 folders, 3 video, 4 me
    private var chip = 0       // 0 songs, 1 artists, 2 albums
    // Every tab remembers the folder or list left open in it.
    private val groups = arrayOfNulls<String>(5)
    private var group: String?
        get() = groups[tab]
        set(value) {
            groups[tab] = value
        }
    private var videoChip = 0  // 0 all videos, 1 folders
    // Where each list was scrolled to: first line and its offset.
    private val places = HashMap<String, Pair<Int, Int>>()
    private var listKey = ""
    private var query = ""
    private var searching = false
    private lateinit var searchRow: LinearLayout
    private lateinit var searchBox: EditText
    private lateinit var miniArt: ImageView
    private var nowArt: ImageView? = null
    private var nowFav: Button? = null
    private var shownTrack = -1L

    // Album pictures are read in the background and kept for reuse.
    private val artCache = LruCache<Long, Bitmap>(80)
    private val noArt = HashSet<Long>()
    private val artWorker = Executors.newSingleThreadExecutor()

    private var overlay: View? = null
    private var nowTitle: TextView? = null
    private var nowArtist: TextView? = null
    private var nowPlay: Button? = null
    private var nowSeek: SeekBar? = null
    private var nowTime: TextView? = null
    private var dragging = false

    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            syncPlayer()
            ui.postDelayed(this, 500L)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun col(hex: String): Int = Color.parseColor(hex)
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlayerService.shuffle = prefs.getBoolean("shuffle", false)
        PlayerService.repeat = prefs.getInt("repeat", 1).coerceIn(0, 2)
        restoreWhere()
        build()
        if (savedInstanceState == null) {
            showSplash()
            // Start the equalizer again if it was left on.
            if (prefs.getBoolean("was_on", false) && !MainActivity.EqualizerService.running) {
                try {
                    val intent = Intent(this, MainActivity.EqualizerService::class.java)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
                    else startService(intent)
                } catch (_: Exception) {
                }
            }
        }
        askPermissions()
        loadTracks()
        loadVideos()
    }

    // ---- screen

    private fun build() {
        lookIndex = prefs.getInt("look", 0).coerceIn(0, LOOKS.size - 1)
        look = LOOKS[lookIndex]
        overlay = null
        nowSeek = null
        tabButtons.clear()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        header.addView(flat("☰", 24f) { showSideMenu() }, LinearLayout.LayoutParams(dp(48), dp(44)))
        titleText = label("", 22f, look.text).apply { setPadding(dp(10), 0, dp(10), 0) }
        header.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        backBtn = flat("رجوع", 14f) {
            group = null
            render()
        }
        header.addView(backBtn, LinearLayout.LayoutParams(dp(72), dp(40)))
        sortBtn = flat("⇅", 22f) { showSort() }
        header.addView(sortBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        header.addView(flat("🔍", 20f) { toggleSearch() }, LinearLayout.LayoutParams(dp(48), dp(44)))
        root.addView(header)

        searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), dp(6))
            visibility = if (searching) View.VISIBLE else View.GONE
        }
        searchBox = EditText(this).apply {
            hint = "دوّر على أغنية أو فنان"
            maxLines = 1
            setSingleLine()
            setText(query)
            setTextColor(col(look.text))
            setHintTextColor(col(look.accent))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString()?.trim() ?: ""
                    render()
                }
            })
        }
        searchRow.addView(searchBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(flat("✕", 18f) { toggleSearch() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        root.addView(searchRow)

        chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), dp(6))
        }
        root.addView(chips)

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        buildMiniBar()
        root.addView(miniBar)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(col(look.surface))
        }
        listOf("🎵\nالمكتبة", "📋\nالقوايم", "📁\nمجلدات", "🎬\nالفيديو", "👤\nلي").forEachIndexed { index, name ->
            val button = flat(name, 13f) {
                // A second tap on the open tab goes back to its first page.
                if (index == tab) group = null
                tab = index
                render()
            }
            tabButtons.add(button)
            tabs.addView(button, LinearLayout.LayoutParams(0, dp(60), 1f))
        }
        root.addView(tabs)

        wallShown = wallSignature(prefs)
        val wall = makeWallpaper(this, prefs)
        frame = FrameLayout(this)
        frame.addView(root)
        keepClearOfSystemBars(frame)
        if (wall == null) {
            frame.setBackgroundColor(col(look.bg))
            setContentView(frame)
        } else {
            // The picture, then a veil in the look's colour so the words stay clear.
            val outer = FrameLayout(this).apply { setBackgroundColor(col(look.bg)) }
            outer.addView(wall)
            val strength = intArrayOf(0x55, 0x88, 0xBB)[prefs.getInt("wall_dim", 1).coerceIn(0, 2)]
            outer.addView(View(this).apply {
                setBackgroundColor((col(look.bg) and 0x00FFFFFF) or (strength shl 24))
            })
            outer.addView(frame)
            setContentView(outer)
        }
        shownTrack = -1L
        paintSystemBars()
        render()
    }

    // The small player: swipe it up for more, down to shrink it again.
    private fun buildMiniBar() {
        miniMoving.forEach { it.cancel() }
        miniMoving.clear()
        miniBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(col(look.surface))
                val r = dp(22).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(dp(1), col(look.line))
            }
            setPadding(dp(12), dp(4), dp(8), dp(6))
            clipChildren = false
            visibility = View.GONE
        }
        val handle = View(this).apply { background = card(look.line, look.line) }
        miniBar.addView(handle, LinearLayout.LayoutParams(dp(40), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(2)
        })

        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
        }
        miniArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = circle(col(look.bg), col(look.accent), 2)
            clipToOutline = true
        }
        line.addView(miniArt, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(10) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        miniTitle = oneLine(label("", 15f, look.text))
        miniArtist = oneLine(label("", 12f, look.accent))
        texts.addView(miniTitle)
        texts.addView(miniArtist)
        line.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val middle = FrameLayout(this).apply { clipChildren = false }
        val ring = View(this).apply {
            background = circle(Color.TRANSPARENT, col(look.accent), 2)
            alpha = 0f
        }
        middle.addView(ring, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER))
        miniPlay = flat("▶", 18f) { command(PlayerService.ACTION_TOGGLE) }
        miniPlay.background = circle(col(look.accent), col(look.accent), 1)
        miniPlay.setTextColor(col(look.onAccent))
        middle.addView(miniPlay, FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER))
        line.addView(middle, LinearLayout.LayoutParams(dp(64), dp(60)))
        val next = flat("⏭", 16f) { command(PlayerService.ACTION_NEXT) }
        next.background = circle(col(look.bg), col(look.line), 1)
        line.addView(next, LinearLayout.LayoutParams(dp(42), dp(42)))
        miniBar.addView(line)

        endless(miniArt, "rotation", 0f, 360f, 9_000L, miniMoving)
        endless(ring, "scaleX", 1f, 1.35f, 1500L, miniMoving)
        endless(ring, "scaleY", 1f, 1.35f, 1500L, miniMoving)
        endless(ring, "alpha", 0.8f, 0f, 1500L, miniMoving)

        miniExtra = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            visibility = if (miniOpen) View.VISIBLE else View.GONE
        }
        miniSeek = SeekBar(this).apply {
            setPadding(dp(14), dp(14), dp(14), dp(8))
            progressTintList = ColorStateList.valueOf(col(look.accent))
            thumbTintList = ColorStateList.valueOf(col(look.accent))
            progressBackgroundTintList = ColorStateList.valueOf(col(look.text))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    dragging = true
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    dragging = false
                    PlayerService.instance?.seekTo(seekBar?.progress ?: 0)
                }
            })
        }
        miniExtra.addView(miniSeek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        miniTime = label("", 12f, look.text).apply { gravity = Gravity.CENTER }
        miniExtra.addView(miniTime)
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun add(text: String, onClick: () -> Unit) {
            val button = flat(text, 14f, onClick)
            button.background = card(look.bg, look.line)
            buttons.addView(button, LinearLayout.LayoutParams(0, dp(40), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(2)) })
        }
        add("⏮") { command(PlayerService.ACTION_PREVIOUS) }
        add("⏪ 10") { skip(-10_000) }
        add("10 ⏩") { skip(10_000) }
        add("⏭") { command(PlayerService.ACTION_NEXT) }
        miniExtra.addView(buttons)
        miniBar.addView(miniExtra)

        miniBar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> miniDownY = event.rawY
                MotionEvent.ACTION_UP -> {
                    val moved = event.rawY - miniDownY
                    when {
                        moved < -dp(18) -> if (miniOpen) showNowPlaying() else openMini(true)
                        moved > dp(18) -> openMini(false)
                        else -> showNowPlaying()
                    }
                }
            }
            true
        }
    }

    private fun openMini(open: Boolean) {
        if (open == miniOpen) return
        miniOpen = open
        miniExtra.visibility = if (open) View.VISIBLE else View.GONE
        miniBar.translationY = dp(if (open) 60 else -20).toFloat()
        miniBar.animate().translationY(0f).setDuration(260L).start()
        syncPlayer()
    }

    private fun skip(by: Int) {
        val service = PlayerService.instance ?: return
        val length = PlayerService.current()?.duration ?: return
        service.seekTo((service.position() + by).coerceIn(0, length))
        syncPlayer()
    }

    private fun label(text: String, size: Float, color: String) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(Color.parseColor(color))
    }

    private fun oneLine(view: TextView): TextView {
        view.maxLines = 1
        view.ellipsize = TextUtils.TruncateAt.END
        return view
    }

    private fun flat(text: String, size: Float, onClick: () -> Unit) = Button(this).apply {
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
        setTextColor(col(look.text))
        pressEffect(this)
        setOnClickListener { onClick() }
    }

    private fun card(fill: String, stroke: String) = GradientDrawable().apply {
        setColor(col(fill))
        cornerRadius = dp(16).toFloat()
        setStroke(dp(1), col(stroke))
    }

    @Suppress("DEPRECATION")
    private fun paintSystemBars() {
        window.decorView.setBackgroundColor(col(look.bg))
        window.statusBarColor = if (wallKind(prefs) == 0) col(look.bg) else Color.TRANSPARENT
        window.navigationBarColor = col(look.surface)
        window.decorView.systemUiVisibility = if (look.light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
    }

    private fun showSplash() {
        val splash = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(col(look.bg))
            setOnClickListener { }
        }
        val logo = label("🎧", 72f, look.accent).apply { gravity = Gravity.CENTER }
        val name = label("AboGad Music", 30f, look.accent).apply { gravity = Gravity.CENTER }
        splash.addView(logo)
        splash.addView(name)
        frame.addView(splash)
        logo.scaleX = 0.2f
        logo.scaleY = 0.2f
        logo.animate().scaleX(1.15f).scaleY(1.15f).rotationBy(360f).setDuration(700L).start()
        name.alpha = 0f
        name.translationY = dp(40).toFloat()
        name.animate().alpha(1f).translationY(0f).setStartDelay(250L).setDuration(500L).start()
        splash.postDelayed({
            splash.animate().alpha(0f).setDuration(300L).withEndAction { frame.removeView(splash) }
        }, 1300L)
    }

    private fun render() {
        titleText.text = group ?: listOf("المكتبة", "قوايم التشغيل", "مجلدات", "الفيديو", "لي")[tab]
        backBtn.visibility = if (group != null && query.isEmpty()) View.VISIBLE else View.GONE
        tabButtons.forEachIndexed { index, button ->
            button.setTextColor(col(if (index == tab) look.accent else look.text))
        }

        rememberPlace()
        chips.removeAllViews()
        val videoTab = tab == 3
        chips.visibility = if ((tab == 0 || videoTab) && group == null && query.isEmpty()) View.VISIBLE else View.GONE
        val names = if (videoTab) listOf("كل الفيديوهات", "المجلدات") else listOf("الأغاني", "الفنانين", "الألبومات")
        names.forEachIndexed { index, name ->
            val button = flat(name, 13f) {
                if (videoTab) videoChip = index else chip = index
                render()
            }
            if (index == (if (videoTab) videoChip else chip)) {
                button.background = card(look.accent, look.accent)
                button.setTextColor(col(look.onAccent))
            } else {
                button.background = card(look.surface, look.line)
            }
            chips.addView(button, LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(6) })
        }

        sortBtn.visibility = if (canSort()) View.VISIBLE else View.GONE
        content.removeAllViews()
        val screenNow = "$tab/${if (tab == 3) videoChip else chip}/$group"
        if (screenNow != shownScreen) {
            shownScreen = screenNow
            slideIn(content)
        }
        when {
            query.isNotEmpty() -> content.addView(list(songs {
                it.title.contains(query, true) || it.artist.contains(query, true) || it.album.contains(query, true)
            }))
            tab == 4 -> content.addView(mePage())
            tab == 3 -> content.addView(videoPage())
            !hasAudioPermission() -> content.addView(message("محتاج إذن علشان أقرا أغاني موبايلك. دوس هنا.") { askPermissions() })
            tracks.isEmpty() -> content.addView(message("مفيش أغاني على الموبايل.") { loadTracks() })
            tab == 1 -> content.addView(list(if (group == null) playlistRows() else playlistSongs(group ?: "")))
            tab == 2 -> content.addView(list(if (group == null) groups({ it.folder }, "📁") else songs { it.folder == group }))
            group != null -> content.addView(list(songs { if (chip == 1) it.artist == group else it.album == group }))
            chip == 1 -> content.addView(list(groups({ it.artist }, "🎤")))
            chip == 2 -> content.addView(list(groups({ it.album }, "💿")))
            else -> content.addView(list(songs { true }))
        }
        listKey = "$screenNow/$query"
        places[listKey]?.let { (first, offset) ->
            (content.getChildAt(0) as? ListView)?.setSelectionFromTop(first, offset)
        }
    }

    private fun rememberPlace() {
        val list = content.getChildAt(0) as? ListView ?: return
        if (listKey.isNotEmpty()) places[listKey] = list.firstVisiblePosition to (list.getChildAt(0)?.top ?: 0)
    }

    // Kept for the next time the app is opened.
    private fun saveWhere() {
        val edit = prefs.edit().putInt("ui_tab", tab).putInt("ui_chip", chip).putInt("ui_vchip", videoChip)
        for (i in groups.indices) {
            val name = groups[i]
            if (name == null) edit.remove("ui_group_$i") else edit.putString("ui_group_$i", name)
        }
        edit.apply()
    }

    private fun restoreWhere() {
        tab = prefs.getInt("ui_tab", 0).coerceIn(0, 4)
        chip = prefs.getInt("ui_chip", 0).coerceIn(0, 2)
        videoChip = prefs.getInt("ui_vchip", 0).coerceIn(0, 1)
        for (i in groups.indices) groups[i] = prefs.getString("ui_group_$i", null)
    }

    private fun toggleSearch() {
        searching = !searching
        searchRow.visibility = if (searching) View.VISIBLE else View.GONE
        if (searching) searchBox.requestFocus() else searchBox.setText("")
    }

    private fun message(text: String, onClick: () -> Unit) = label(text, 15f, look.text).apply {
        gravity = Gravity.CENTER
        setPadding(dp(24), dp(24), dp(24), dp(24))
        setOnClickListener { onClick() }
    }

    private fun songRows(queue: List<Track>, playlist: Playlist? = null): List<Row> =
        queue.mapIndexed { index, track ->
            Row(
                track.title, "${track.artist}  •  ${timeText(track.duration)}", "♪", track, null,
                { songMenu(track, playlist) }
            ) { play(queue, index) }
        }

    private fun songs(filter: (Track) -> Boolean): List<Row> = songRows(sorted(tracks.filter(filter)))

    private fun groups(key: (Track) -> String, icon: String): List<Row> =
        tracks.groupBy(key).toList().sortedBy { it.first.lowercase() }.map { (name, list) ->
            Row(name, "${list.size} أغنية", icon) {
                group = name
                render()
            }
        }

    // ---- sorting

    private fun manualOrder(): List<Long> =
        (prefs.getString("manual_order", "") ?: "").split(",").mapNotNull { it.toLongOrNull() }

    private fun sorted(list: List<Track>): List<Track> = when (prefs.getInt("sort", 0)) {
        1 -> list.sortedByDescending { it.title.lowercase() }
        2 -> list.sortedByDescending { it.added }
        3 -> list.sortedBy { it.added }
        4 -> list.sortedBy { it.artist.lowercase() }
        5 -> list.sortedBy { it.album.lowercase() }
        6 -> list.sortedByDescending { it.duration }
        7 -> list.sortedBy { it.duration }
        MANUAL_SORT -> {
            val place = manualOrder().withIndex().associate { it.value to it.index }
            list.sortedBy { place[it.id] ?: Int.MAX_VALUE }
        }
        else -> list.sortedBy { it.title.lowercase() }
    }

    // Sorting makes sense only where songs are listed.
    private fun canSort(): Boolean = query.isEmpty() && when (tab) {
        0 -> group != null || chip == 0
        1 -> group != null && group != RECENT
        2 -> group != null
        else -> false
    }

    private fun ownPlaylist(): Playlist? =
        if (tab == 1) playlists().find { it.name == group } else null

    private fun shownSongs(): List<Track> {
        val name = group
        return when {
            tab == 1 && name == FAVORITES -> sorted(favoriteTracks())
            tab == 2 -> sorted(tracks.filter { it.folder == name })
            name != null -> sorted(tracks.filter { if (chip == 1) it.artist == name else it.album == name })
            else -> sorted(tracks)
        }
    }

    private fun showSort() {
        // A playlist has its own order: arrange it by hand.
        val playlist = ownPlaylist()
        if (playlist != null) {
            val byId = tracks.associateBy { it.id }
            showReorder(playlist.ids.mapNotNull { byId[it] }, playlist.name)
            return
        }
        darkDialog()
            .setTitle("ترتيب الأغاني")
            .setSingleChoiceItems(SORTS, prefs.getInt("sort", 0)) { dialog, which ->
                dialog.dismiss()
                if (which == MANUAL_SORT) {
                    showReorder(shownSongs(), null)
                } else {
                    prefs.edit().putInt("sort", which).apply()
                    render()
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun saveOrder(list: List<Track>, playlistName: String?) {
        if (playlistName != null) {
            val all = playlists()
            val playlist = all.find { it.name == playlistName } ?: return
            // Songs that are no longer on the phone stay at the end.
            val rest = playlist.ids.filter { id -> list.none { it.id == id } }
            playlist.ids.clear()
            playlist.ids.addAll(list.map { it.id } + rest)
            savePlaylists(all)
        } else {
            // Only the songs on this page move; the others keep their places.
            val moved = list.map { it.id }.toHashSet()
            val next = list.iterator()
            val order = sorted(tracks).map { if (it.id in moved) next.next().id else it.id }
            prefs.edit().putString("manual_order", order.joinToString(",")).putInt("sort", MANUAL_SORT).apply()
        }
    }

    /** Drag a song by the ☰ handle on the left to move it. */
    private fun showReorder(start: List<Track>, playlistName: String?) {
        closeOverlay()
        val items = start.toMutableList()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(look.bg))
            setOnClickListener { }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        top.addView(
            label("اسحب من ☰ علشان ترتب", 16f, look.text),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val done = flat("حفظ ✓", 15f) {
            saveOrder(items, playlistName)
            closeOverlay()
            render()
        }
        done.background = card(look.accent, look.accent)
        done.setTextColor(col(look.onAccent))
        top.addView(done, LinearLayout.LayoutParams(dp(90), dp(42)))
        page.addView(top)

        var from = -1
        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = items.size
            override fun getItem(position: Int): Any = items[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val line = (convertView as? LinearLayout) ?: LinearLayout(this@PlayerActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(12), dp(16), dp(12))
                    addView(
                        label("☰", 24f, look.accent).apply { gravity = Gravity.CENTER },
                        LinearLayout.LayoutParams(dp(64), dp(40))
                    )
                    addView(
                        oneLine(label("", 15f, look.text)),
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    )
                }
                (line.getChildAt(1) as TextView).text = items[position].title
                line.setBackgroundColor(if (position == from) col(look.surface) else Color.TRANSPARENT)
                return line
            }
        }
        val listView = ListView(this)
        listView.adapter = adapter
        listView.setOnTouchListener { _, event ->
            val x = event.x.toInt()
            val y = event.y.toInt()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    from = if (x < dp(64)) listView.pointToPosition(x, y) else -1
                    if (from >= 0) adapter.notifyDataSetChanged()
                }
                MotionEvent.ACTION_MOVE -> if (from >= 0) {
                    val to = listView.pointToPosition(listView.width / 2, y)
                    if (to >= 0 && to != from) {
                        items.add(to, items.removeAt(from))
                        from = to
                        adapter.notifyDataSetChanged()
                    }
                    if (y < dp(70)) listView.smoothScrollBy(-dp(70), 120)
                    else if (y > listView.height - dp(70)) listView.smoothScrollBy(dp(70), 120)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (from >= 0) {
                    from = -1
                    adapter.notifyDataSetChanged()
                    return@setOnTouchListener true
                }
            }
            // While a song is held the list does not scroll by itself.
            from >= 0
        }
        page.addView(listView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        overlay = page
        frame.addView(page)
        slideIn(page)
    }

    // ---- favourites and playlists

    private fun favoriteIds(): Set<String> = prefs.getStringSet("fav_tracks", emptySet()) ?: emptySet()

    private fun toggleFavorite(track: Track) {
        val set = HashSet(favoriteIds())
        if (!set.remove(track.id.toString())) set.add(track.id.toString())
        prefs.edit().putStringSet("fav_tracks", set).apply()
        shownTrack = -1L
        syncPlayer()
        if (tab == 1) render()
    }

    private fun playlists(): MutableList<Playlist> {
        val result = mutableListOf<Playlist>()
        try {
            val arr = JSONArray(prefs.getString("playlists", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ids = o.optJSONArray("ids") ?: JSONArray()
                result.add(
                    Playlist(o.optString("name", "قايمة"), MutableList(ids.length()) { ids.optLong(it, 0L) })
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun savePlaylists(all: List<Playlist>) {
        val arr = JSONArray()
        all.forEach { playlist ->
            val ids = JSONArray()
            playlist.ids.forEach { ids.put(it) }
            arr.put(JSONObject().put("name", playlist.name).put("ids", ids))
        }
        prefs.edit().putString("playlists", arr.toString()).apply()
    }

    private fun favoriteTracks(): List<Track> {
        val set = favoriteIds()
        return tracks.filter { it.id.toString() in set }
    }

    private fun recentTracks(): List<Track> = tracks.sortedByDescending { it.added }.take(50)

    private fun playlistRows(): List<Row> {
        val rows = mutableListOf(
            Row("+ قايمة جديدة", "", "➕") { newPlaylist(null) },
            Row(FAVORITES, "${favoriteTracks().size} أغنية", "❤") {
                group = FAVORITES
                render()
            },
            Row(RECENT, "${recentTracks().size} أغنية", "🕒") {
                group = RECENT
                render()
            }
        )
        playlists().forEach { playlist ->
            rows.add(
                Row(playlist.name, "${playlist.ids.size} أغنية  •  دوسة مطولة للحذف", "📋", null, null,
                    { deletePlaylist(playlist.name) }) {
                    group = playlist.name
                    render()
                }
            )
        }
        return rows
    }

    private fun playlistSongs(name: String): List<Row> {
        if (name == FAVORITES) return songRows(sorted(favoriteTracks()))
        if (name == RECENT) return songRows(recentTracks())
        val playlist = playlists().find { it.name == name } ?: return emptyList()
        val byId = tracks.associateBy { it.id }
        return songRows(playlist.ids.mapNotNull { byId[it] }, playlist)
    }

    private fun darkDialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun newPlaylist(first: Track?) {
        val input = EditText(this).apply {
            hint = "اسم القايمة"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        darkDialog()
            .setTitle("قايمة جديدة")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val all = playlists()
                var name = input.text.toString().trim().ifEmpty { "قايمتي" }
                var number = 2
                while (name == FAVORITES || name == RECENT || all.any { it.name == name }) {
                    name = "${name.substringBefore(" (")} (${number++})"
                }
                all.add(Playlist(name, if (first != null) mutableListOf(first.id) else mutableListOf()))
                savePlaylists(all)
                render()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun deletePlaylist(name: String) {
        darkDialog()
            .setTitle("حذف القايمة")
            .setMessage("تحذف \"$name\"؟ الأغاني نفسها مش هتتمسح.")
            .setPositiveButton("حذف") { _, _ ->
                savePlaylists(playlists().filter { it.name != name })
                render()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun addToPlaylist(track: Track) {
        val all = playlists()
        val names = (listOf("+ قايمة جديدة") + all.map { it.name }).toTypedArray()
        darkDialog()
            .setTitle("ضيف لقايمة")
            .setItems(names) { _, which ->
                if (which == 0) {
                    newPlaylist(track)
                } else {
                    val playlist = all[which - 1]
                    if (track.id !in playlist.ids) playlist.ids.add(track.id)
                    savePlaylists(all)
                    render()
                }
            }
            .show()
    }

    // Long press on a song.
    private fun songMenu(track: Track, playlist: Playlist?) {
        val isFavorite = track.id.toString() in favoriteIds()
        val items = mutableListOf<Pair<String, () -> Unit>>(
            (if (isFavorite) "💔 شيل من المفضلة" else "❤ ضيف للمفضلة") to { toggleFavorite(track) },
            "📋 ضيف لقايمة" to { addToPlaylist(track) },
            "⏭ شغلها بعد دي" to { playNext(track) }
        )
        if (playlist != null) {
            items.add("➖ شيلها من القايمة" to {
                val all = playlists()
                all.find { it.name == playlist.name }?.ids?.remove(track.id)
                savePlaylists(all)
                render()
            })
        }
        darkDialog()
            .setTitle(track.title)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    private fun playNext(track: Track) {
        if (PlayerService.current() == null) {
            play(listOf(track), 0)
            return
        }
        val queue = PlayerService.queue.toMutableList()
        queue.add(PlayerService.index + 1, track)
        PlayerService.queue = queue
        PlayerService.original = PlayerService.original + track
    }

    // ---- album pictures

    private fun loadArtBitmap(track: Track): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            contentResolver.loadThumbnail(
                ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, track.id),
                Size(300, 300), null
            )
        } else {
            val uri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), track.albumId)
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }
    } catch (_: Exception) {
        null
    }

    private fun showArt(view: ImageView, track: Track) = showImage(view, track.id) { loadArtBitmap(track) }

    // Video pictures share the same store under negative numbers.
    private fun showVideoPicture(view: ImageView, id: Long) = showImage(view, -id) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                contentResolver.loadThumbnail(
                    ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id),
                    Size(320, 240), null
                )
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Video.Thumbnails.getThumbnail(contentResolver, id, MediaStore.Video.Thumbnails.MINI_KIND, null)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun showImage(view: ImageView, key: Long, load: () -> Bitmap?) {
        view.tag = key
        val cached = artCache.get(key)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageResource(android.R.drawable.ic_media_play)
        if (key in noArt) return
        artWorker.execute {
            val bitmap = load()
            ui.post {
                if (bitmap == null) {
                    noArt.add(key)
                } else {
                    artCache.put(key, bitmap)
                    // The line may show another item by now.
                    if (view.tag == key) view.setImageBitmap(bitmap)
                }
            }
        }
    }

    // A ListView only builds the lines on screen, so hundreds of songs stay smooth.
    private fun list(rows: List<Row>): ListView {
        val view = ListView(this)
        view.divider = null
        view.adapter = object : BaseAdapter() {
            override fun getCount(): Int = rows.size
            override fun getItem(position: Int): Any = rows[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val line = (convertView as? LinearLayout) ?: LinearLayout(this@PlayerActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(9), dp(16), dp(9))
                    val left = FrameLayout(this@PlayerActivity)
                    left.addView(label("", 22f, look.accent).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(dp(46), dp(46)))
                    left.addView(
                        ImageView(this@PlayerActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP },
                        FrameLayout.LayoutParams(dp(46), dp(46))
                    )
                    addView(left, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(12) })
                    val texts = LinearLayout(this@PlayerActivity).apply { orientation = LinearLayout.VERTICAL }
                    texts.addView(oneLine(label("", 15f, look.text)))
                    texts.addView(oneLine(label("", 12f, look.text).apply { alpha = 0.6f }))
                    addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                }
                val row = rows[position]
                val left = line.getChildAt(0) as FrameLayout
                val symbol = left.getChildAt(0) as TextView
                val picture = left.getChildAt(1) as ImageView
                symbol.text = row.icon
                val track = row.track
                val video = row.video
                val hasPicture = track != null || video != null
                symbol.visibility = if (hasPicture) View.GONE else View.VISIBLE
                picture.visibility = if (hasPicture) View.VISIBLE else View.GONE
                if (track != null) showArt(picture, track)
                if (video != null) showVideoPicture(picture, video)
                val texts = line.getChildAt(1) as LinearLayout
                (texts.getChildAt(0) as TextView).text = row.title
                (texts.getChildAt(1) as TextView).text = row.sub
                val chosen = track != null && track.id == PlayerService.current()?.id
                line.setBackgroundColor(
                    if (chosen) (col(look.accent) and 0x00FFFFFF) or 0x33000000 else Color.TRANSPARENT
                )
                (texts.getChildAt(0) as TextView).setTextColor(col(if (chosen) look.accent else look.text))
                return line
            }
        }
        view.setOnItemClickListener { _, line, position, _ ->
            line?.let {
                it.scaleX = 0.94f
                it.scaleY = 0.94f
                it.animate().scaleX(1f).scaleY(1f).setDuration(200L).start()
            }
            rows[position].onClick()
        }
        view.setOnItemLongClickListener { _, _, position, _ ->
            rows[position].onLong?.invoke()
            true
        }
        return view
    }

    private fun menuItem(text: String, onClick: () -> Unit) = flat(text, 16f, onClick).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(dp(18), 0, dp(18), 0)
    }

    private fun mePage(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(12))
        }
        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = card(look.surface, look.line)
            setPadding(0, dp(14), 0, dp(14))
        }
        listOf(
            tracks.size to "الأغاني",
            tracks.map { it.artist }.distinct().size to "الفنانين",
            tracks.map { it.album }.distinct().size to "الألبومات"
        ).forEach { (number, name) ->
            stats.addView(
                label("$number\n$name", 17f, look.text).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
        }
        box.addView(stats, boxParams())

        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(look.surface, look.line)
        }
        menuEntries().forEach { (name, action) ->
            menu.addView(menuItem(name, action), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
        }
        box.addView(menu, boxParams())
        return ScrollView(this).apply { addView(box) }
    }

    private fun boxParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(12) }

    private fun menuEntries(): List<Pair<String, () -> Unit>> = listOf(
        "🎚  ضبط الصوت" to { openEq("") },
        "⏰  مؤقت النوم" to { openEq("timer") },
        "🎮  ألعابي" to { openEq("games") },
        "👕  المظاهر" to { openEq("looks") },
        "🧩  أدوات الشاشة" to { showWidgets() },
        "🔀  خلط الكل" to { shuffleAll() },
        "🔄  فحص الأغاني" to {
            loadTracks()
            loadVideos()
        },
        "⏏  الخروج" to { exitApp() }
    )

    private fun openEq(screen: String) {
        // The song page stays open underneath, so "back" returns to it.
        if (nowSeek == null) closeOverlay()
        startActivity(Intent(this, MainActivity::class.java).putExtra("open", screen))
    }

    private fun shuffleAll() {
        closeOverlay()
        if (tracks.isNotEmpty()) play(tracks.shuffled(), 0)
    }

    private fun exitApp() {
        stopService(Intent(this, PlayerService::class.java))
        stopService(Intent(this, MainActivity.EqualizerService::class.java))
        MainActivity.EqualizerService.running = false
        prefs.edit().putBoolean("was_on", false).apply()
        finishAffinity()
    }

    // ---- video

    private fun videoPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasVideoPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, videoPermission()) == PackageManager.PERMISSION_GRANTED

    private fun videoPage(): View = when {
        !hasVideoPermission() -> message("محتاج إذن علشان أقرا الفيديوهات. دوس هنا.") {
            ActivityCompat.requestPermissions(this, arrayOf(videoPermission()), 8)
        }
        videos.isEmpty() -> message("مفيش فيديوهات. دوس هنا علشان أدور تاني.") { loadVideos() }
        videoChip == 1 && group == null -> list(
            videos.groupBy { it.folder }.toList().sortedBy { it.first.lowercase() }.map { (name, inside) ->
                Row(name, "${inside.size} فيديو", "📁") {
                    group = name
                    render()
                }
            }
        )
        else -> {
            // A folder that no longer exists shows everything.
            val inFolder = videos.filter { it.folder == group }
            val shown = if (group == null || inFolder.isEmpty()) videos else inFolder
            list(shown.map { video ->
                Row(video.title, "${video.folder}  •  ${timeText(video.duration)}", "🎬", video = video.id) {
                    playVideo(video, shown)
                }
            })
        }
    }

    private fun loadVideos() {
        if (!hasVideoPermission()) return
        Thread {
            val found = readVideos()
            ui.post {
                videos = found
                if (tab == 3) render()
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun readVideos(): List<Video> {
        val list = mutableListOf<Video>()
        val columns = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.DURATION
        )
        try {
            contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, columns, null, null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(2) ?: ""
                    val folder = path.substringBeforeLast('/', "").substringAfterLast('/')
                    list.add(Video(c.getLong(0), c.getString(1) ?: "فيديو", folder.ifEmpty { "الموبايل" }, c.getInt(3)))
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun playVideo(video: Video, all: List<Video>) {
        closeOverlay()
        if (PlayerService.playing) command(PlayerService.ACTION_TOGGLE)
        val player = VideoScreen(this, all, maxOf(0, all.indexOfFirst { it.id == video.id })) {
            closeOverlay()
            paintSystemBars()
        }
        videoScreen = player
        overlay = player
        frame.addView(player)
    }

    private fun showText(title: String, text: String) {
        darkDialog().setTitle(title).setMessage(text).setPositiveButton("تمام", null).show()
    }

    // ---- home screen widgets

    private fun showWidgets() {
        closeOverlay()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(look.bg))
            setPadding(dp(14), dp(10), dp(14), dp(14))
            setOnClickListener { }
        }
        page.addView(flat("⌄  رجوع", 16f) { closeOverlay() }, LinearLayout.LayoutParams(dp(130), dp(44)))
        page.addView(label("🧩 أدوات الشاشة الرئيسية", 20f, look.text).apply { setPadding(0, dp(8), 0, dp(14)) })
        listOf(
            Triple("صغيرة", "اسم الأغنية وأزرار التحكم", SmallWidget::class.java),
            Triple("كبيرة", "صورة الأغنية مع أزرار التحكم", BigWidget::class.java)
        ).forEach { (name, about, widget) ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = card(look.surface, look.line)
                setPadding(dp(14), dp(14), dp(14), dp(14))
            }
            card.addView(
                label("$name\n$about", 14f, look.text),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            val add = flat("أضف", 15f) { addWidget(widget) }
            add.background = card(look.accent, look.accent)
            add.setTextColor(col(look.onAccent))
            card.addView(add, LinearLayout.LayoutParams(dp(80), dp(42)))
            page.addView(card, boxParams())
        }
        overlay = page
        frame.addView(page)
        slideIn(page)
    }

    private fun addWidget(widget: Class<*>) {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = AppWidgetManager.getInstance(this)
            if (manager.isRequestPinAppWidgetSupported) {
                manager.requestPinAppWidget(ComponentName(this, widget), null, null)
                return
            }
        }
        showText("ضيفها بإيدك", "دوس مطولاً على الشاشة الرئيسية، واختار الأدوات (Widgets)، وبعدين AboGad Music.")
    }

    // ---- side menu and now playing

    private fun closeOverlay() {
        videoScreen?.let {
            it.release()
            paintSystemBars()
        }
        videoScreen = null
        overlay?.let { frame.removeView(it) }
        overlay = null
        moving.forEach { it.cancel() }
        moving.clear()
        nowSeek = null
        nowArt = null
        nowFav = null
        nowTitle = null
        nowArtist = null
        nowPlay = null
        nowTime = null
    }

    @Suppress("DEPRECATION", "MissingSuperCall")
    override fun onBackPressed() {
        val video = videoScreen
        when {
            video != null -> video.back()
            overlay != null -> closeOverlay()
            searching -> toggleSearch()
            group != null -> {
                group = null
                render()
            }
            // Leaving with back keeps the music playing.
            else -> super.onBackPressed()
        }
    }

    private fun showSideMenu() {
        closeOverlay()
        val shade = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#99000000"))
            setOnClickListener { closeOverlay() }
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(look.surface))
            setOnClickListener { }
        }
        panel.addView(
            label("🎧  AboGad Music", 22f, look.onAccent).apply {
                gravity = Gravity.CENTER
                setBackgroundColor(col(look.accent))
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(110))
        )
        menuEntries().forEach { (name, action) ->
            panel.addView(menuItem(name, action), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
        }
        shade.addView(panel, FrameLayout.LayoutParams(dp(280), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
        overlay = shade
        frame.addView(shade)
        panel.translationX = (if (panel.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) dp(280) else -dp(280)).toFloat()
        panel.animate().translationX(0f).setDuration(220L).start()
    }

    // Turns for ever; it is paused and resumed with the music.
    private fun endless(
        view: View, property: String, from: Float, to: Float, time: Long,
        list: MutableList<ObjectAnimator> = moving
    ) {
        val animator = ObjectAnimator.ofFloat(view, property, from, to)
        animator.duration = time
        animator.repeatCount = ValueAnimator.INFINITE
        animator.interpolator = LinearInterpolator()
        animator.start()
        animator.pause()
        list.add(animator)
    }

    private fun circle(fill: Int, stroke: Int, width: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        setStroke(dp(width), stroke)
    }

    private fun showNowPlaying() {
        closeOverlay()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(col(look.bg))
            setPadding(dp(20), dp(12), dp(20), dp(18))
            setOnClickListener { }
        }
        page.addView(flat("⌄  إغلاق", 15f) { closeOverlay() }, LinearLayout.LayoutParams(dp(120), dp(40)))

        // The song picture as a turning record.
        val size = minOf(dp(280), (resources.displayMetrics.heightPixels * 0.34f).toInt())
        val disc = FrameLayout(this)
        val art = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = circle(col(look.surface), col(look.accent), 3)
            clipToOutline = true
        }
        disc.addView(art, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        val hole = View(this).apply { background = circle(col(look.bg), col(look.accent), 3) }
        disc.addView(hole, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
        nowArt = art
        page.addView(disc, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        endless(art, "rotation", 0f, 360f, 14_000L)

        nowTitle = oneLine(label("", 21f, look.text)).apply { gravity = Gravity.CENTER }
        nowArtist = oneLine(label("", 14f, look.accent)).apply { gravity = Gravity.CENTER }
        page.addView(nowTitle)
        page.addView(nowArtist)

        val seek = SeekBar(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(dp(12), dp(16), dp(12), dp(8))
            progressTintList = ColorStateList.valueOf(col(look.accent))
            thumbTintList = ColorStateList.valueOf(col(look.accent))
            progressBackgroundTintList = ColorStateList.valueOf(col(look.text))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    dragging = true
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    dragging = false
                    PlayerService.instance?.seekTo(seekBar?.progress ?: 0)
                }
            })
        }
        nowSeek = seek
        page.addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        nowTime = label("", 12f, look.text).apply { gravity = Gravity.CENTER }
        page.addView(nowTime)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            clipChildren = false
        }
        fun side(text: String, action: String) = flat(text, 22f) { command(action) }.apply {
            background = circle(col(look.surface), col(look.line), 1)
        }
        controls.addView(side("⏮", PlayerService.ACTION_PREVIOUS), LinearLayout.LayoutParams(dp(60), dp(60)))
        val middle = FrameLayout(this).apply { clipChildren = false }
        // A ring that spreads out from the play button while music plays.
        val ring = View(this).apply {
            background = circle(Color.TRANSPARENT, col(look.accent), 2)
            alpha = 0f
        }
        middle.addView(ring, FrameLayout.LayoutParams(dp(80), dp(80), Gravity.CENTER))
        endless(ring, "scaleX", 1f, 1.4f, 1500L)
        endless(ring, "scaleY", 1f, 1.4f, 1500L)
        endless(ring, "alpha", 0.8f, 0f, 1500L)
        val playBtn = flat("▶", 32f) { command(PlayerService.ACTION_TOGGLE) }
        playBtn.background = circle(col(look.accent), col(look.accent), 1)
        playBtn.setTextColor(col(look.onAccent))
        nowPlay = playBtn
        middle.addView(playBtn, FrameLayout.LayoutParams(dp(80), dp(80), Gravity.CENTER))
        controls.addView(middle, LinearLayout.LayoutParams(dp(130), dp(112)))
        controls.addView(side("⏭", PlayerService.ACTION_NEXT), LinearLayout.LayoutParams(dp(60), dp(60)))
        page.addView(controls)

        val modes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val shuffle = flat("", 13f) {}
        val repeat = flat("", 13f) {}
        fun capsule(button: Button, on: Boolean) {
            button.background = card(if (on) look.accent else look.surface, if (on) look.accent else look.line)
            button.setTextColor(col(if (on) look.onAccent else look.text))
        }
        fun syncModes() {
            shuffle.text = if (PlayerService.shuffle) "🔀 عشوائي: شغال" else "🔀 عشوائي: لأ"
            capsule(shuffle, PlayerService.shuffle)
            repeat.text = listOf("➡ من غير تكرار", "🔁 تكرار الكل", "🔂 تكرار الأغنية")[PlayerService.repeat]
            capsule(repeat, PlayerService.repeat != 0)
        }
        shuffle.setOnClickListener {
            PlayerService.setShuffled(!PlayerService.shuffle)
            prefs.edit().putBoolean("shuffle", PlayerService.shuffle).apply()
            syncModes()
        }
        repeat.setOnClickListener {
            PlayerService.repeat = (PlayerService.repeat + 1) % 3
            prefs.edit().putInt("repeat", PlayerService.repeat).apply()
            syncModes()
        }
        syncModes()
        val favorite = flat("♡", 30f) {}
        favorite.setOnClickListener {
            PlayerService.current()?.let { toggleFavorite(it) }
            // The heart jumps.
            favorite.scaleX = 1.8f
            favorite.scaleY = 1.8f
            favorite.animate().scaleX(1f).scaleY(1f).setDuration(350L).start()
        }
        nowFav = favorite
        modes.addView(shuffle, LinearLayout.LayoutParams(0, dp(42), 1f))
        modes.addView(favorite, LinearLayout.LayoutParams(dp(64), dp(56)))
        modes.addView(repeat, LinearLayout.LayoutParams(0, dp(42), 1f))
        page.addView(modes)
        page.addView(flat("🎚  ضبط الصوت", 15f) { openEq("") }, LinearLayout.LayoutParams(dp(200), dp(44)))

        overlay = page
        frame.addView(page)
        slideIn(page)
        shownTrack = -1L
        syncPlayer()
    }

    // ---- playing

    private fun play(queue: List<Track>, index: Int) {
        PlayerService.original = queue
        PlayerService.queue = queue
        PlayerService.index = index
        if (PlayerService.shuffle) PlayerService.setShuffled(true)
        command(PlayerService.ACTION_PLAY)
    }

    private fun command(action: String) {
        val intent = Intent(this, PlayerService::class.java).setAction(action)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
        } catch (_: Exception) {
        }
        ui.postDelayed({ syncPlayer() }, 150L)
    }

    private fun syncPlayer() {
        val track = PlayerService.current()
        miniBar.visibility = if (track == null) View.GONE else View.VISIBLE
        if (track == null) return
        val icon = if (PlayerService.playing) "⏸\uFE0E" else "▶\uFE0E"
        miniTitle.text = track.title
        miniArtist.text = track.artist
        miniPlay.text = icon
        if (track.id != shownTrack) {
            shownTrack = track.id
            (content.getChildAt(0) as? ListView)?.invalidateViews()
            showArt(miniArt, track)
            nowArt?.let { showArt(it, track) }
            val isFavorite = track.id.toString() in favoriteIds()
            nowFav?.text = if (isFavorite) "❤" else "♡"
        }
        for (animator in moving + miniMoving) {
            if (PlayerService.playing && animator.isPaused) animator.resume()
            else if (!PlayerService.playing && !animator.isPaused) {
                animator.pause()
                // The ring disappears when the music stops.
                if (animator.propertyName == "alpha") (animator.target as? View)?.alpha = 0f
            }
        }
        if (miniOpen) {
            val at = PlayerService.instance?.position() ?: 0
            miniSeek.max = maxOf(1, track.duration)
            if (!dragging) miniSeek.progress = at
            miniTime.text = "\u200E${timeText(at)} / ${timeText(track.duration)}"
        }
        nowTitle?.text = track.title
        nowArtist?.text = track.artist
        nowPlay?.text = icon
        val seek = nowSeek ?: return
        val position = PlayerService.instance?.position() ?: 0
        seek.max = maxOf(1, track.duration)
        if (!dragging) seek.progress = position
        nowTime?.text = "\u200E${timeText(position)} / ${timeText(track.duration)}"
    }

    override fun onResume() {
        super.onResume()
        // The look may have been changed on the equalizer screen.
        if (prefs.getInt("look", 0) != lookIndex || wallSignature(prefs) != wallShown) {
            val songPage = nowSeek != null
            rememberPlace()
            listKey = ""
            closeOverlay()
            build()
            if (songPage) showNowPlaying()
        }
        ui.removeCallbacks(tick)
        ui.post(tick)
        videoScreen?.comeBack()
    }

    override fun onPause() {
        videoScreen?.pauseVideo()
        saveWhere()
        ui.removeCallbacks(tick)
        super.onPause()
    }

    // ---- songs and permissions

    private fun audioPermission(): String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, audioPermission()) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val wanted = mutableListOf<String>()
        if (!hasAudioPermission()) wanted.add(audioPermission())
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (wanted.isNotEmpty()) ActivityCompat.requestPermissions(this, wanted.toTypedArray(), 7)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        loadTracks()
        loadVideos()
    }

    private fun loadTracks() {
        if (!hasAudioPermission()) {
            render()
            return
        }
        Thread {
            val found = readTracks()
            ui.post {
                tracks = found
                render()
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun readTracks(): List<Track> {
        val list = mutableListOf<Track>()
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DATE_ADDED
        )
        try {
            contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                columns,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE"
            )?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(4) ?: ""
                    val folder = path.substringBeforeLast('/', "").substringAfterLast('/')
                    list.add(
                        Track(
                            c.getLong(0),
                            c.getString(1) ?: "أغنية",
                            c.getString(2) ?: "غير معروف",
                            c.getString(3) ?: "غير معروف",
                            folder.ifEmpty { "الموبايل" },
                            c.getInt(5),
                            c.getLong(6),
                            c.getLong(7)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list
    }
}

/** Keeps the music playing when the app is in the background. */
class PlayerService : Service() {

    private var player: MediaPlayer? = null
    private var prepared = false
    private var failures = 0
    private lateinit var session: MediaSession
    private var noisyRegistered = false

    private fun audioManager() = getSystemService(Context.AUDIO_SERVICE) as AudioManager

    // Another player, a call or the sleep timer pauses the music.
    private val focus = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause()
    }

    // Unplugging the headphones pauses too.
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            pause()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = MediaSession(this, "abogad_player")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = resume()
            override fun onPause() = pause()
            override fun onSkipToNext() = step(1)
            override fun onSkipToPrevious() = step(-1)
            override fun onSeekTo(pos: Long) = seekTo(pos.toInt())
        })
        session.isActive = true
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(noisy, filter)
        noisyRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires the notification right away.
        startForeground(2, notification())
        when (intent?.action) {
            ACTION_PLAY -> {
                failures = 0
                open()
            }
            ACTION_TOGGLE -> if (playing) pause() else resume()
            ACTION_NEXT -> step(1)
            ACTION_PREVIOUS -> step(-1)
            ACTION_CLOSE -> stopSelf()
        }
        if (current() == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun requestFocus(): Boolean {
        @Suppress("DEPRECATION")
        val result = audioManager().requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun open() {
        val track = current() ?: return
        player?.release()
        prepared = false
        playing = false
        if (!requestFocus()) {
            update()
            return
        }
        try {
            val next = MediaPlayer()
            player = next
            next.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            next.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            next.setDataSource(this, ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, track.id))
            next.setOnPreparedListener {
                prepared = true
                failures = 0
                playing = true
                it.start()
                update()
            }
            next.setOnCompletionListener { songEnded() }
            next.setOnErrorListener { _, _, _ ->
                skipBroken()
                true
            }
            next.prepareAsync()
        } catch (_: Exception) {
            skipBroken()
        }
        update()
    }

    private fun songEnded() {
        when {
            repeat == 2 -> open()
            repeat == 0 && index >= queue.size - 1 -> {
                seekTo(0)
                pause()
            }
            else -> step(1)
        }
    }

    // A file that cannot be played is skipped, but not forever.
    private fun skipBroken() {
        failures++
        if (failures < 5) step(1) else pause()
    }

    fun resume() {
        val current = player
        if (current == null || !prepared) {
            open()
            return
        }
        if (!requestFocus()) return
        current.start()
        playing = true
        update()
    }

    fun pause() {
        if (prepared) player?.pause()
        playing = false
        update()
    }

    fun step(by: Int) {
        if (queue.isEmpty()) return
        index = (index + by + queue.size) % queue.size
        open()
    }

    fun seekTo(ms: Int) {
        if (prepared) player?.seekTo(ms)
        update()
    }

    fun position(): Int = if (prepared) player?.currentPosition ?: 0 else 0

    private fun update() {
        val track = current() ?: return
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, track.duration.toLong())
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_SEEK_TO
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    position().toLong(),
                    1f
                )
                .build()
        )
        getSystemService(NotificationManager::class.java).notify(2, notification())
        refreshWidgets(this)
    }

    private fun button(icon: Int, name: String, action: String, code: Int): Notification.Action {
        val pending = PendingIntent.getService(
            this, code,
            Intent(this, PlayerService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        return Notification.Action.Builder(icon, name, pending).build()
    }

    private fun notification(): Notification {
        val channel = "abogad_player_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, "AboGad Music", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channel)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val open = PendingIntent.getActivity(
            this, 10,
            Intent(this, PlayerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val track = current()
        return builder
            .setContentTitle(track?.title ?: "AboGad Music")
            .setContentText(track?.artist ?: "")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(button(android.R.drawable.ic_media_previous, "السابق", ACTION_PREVIOUS, 11))
            .addAction(
                button(
                    if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    "تشغيل", ACTION_TOGGLE, 12
                )
            )
            .addAction(button(android.R.drawable.ic_media_next, "التالي", ACTION_NEXT, 13))
            .addAction(button(android.R.drawable.ic_menu_close_clear_cancel, "إغلاق", ACTION_CLOSE, 14))
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    override fun onDestroy() {
        playing = false
        instance = null
        queue = emptyList()
        player?.release()
        player = null
        session.release()
        if (noisyRegistered) unregisterReceiver(noisy)
        @Suppress("DEPRECATION")
        audioManager().abandonAudioFocus(focus)
        refreshWidgets(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_PLAY = "com.example.equalizer.player.PLAY"
        const val ACTION_TOGGLE = "com.example.equalizer.player.TOGGLE"
        const val ACTION_NEXT = "com.example.equalizer.player.NEXT"
        const val ACTION_PREVIOUS = "com.example.equalizer.player.PREVIOUS"
        const val ACTION_CLOSE = "com.example.equalizer.player.CLOSE"

        var queue: List<Track> = emptyList()
        var index = 0
        var playing = false
        var instance: PlayerService? = null
        var original: List<Track> = emptyList()
        var shuffle = false
        var repeat = 1      // 0 off, 1 all, 2 one song

        /** Mixes the songs after the playing one, or puts the old order back. */
        fun setShuffled(on: Boolean) {
            shuffle = on
            val playingTrack = current() ?: return
            queue = if (on) {
                listOf(playingTrack) + original.filter { it.id != playingTrack.id }.shuffled()
            } else {
                original
            }
            index = maxOf(0, queue.indexOfFirst { it.id == playingTrack.id })
        }

        fun current(): Track? = queue.getOrNull(index)
    }
}

/** Home screen widgets. Their layouts are written by the build workflow. */
open class MusicWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        refreshWidgets(context)
    }
}

class SmallWidget : MusicWidget()

class BigWidget : MusicWidget()

private fun widgetTap(context: Context, action: String, code: Int): PendingIntent {
    // With nothing playing, a tap opens the app to choose a song.
    if (PlayerService.current() == null) {
        return PendingIntent.getActivity(
            context, code, Intent(context, PlayerActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
    }
    val intent = Intent(context, PlayerService::class.java).setAction(action)
    return if (Build.VERSION.SDK_INT >= 26) {
        PendingIntent.getForegroundService(context, code, intent, PendingIntent.FLAG_IMMUTABLE)
    } else {
        PendingIntent.getService(context, code, intent, PendingIntent.FLAG_IMMUTABLE)
    }
}

fun refreshWidgets(context: Context) {
    try {
        val manager = AppWidgetManager.getInstance(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val look = LOOKS[prefs.getInt("look", 0).coerceIn(0, LOOKS.size - 1)]
        val track = PlayerService.current()
        val kinds = listOf(SmallWidget::class.java to R.layout.widget_small, BigWidget::class.java to R.layout.widget_big)
        for ((kind, layout) in kinds) {
            val ids = manager.getAppWidgetIds(ComponentName(context, kind))
            if (ids.isEmpty()) continue
            val views = RemoteViews(context.packageName, layout)
            views.setInt(R.id.w_root, "setBackgroundColor", Color.parseColor(look.surface))
            views.setTextViewText(R.id.w_title, track?.title ?: "AboGad Music")
            views.setTextViewText(R.id.w_artist, track?.artist ?: "اختار أغنية")
            views.setTextViewText(R.id.w_play, if (PlayerService.playing) "⏸" else "▶")
            views.setTextColor(R.id.w_title, Color.parseColor(look.text))
            views.setTextColor(R.id.w_artist, Color.parseColor(look.accent))
            for (id in intArrayOf(R.id.w_prev, R.id.w_play, R.id.w_next)) {
                views.setTextColor(id, Color.parseColor(look.accent))
            }
            views.setOnClickPendingIntent(R.id.w_prev, widgetTap(context, PlayerService.ACTION_PREVIOUS, 21))
            views.setOnClickPendingIntent(R.id.w_play, widgetTap(context, PlayerService.ACTION_TOGGLE, 22))
            views.setOnClickPendingIntent(R.id.w_next, widgetTap(context, PlayerService.ACTION_NEXT, 23))
            val open = PendingIntent.getActivity(
                context, 24, Intent(context, PlayerActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.w_title, open)
            if (layout == R.layout.widget_big) {
                views.setTextColor(R.id.w_eq, Color.parseColor(look.text))
                views.setOnClickPendingIntent(R.id.w_eq, open)
                val picture = if (track != null && Build.VERSION.SDK_INT >= 29) {
                    try {
                        context.contentResolver.loadThumbnail(
                            ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, track.id),
                            Size(200, 200), null
                        )
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                if (picture != null) views.setImageViewBitmap(R.id.w_art, picture)
                else views.setImageViewResource(R.id.w_art, android.R.drawable.ic_media_play)
            }
            manager.updateAppWidget(ids, views)
        }
    } catch (_: Exception) {
    }
}
