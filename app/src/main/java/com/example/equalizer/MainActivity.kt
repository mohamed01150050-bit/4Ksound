package com.example.equalizer

import android.Manifest
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class EqPreset10(
    val name: String,
    val bandsDb: List<Float>,
    val isCustom: Boolean = false
)

const val PREFS = "abogad_eq_prefs"
private const val BAND_COUNT = 10

/** Reads a saved list of numbers, including old values saved with Arabic digits. */
private fun parseBands(csv: String?): List<Float>? {
    if (csv == null) return null
    val parts = csv.split(",")
    if (parts.size != BAND_COUNT) return null
    val values = parts.mapNotNull { part ->
        val clean = StringBuilder()
        for (c in part) {
            when {
                c in '0'..'9' -> clean.append(c)
                c in '\u0660'..'\u0669' -> clean.append('0' + (c - '\u0660'))
                c in '\u06F0'..'\u06F9' -> clean.append('0' + (c - '\u06F0'))
                c == '.' || c == '\u066B' -> clean.append('.')
                c == '-' || c == '\u2212' -> clean.append('-')
            }
        }
        clean.toString().toFloatOrNull()
    }
    return values.takeIf { it.size == BAND_COUNT }
}

private fun formatDb(db: Float): String = String.format(Locale.US, "%.1f", db)

/** Slider percent to gain in millibels: 10% = +4.5 dB, 100% = +24 dB. */
private fun boostMb(percent: Int): Int =
    if (percent <= 10) percent * 45 else 450 + (percent - 10) * 1950 / 90

/** A game on the "my games" page with its own sound settings. */
data class Game(val pkg: String, var preset: String, var bass: Int, var boost: Int)

/** One look of the app: colours, button shape and slider shape. */
data class Look(
    val name: String,
    val bg: String,
    val surface: String,
    val line: String,
    val accent: String,
    val accent2: String,
    val text: String,
    val onAccent: String,
    // Corner sizes: top-left, top-right, bottom-right, bottom-left.
    val corners: IntArray,
    val borderDp: Int,
    val outline: Boolean,
    val thumb: Int,
    val trackDp: Float,
    val light: Boolean = false
)

private const val THUMB_CIRCLE = 0
private const val THUMB_SQUARE = 1
private const val THUMB_BAR = 2
private const val THUMB_DIAMOND = 3
private const val THUMB_RING = 4

private fun corners(a: Int, b: Int = a, c: Int = a, d: Int = b) = intArrayOf(a, b, c, d)

val LOOKS = listOf(
    Look("أخضر", "#000000", "#151515", "#3A3A3A", "#22C55E", "#22C55E", "#FFFFFF", "#000000",
        corners(28), 1, false, THUMB_CIRCLE, 6f),
    Look("أزرق", "#06111F", "#0E2138", "#1F4470", "#38BDF8", "#2563EB", "#FFFFFF", "#04101D",
        corners(12), 1, false, THUMB_BAR, 8f),
    Look("أحمر", "#0D0303", "#1C0A0A", "#5C1A1A", "#EF4444", "#991B1B", "#FFFFFF", "#FFFFFF",
        corners(2), 2, false, THUMB_SQUARE, 6f),
    Look("بنفسجي", "#0F0A1F", "#1D1438", "#46307A", "#A78BFA", "#7C3AED", "#FFFFFF", "#12082A",
        corners(28, 6), 1, false, THUMB_DIAMOND, 5f),
    Look("برتقالي", "#140B02", "#241505", "#6B3E0C", "#FB923C", "#EA580C", "#FFFFFF", "#1A0C00",
        corners(6, 24), 2, false, THUMB_RING, 10f),
    Look("وردي", "#1A0712", "#2B0E1F", "#6E2450", "#F472B6", "#DB2777", "#FFFFFF", "#23020F",
        corners(40, 40, 8, 40), 1, false, THUMB_CIRCLE, 12f),
    Look("ذهبي", "#0B0904", "#17130A", "#8A6D1F", "#FACC15", "#B8860B", "#FDF6DC", "#1A1400",
        corners(10), 2, true, THUMB_DIAMOND, 4f),
    Look("سماوي", "#021414", "#062424", "#0F5C5C", "#2DD4BF", "#0891B2", "#FFFFFF", "#01201C",
        corners(0, 20, 0, 20), 1, false, THUMB_BAR, 5f),
    Look("أبيض", "#F4F5F7", "#FFFFFF", "#D4D7DD", "#2563EB", "#1D4ED8", "#111827", "#FFFFFF",
        corners(18), 1, false, THUMB_RING, 6f, true),
    Look("جيمنج نيون", "#05010F", "#0D0620", "#00F0FF", "#39FF14", "#00F0FF", "#FFFFFF", "#04120A",
        corners(0, 14), 2, true, THUMB_SQUARE, 3f),
    Look("أسود ملكي", "#000000", "#101010", "#3A2F14", "#D4AF37", "#A67C00", "#FFF8E1", "#1A1200",
        corners(22), 1, false, THUMB_RING, 7f),
    Look("فيروزي", "#03191A", "#0A2A2C", "#14525A", "#2DD4BF", "#0D9488", "#ECFEFF", "#042F2E",
        corners(24), 1, false, THUMB_CIRCLE, 8f),
    Look("غروب", "#1A0B14", "#2B1220", "#6B2A3F", "#FB7185", "#F59E0B", "#FFF1F2", "#2A0A10",
        corners(30, 10), 1, false, THUMB_CIRCLE, 9f),
    Look("ليلي بنفسجي", "#0B0720", "#161034", "#36286B", "#A78BFA", "#7C3AED", "#F5F3FF", "#160A33",
        corners(16), 1, false, THUMB_DIAMOND, 5f),
    Look("أخضر عسكري", "#11140C", "#1C2114", "#47522F", "#A3B545", "#6B7A2A", "#F2F4E6", "#161A08",
        corners(4), 2, false, THUMB_BAR, 7f),
    Look("قهوة", "#17100B", "#251A12", "#5A4030", "#D6A574", "#A9744F", "#FBF1E7", "#231308",
        corners(20), 1, false, THUMB_CIRCLE, 7f),
    Look("أحمر ناري", "#0F0202", "#1F0606", "#7F1D1D", "#FF3B30", "#FF9500", "#FFF5F5", "#220000",
        corners(0, 18), 2, true, THUMB_SQUARE, 5f),
    Look("ثلجي", "#EEF6FB", "#FFFFFF", "#C5DCEB", "#0284C7", "#0369A1", "#0C2233", "#FFFFFF",
        corners(26), 1, false, THUMB_RING, 6f, true),
    Look("كحلي وذهبي", "#0A1230", "#121D45", "#2D3D78", "#FACC15", "#CA8A04", "#FEFCE8", "#1F1600",
        corners(14), 1, false, THUMB_BAR, 6f),
    Look("سايبر بينك", "#12001A", "#210030", "#FF2BD6", "#FF2BD6", "#00E5FF", "#FFFFFF", "#21001A",
        corners(14, 0), 2, true, THUMB_DIAMOND, 4f)
)

private val CATEGORIES = listOf("ألعاب", "بيس", "أغاني عربي", "موسيقى", "أفلام وفيديو", "قرآن وكلام", "سماعات", "عام")

private fun categoryOf(name: String): String = when {
    name.startsWith("ببجي") || name in listOf("فري فاير", "كول أوف ديوتي", "فورتنايت",
        "بيس - ملعب الكورة", "سباق عربيات", "تعليق المباريات") -> "ألعاب"
    name in listOf("بيس قوي", "بيس عميق", "بيس جامد جداً", "دق العربية") -> "بيس"
    name in listOf("مهرجانات", "شعبي", "راي", "طرب", "أغاني عربي", "خليجي") -> "أغاني عربي"
    name in listOf("صوت المغني", "روك", "ميتال", "بوب", "راب وتراب", "حفلات ودي جي", "ريمكس",
        "جاز", "كلاسيك", "هادي - عزف", "روقان") -> "موسيقى"
    name in listOf("أفلام سينما", "أفلام أكشن", "أفلام رعب", "مسلسلات - كلام واضح", "يوتيوب") -> "أفلام وفيديو"
    name in listOf("قرآن", "أناشيد", "بودكاست وراديو", "مكالمات - صوت واضح") -> "قرآن وكلام"
    name.startsWith("سماعة") -> "سماعات"
    else -> "عام"
}

private val ICONS = mapOf(
    "مسطح" to "➖", "ببجي - خطوات الأقدام" to "👣", "ببجي - احترافي" to "🏆",
    "ببجي - ضرب النار والاتجاه" to "🎯", "فري فاير" to "🔥", "كول أوف ديوتي" to "🪖", "فورتنايت" to "🏹",
    "بيس - ملعب الكورة" to "⚽", "سباق عربيات" to "🏎", "تعليق المباريات" to "🎙",
    "بيس قوي" to "🔊", "بيس عميق" to "🌊", "بيس جامد جداً" to "💥", "دق العربية" to "🚗",
    "مهرجانات" to "🎉", "شعبي" to "🥁", "راي" to "🪘", "طرب" to "🎻", "أغاني عربي" to "🎵", "خليجي" to "🎶",
    "قرآن" to "📖", "أناشيد" to "🕌", "أفلام سينما" to "🎬", "أفلام أكشن" to "💣", "أفلام رعب" to "👻",
    "مسلسلات - كلام واضح" to "🗣", "يوتيوب" to "📺", "بودكاست وراديو" to "📻", "مكالمات - صوت واضح" to "📞",
    "صوت المغني" to "🎤", "روك" to "🎸", "ميتال" to "🤘", "بوب" to "⭐", "راب وتراب" to "🧢",
    "حفلات ودي جي" to "🪩", "ريمكس" to "🎛", "جاز" to "🎷", "كلاسيك" to "🎼", "هادي - عزف" to "🎹",
    "روقان" to "☕", "وقت النوم" to "🌙", "بالليل" to "🌃", "صوت حاد ونقي" to "✨",
    "سماعة صغيرة" to "🔈", "سماعة الموبايل" to "📱", "سماعة بلوتوث" to "🎧"
)

private fun iconOf(name: String): String = ICONS[name] ?: "🎚"

/** All ten sliders are drawn by this one light view. */
class EqSlidersView(context: Context, private val look: Look) : View(context) {

    private val labels = arrayOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    private val values = FloatArray(BAND_COUNT)
    private val density = resources.displayMetrics.density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (look.light) "#E2E5EA" else "#2A2A2A")
        strokeWidth = look.trackDp * density
        strokeCap = if (look.corners[0] < 8) Paint.Cap.BUTT else Paint.Cap.ROUND
    }
    private val fillPaint = Paint(trackPaint).apply { color = Color.parseColor(look.accent) }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (look.light) look.accent else "#FFFFFF")
    }
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(look.surface) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(look.text)
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
    }
    private val zeroPaint = Paint().apply {
        color = Color.parseColor(look.line)
        strokeWidth = density
    }
    private val diamond = Path()

    private var activeBand = -1

    var onBandsChanged: (() -> Unit)? = null
    var onDragFinished: (() -> Unit)? = null

    fun bands(): FloatArray = values.copyOf()

    fun setBands(bands: List<Float>) {
        for (i in 0 until BAND_COUNT) values[i] = bands.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
        invalidate()
    }

    private fun trackTop() = 34f * density
    private fun trackBottom() = height - 34f * density

    private fun yFor(db: Float): Float =
        trackBottom() - (db + 12f) / 24f * (trackBottom() - trackTop())

    private fun drawThumb(canvas: Canvas, x: Float, y: Float) {
        val r = 11f * density
        when (look.thumb) {
            THUMB_SQUARE -> canvas.drawRect(x - r, y - r, x + r, y + r, thumbPaint)
            THUMB_BAR -> canvas.drawRect(x - r * 1.25f, y - r / 2f, x + r * 1.25f, y + r / 2f, thumbPaint)
            THUMB_DIAMOND -> {
                diamond.reset()
                diamond.moveTo(x, y - r * 1.25f)
                diamond.lineTo(x + r * 1.1f, y)
                diamond.lineTo(x, y + r * 1.25f)
                diamond.lineTo(x - r * 1.1f, y)
                diamond.close()
                canvas.drawPath(diamond, thumbPaint)
            }
            THUMB_RING -> {
                canvas.drawCircle(x, y, r, thumbPaint)
                canvas.drawCircle(x, y, r * 0.55f, holePaint)
            }
            else -> canvas.drawCircle(x, y, r, thumbPaint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val colWidth = width / BAND_COUNT.toFloat()
        val zeroY = yFor(0f)
        canvas.drawLine(0f, zeroY, width.toFloat(), zeroY, zeroPaint)
        for (i in 0 until BAND_COUNT) {
            val x = colWidth * i + colWidth / 2f
            val y = yFor(values[i])
            canvas.drawLine(x, trackTop(), x, trackBottom(), trackPaint)
            canvas.drawLine(x, zeroY, x, y, fillPaint)
            drawThumb(canvas, x, y)
            canvas.drawText(formatDb(values[i]), x, 14f * density, textPaint)
            canvas.drawText(labels[i], x, height - 8f * density, textPaint)
        }
    }
    var locked = false
    private var startValue = 0f
    private var grabOffset = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeBand = -1
                // A swipe from the side of the screen is the "back" gesture.
                val edge = 20f * density
                if (locked || event.rawX < edge || event.rawX > resources.displayMetrics.widthPixels - edge) return false
                val band = (event.x / (width / BAND_COUNT.toFloat())).toInt().coerceIn(0, BAND_COUNT - 1)
                // Only the knob itself can be picked up.
                if (kotlin.math.abs(event.y - yFor(values[band])) > 28f * density) return false
                activeBand = band
                startValue = values[band]
                grabOffset = event.y - yFor(values[band])
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> updateFromTouch(event.y - grabOffset)
            MotionEvent.ACTION_UP -> {
                if (activeBand >= 0 && values[activeBand] != startValue) onDragFinished?.invoke()
                activeBand = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                // The phone took the finger away: put the slider back.
                if (activeBand >= 0 && values[activeBand] != startValue) {
                    values[activeBand] = startValue
                    invalidate()
                    onBandsChanged?.invoke()
                    onDragFinished?.invoke()
                }
                activeBand = -1
            }
        }
        return true
    }

    private fun updateFromTouch(y: Float) {
        if (activeBand < 0) return
        val fraction = (trackBottom() - y) / (trackBottom() - trackTop())
        val db = (Math.round((fraction * 24f - 12f) * 2f) / 2f).coerceIn(-12f, 12f)
        if (db != values[activeBand]) {
            values[activeBand] = db
            invalidate()
            onBandsChanged?.invoke()
        }
    }
}

class MainActivity : AppCompatActivity() {

    private lateinit var look: Look
    private lateinit var statusText: TextView
    private lateinit var powerBtn: Button
    private lateinit var presetBtn: Button
    private lateinit var favBtn: Button
    private lateinit var deleteBtn: Button
    private lateinit var saveBtn: Button
    private lateinit var resetBtn: Button
    private lateinit var lockBtn: Button
    private var looksPage: View? = null
    private lateinit var sliders: EqSlidersView
    private lateinit var timerRow: LinearLayout
    private lateinit var timerText: TextView

    private val ui = Handler(Looper.getMainLooper())
    private val tickUi = object : Runnable {
        override fun run() {
            syncTimer()
            syncPower()
            ui.postDelayed(this, 1000L)
        }
    }

    private var presets: MutableList<EqPreset10> = mutableListOf()
    private var activePresetName: String = "مسطح"

    private var bassStrength = 500
    private var boostPercent = 0

    private var lastSendTime = 0L
    private var shownOn: Boolean? = null
    private lateinit var frame: FrameLayout
    private var gamesPage: View? = null
    private var setBassUi: (Int) -> Unit = {}
    private var setBoostUi: (Int) -> Unit = {}

    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun col(hex: String): Int = Color.parseColor(hex)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        look = LOOKS[prefs.getInt("look", 0).coerceIn(0, LOOKS.size - 1)]
        presets = loadAllPresets().toMutableList()
        activePresetName = prefs.getString("active_preset", null) ?: "مسطح"
        // A name saved by an older version no longer exists: show it as custom.
        if (presets.none { it.name == activePresetName }) activePresetName = "Custom"
        bassStrength = prefs.getInt("fx_bass", 500)
        boostPercent = prefs.getInt("boost_pct", 0)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "AboGad EQ"
            textSize = 18f
            maxLines = 1
            setTextColor(col(look.text))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        statusText = TextView(this).apply {
            textSize = 13f
            setPadding(dp(8), 0, dp(8), 0)
        }
        header.addView(statusText)
        lockBtn = button("") {
            prefs.edit().putBoolean("ui_lock", !uiLocked()).apply()
            applyLock()
        }
        lockBtn.textSize = 17f
        header.addView(lockBtn, LinearLayout.LayoutParams(dp(44), dp(40)).apply { marginEnd = dp(6) })
        val backBtn = button("رجوع") { finish() }
        header.addView(backBtn, LinearLayout.LayoutParams(dp(62), dp(40)).apply { marginEnd = dp(6) })
        val menuBtn = button("⋮") { showMenu() }
        menuBtn.textSize = 20f
        header.addView(menuBtn, LinearLayout.LayoutParams(dp(44), dp(40)))
        root.addView(header, rowParams(LinearLayout.LayoutParams.WRAP_CONTENT))

        timerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        timerText = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(col(look.accent))
        }
        timerRow.addView(timerText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        timerRow.addView(
            button("+10 دقايق") { addTime() },
            LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.MATCH_PARENT)
        )
        root.addView(timerRow, rowParams(dp(38)))

        val powerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        powerBtn = button("") { togglePower() }
        powerBtn.textSize = 18f
        powerRow.addView(powerBtn, cellParams(2f, 8))
        val gamesBtn = button("🎮 ألعابي") { showGames() }
        gamesBtn.textSize = 16f
        powerRow.addView(gamesBtn, cellParams(1f, 0))
        root.addView(powerRow, rowParams(dp(52)))

        val soundBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(col(look.surface), col(look.line))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        setBassUi = addSlider(soundBox, "البيس", bassStrength / 10,
            { bassStrength = it * 10 },
            { prefs.edit().putInt("fx_bass", bassStrength).apply() })
        setBoostUi = addSlider(soundBox, "تعلية الصوت", boostPercent,
            { boostPercent = it },
            { prefs.edit().putInt("boost_pct", boostPercent).apply() })
        root.addView(soundBox, rowParams(LinearLayout.LayoutParams.WRAP_CONTENT))

        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presetBtn = button("") { showEffects(prefs.getString("fx_tab", "الكل") ?: "الكل") }
        presetBtn.textSize = 15f
        presetRow.addView(presetBtn, cellParams(1f, 8))
        favBtn = button("☆") { toggleFavorite() }
        favBtn.textSize = 20f
        presetRow.addView(favBtn, LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.MATCH_PARENT))
        root.addView(presetRow, rowParams(dp(46)))

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        saveBtn = button("حفظ") { showSaveDialog() }
        actions.addView(saveBtn, cellParams(1f, 8))
        resetBtn = button("تصفير") { selectPreset(flat()) }
        actions.addView(resetBtn, cellParams(1f, 0))
        deleteBtn = button("حذف") { confirmDelete() }
        actions.addView(deleteBtn, cellParams(1f, 0).apply { marginStart = dp(8) })
        root.addView(actions, rowParams(dp(40)))

        sliders = EqSlidersView(this, look)
        sliders.background = shape(col(look.surface), col(look.line), 14)
        sliders.setBands(
            parseBands(prefs.getString("bands_csv", null))
                ?: presets.find { it.name == activePresetName }?.bandsDb
                ?: List(BAND_COUNT) { 0f }
        )
        sliders.onBandsChanged = {
            if (activePresetName != "Custom") {
                activePresetName = "Custom"
                syncPresetButton()
            }
            sendThrottled()
        }
        sliders.onDragFinished = { if (activePresetName == "Custom") saveCustom() }
        root.addView(sliders, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        frame = FrameLayout(this).apply { setBackgroundColor(col(look.bg)) }
        frame.addView(root)
        keepClearOfSystemBars(frame)
        setContentView(frame)
        paintSystemBars()
        syncPresetButton()
        applyLock()
        if (prefs.getBoolean("reopen_looks", false)) {
            val tab = prefs.getInt("looks_tab", 0)
            prefs.edit().remove("reopen_looks").apply()
            showLooks(tab)
        }
        if (savedInstanceState == null) {
            when (intent.getStringExtra("open")) {
                "timer" -> showSleepTimer()
                "games" -> showGames()
                "looks" -> showLooks()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun paintSystemBars() {
        window.decorView.setBackgroundColor(col(look.bg))
        window.statusBarColor = col(look.bg)
        window.navigationBarColor = col(look.bg)
        var flags = 0
        if (look.light) {
            flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
        window.decorView.systemUiVisibility = flags
    }

    override fun onResume() {
        super.onResume()
        restoreDoNotDisturb()
        syncPower()
        ui.removeCallbacks(tickUi)
        ui.post(tickUi)
    }

    override fun onPause() {
        ui.removeCallbacks(tickUi)
        super.onPause()
    }

    // Also covers stopping from the notification while the app is open.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) syncPower()
    }

    private fun uiLocked() = prefs.getBoolean("ui_lock", false)

    // A locked screen ignores the sliders and the buttons that change the sound.
    private fun applyLock() {
        val locked = uiLocked()
        lockBtn.text = if (locked) "🔒" else "🔓"
        sliders.locked = locked
        for (view in listOf(sliders, presetBtn, favBtn, saveBtn, resetBtn, deleteBtn)) {
            view.alpha = if (locked) 0.45f else 1f
        }
        for (view in listOf(presetBtn, favBtn, saveBtn, resetBtn, deleteBtn)) view.isEnabled = !locked
    }

    private fun addSlider(
        box: LinearLayout,
        label: String,
        start: Int,
        onValue: (Int) -> Unit,
        onSave: () -> Unit
    ): (Int) -> Unit {
        val text = TextView(this).apply {
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(col(look.text))
            this.text = "$label: $start%"
        }
        val bar = SeekBar(this).apply {
            max = 100
            progress = start
            progressTintList = ColorStateList.valueOf(col(look.accent))
            thumbTintList = ColorStateList.valueOf(col(look.accent))
            // A clearly visible empty part of the line.
            progressBackgroundTintList = ColorStateList.valueOf(col(if (look.light) "#9CA3AF" else "#BBBBBB"))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    onValue(progress)
                    text.text = "$label: $progress%"
                    sendThrottled()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    onSave()
                    sendIfRunning()
                }
            })
        }
        var blocked = false
        bar.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                val usable = v.width - v.paddingLeft - v.paddingRight
                var fraction = bar.progress / 100f
                if (v.layoutDirection == View.LAYOUT_DIRECTION_RTL) fraction = 1f - fraction
                val thumb = v.paddingLeft + fraction * usable
                val edge = dp(20)
                blocked = uiLocked() || kotlin.math.abs(event.x - thumb) > dp(28) ||
                    event.rawX < edge || event.rawX > resources.displayMetrics.widthPixels - edge
            }
            blocked
        }
        box.addView(text)
        box.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(30)))
        return { value ->
            bar.progress = value
            text.text = "$label: $value%"
        }
    }

    private fun rowParams(height: Int) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height).apply {
            bottomMargin = dp(8)
        }

    private fun cellParams(weight: Float, marginEndDp: Int) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            marginEnd = dp(marginEndDp)
        }

    private fun shape(fill: Int, stroke: Int, maxCorner: Int = 40) = GradientDrawable().apply {
        setColor(fill)
        val r = FloatArray(8) { dp(minOf(look.corners[it / 2], maxCorner)).toFloat() }
        cornerRadii = r
        setStroke(dp(look.borderDp), stroke)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(4), 0, dp(4), 0)
        background = shape(col(look.surface), col(if (look.outline) look.accent else look.line))
        setTextColor(col(look.text))
        pressEffect(this)
        setOnClickListener { onClick() }
    }

    private fun togglePower() {
        if (EqualizerService.running) {
            stopService(Intent(this, EqualizerService::class.java))
            EqualizerService.running = false
            prefs.edit().putBoolean("was_on", false).apply()
        } else {
            startEq(serviceIntent())
        }
        syncPower()
    }

    private fun startEq(intent: Intent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
            else startService(intent)
            EqualizerService.running = true
            prefs.edit().putBoolean("was_on", true).apply()
        } catch (_: Exception) {
            EqualizerService.running = false
        }
    }

    private fun syncPower() {
        if (!::powerBtn.isInitialized) return
        val on = EqualizerService.running
        if (shownOn == on) return
        shownOn = on
        powerBtn.text = if (on) "إيقاف" else "تشغيل"
        if (on) {
            powerBtn.background = shape(col(look.surface), col(look.accent))
            powerBtn.setTextColor(col(look.text))
        } else {
            powerBtn.background = shape(col(look.accent), col(look.accent)).apply {
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
                colors = intArrayOf(col(look.accent), col(look.accent2))
            }
            powerBtn.setTextColor(col(look.onAccent))
        }
        statusText.text = if (on) "● شغال" else "○ واقف"
        statusText.setTextColor(col(if (on) look.accent else look.text))
    }

    private fun serviceIntent() = Intent(this, EqualizerService::class.java).apply {
        putExtra(EqualizerService.EXTRA_BANDS_DB, sliders.bands())
        putExtra(EqualizerService.EXTRA_BASS_STRENGTH, bassStrength)
        putExtra(EqualizerService.EXTRA_BOOST_MB, boostMb(boostPercent))
    }

    private fun sendIfRunning() {
        if (!EqualizerService.running) return
        try {
            startService(serviceIntent())
        } catch (_: Exception) {
        }
    }

    // While dragging, send at most about 16 updates a second.
    private fun sendThrottled() {
        val now = SystemClock.uptimeMillis()
        if (now - lastSendTime > 60) {
            lastSendTime = now
            sendIfRunning()
        }
    }

    private fun flat() = EqPreset10("مسطح", List(BAND_COUNT) { 0f })

    private fun shownName(name: String) = if (name == "Custom") "مخصص" else name

    private fun favorites(): Set<String> = prefs.getStringSet("favorites", emptySet()) ?: emptySet()

    private fun toggleFavorite() {
        val set = HashSet(favorites())
        if (!set.remove(activePresetName)) set.add(activePresetName)
        prefs.edit().putStringSet("favorites", set).apply()
        syncPresetButton()
    }

    private fun syncPresetButton() {
        presetBtn.text = "${iconOf(activePresetName)}  ${shownName(activePresetName)}  ▾"
        val isFav = activePresetName in favorites()
        favBtn.text = if (isFav) "★" else "☆"
        favBtn.setTextColor(col(if (isFav) look.accent else look.text))
        val preset = presets.find { it.name == activePresetName }
        deleteBtn.visibility =
            if (preset != null && preset.isCustom && preset.name != "Custom") View.VISIBLE else View.GONE
    }

    private fun selectPreset(preset: EqPreset10) {
        activePresetName = preset.name
        sliders.setBands(preset.bandsDb)
        prefs.edit()
            .putString("active_preset", preset.name)
            .putString("bands_csv", preset.bandsDb.joinToString(",") { formatDb(it) })
            .apply()
        syncPresetButton()
        sendIfRunning()
    }

    private fun saveCustom() {
        val list = sliders.bands().toList()
        val csv = list.joinToString(",") { formatDb(it) }
        prefs.edit()
            .putString("custom_bands_csv", csv)
            .putString("bands_csv", csv)
            .putString("active_preset", "Custom")
            .apply()
        val custom = EqPreset10("Custom", list, isCustom = true)
        val idx = presets.indexOfFirst { it.name == "Custom" }
        if (idx >= 0) presets[idx] = custom else presets.add(0, custom)
        sendIfRunning()
    }

    private fun darkDialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private var effectsPage: View? = null
    private var effectsScroll: ScrollView? = null
    private var fxPlace = 0

    private fun closeEffects() {
        effectsScroll?.let { fxPlace = it.scrollY }
        effectsScroll = null
        effectsPage?.let { frame.removeView(it) }
        effectsPage = null
    }

    /** A full page of effect cards: tap to use, hold to add to favourites. */
    private fun showEffects(start: String) {
        closeEffects()
        val groups = listOf("الكل", "⭐ المفضلة") + CATEGORIES + "أنماطي"
        var chosen = start
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(look.bg))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = "المؤثرات"
            textSize = 22f
            setTextColor(col(look.text))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(button("رجوع") { closeEffects() }, LinearLayout.LayoutParams(dp(90), dp(40)))
        page.addView(top, rowParams(dp(44)))

        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tabScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        }
        page.addView(tabScroll, rowParams(dp(42)))
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(grid) }
        effectsScroll = scroll
        page.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        page.addView(TextView(this).apply {
            text = "دوسة تشغّل المؤثر • دوسة مطولة تضيفه للمفضلة"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(col(look.text))
            alpha = 0.6f
        })

        fun fill() {
            tabs.removeAllViews()
            groups.forEach { name ->
                val tab = button(name) {
                    chosen = name
                    prefs.edit().putString("fx_tab", name).apply()
                    fxPlace = 0
                    scroll.scrollTo(0, 0)
                    fill()
                }
                tab.setPadding(dp(16), 0, dp(16), 0)
                if (name == chosen) {
                    tab.background = shape(col(look.accent), col(look.accent))
                    tab.setTextColor(col(look.onAccent))
                }
                tabs.addView(tab, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(6) })
            }
            val stars = favorites()
            val shown = presets.filter {
                when (chosen) {
                    "الكل" -> !(it.isCustom && it.name == "Custom")
                    "⭐ المفضلة" -> it.name in stars
                    "أنماطي" -> it.isCustom
                    else -> !it.isCustom && categoryOf(it.name) == chosen
                }
            }
            grid.removeAllViews()
            if (shown.isEmpty()) {
                grid.addView(TextView(this).apply {
                    text = if (chosen == "أنماطي") "لسه محفظتش أي نمط. اظبط السلايدرز ودوس حفظ."
                    else "مفيش مفضلة لسه. دوس مطولاً على أي مؤثر."
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(40), dp(16), dp(16))
                    setTextColor(col(look.text))
                })
            }
            shown.chunked(2).forEach { pair ->
                val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                pair.forEach { preset ->
                    val star = if (preset.name in stars) "  ⭐" else ""
                    val card = button("${iconOf(preset.name)}$star\n${shownName(preset.name)}") {
                        selectPreset(preset)
                        fill()
                    }
                    card.textSize = 15f
                    card.setPadding(dp(6), dp(6), dp(6), dp(6))
                    if (preset.name == activePresetName) {
                        card.background = shape(col(look.accent), col(look.accent))
                        card.setTextColor(col(look.onAccent))
                    }
                    card.setOnLongClickListener {
                        val set = HashSet(favorites())
                        if (!set.remove(preset.name)) set.add(preset.name)
                        prefs.edit().putStringSet("favorites", set).apply()
                        syncPresetButton()
                        fill()
                        true
                    }
                    line.addView(card, LinearLayout.LayoutParams(0, dp(96), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
                }
                if (pair.size == 1) line.addView(View(this), LinearLayout.LayoutParams(0, dp(96), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
                grid.addView(line)
            }
        }
        fill()
        effectsPage = page
        frame.addView(page)
        val place = fxPlace
        scroll.post { scroll.scrollTo(0, place) }
        slideIn(page)
    }

    private fun showMenu() {
        val clean = if (prefs.getBoolean("bt_clean", true)) "شغال" else "مقفول"
        val items = arrayOf("🎧 تنضيف صوت البلوتوث: $clean", "🎮 ألعابي", "🎨 الأشكال", "★ المفضلة", "⏰ مؤقت النوم", "📤 مشاركة النمط", "❓ طريقة الاستخدام", "📱 عن البرنامج")
        darkDialog()
            .setItems(items) { _, which ->
                when (which - 1) {
                    -1 -> toggleCleanBluetooth()
                    0 -> showGames()
                    1 -> showLooks()
                    2 -> showEffects("⭐ المفضلة")
                    3 -> showSleepTimer()
                    4 -> sharePreset()
                    5 -> showText("طريقة الاستخدام",
                        "١. شغّل أي أغنية أو لعبة.\n(صفحة ألعابي بتشغل اللعبة بإعداداتها.)\n٢. دوس تشغيل.\n٣. اختار نمط أو حرك السلايدرز.\n٤. دوس حفظ لو عجبك.\n\nالنجمة بتضيف النمط للمفضلة.\nالصوت العالي أوي ممكن يشوّش ويأذي السمع.")
                    else -> showText("عن البرنامج", "AboGad EQ\nإكولايزر ١٠ ترددات\nتطوير: محمد (AboGad)")
                }
            }
            .show()
    }

    private fun toggleCleanBluetooth() {
        val on = !prefs.getBoolean("bt_clean", true)
        prefs.edit().putBoolean("bt_clean", on).apply()
        sendIfRunning()
        showText(
            "تنضيف صوت البلوتوث",
            if (on) "شغال ✅\nبيشتغل على سماعة البلوتوث بس: بيقلل الزيادة اللي بتعمل تغبيشة. الصوت ممكن يبقى أوطى شوية."
            else "مقفول.\nالمؤثرات هتشتغل بكامل قوتها."
        )
    }

    private fun showText(title: String, message: String) {
        darkDialog().setTitle(title).setMessage(message).setPositiveButton("تمام", null).show()
    }

    private fun openedFor(screen: String) = intent.getStringExtra("open") == screen

    private fun leaveLooks() {
        closeLooks()
        if (openedFor("looks")) finish()
    }

    private fun leaveGames() {
        closeGames()
        if (openedFor("games")) finish()
    }

    private fun closeLooks() {
        looksPage?.let { frame.removeView(it) }
        looksPage = null
    }

    // The screen is rebuilt to wear the new choice, then this page opens again.
    private fun applyAndReopen(tab: Int) {
        prefs.edit().putBoolean("reopen_looks", true).putInt("looks_tab", tab).apply()
        recreate()
    }

    private fun showLooks(tab: Int = 0) {
        closeLooks()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(look.bg))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = "المظاهر"
            textSize = 22f
            setTextColor(col(look.text))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(button("رجوع") { leaveLooks() }, LinearLayout.LayoutParams(dp(90), dp(40)))
        page.addView(top, rowParams(dp(44)))

        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("🎨 الأشكال", "🖼 الخلفيات").forEachIndexed { index, name ->
            val choice = button(name) { showLooks(index) }
            if (index == tab) {
                choice.background = shape(col(look.accent), col(look.accent))
                choice.setTextColor(col(look.onAccent))
            }
            tabs.addView(choice, cellParams(1f, 6))
        }
        page.addView(tabs, rowParams(dp(42)))

        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(
            ScrollView(this).apply { addView(grid) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        if (tab == 0) fillLooks(grid) else fillWallpapers(grid)
        looksPage = page
        frame.addView(page)
        slideIn(page)
    }

    private fun addPairs(grid: LinearLayout, cards: List<View>, height: Int) {
        fun cell() = LinearLayout.LayoutParams(0, dp(height), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        cards.chunked(2).forEach { pair ->
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { line.addView(it, cell()) }
            if (pair.size == 1) line.addView(View(this), cell())
            grid.addView(line)
        }
    }

    // Each card wears its own colours, so it can be seen before choosing.
    private fun fillLooks(grid: LinearLayout) {
        val chosen = prefs.getInt("look", 0)
        val cards = LOOKS.mapIndexed { index, style ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    setColor(col(style.bg))
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(if (index == chosen) 4 else 1), col(if (index == chosen) style.accent else style.line))
                }
                setOnClickListener {
                    prefs.edit().putInt("look", index).apply()
                    applyAndReopen(0)
                }
            }
            pressEffect(card)
            val dots = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            listOf(style.accent, style.accent2, style.surface).forEach { color ->
                val dot = View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(col(color))
                        setStroke(dp(1), col(style.line))
                    }
                }
                dots.addView(dot, LinearLayout.LayoutParams(dp(22), dp(22)).apply { setMargins(dp(4), 0, dp(4), 0) })
            }
            card.addView(dots)
            card.addView(TextView(this).apply {
                text = if (index == chosen) "✓ ${style.name}" else style.name
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
                setTextColor(col(style.text))
            })
            card
        }
        addPairs(grid, cards, 100)
    }

    private fun fillWallpapers(grid: LinearLayout) {
        val chosen = wallKind(prefs)
        grid.addView(TextView(this).apply {
            text = "الخلفية بتظهر في شاشة الأغاني الرئيسية"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(col(look.text))
        })
        val dims = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        DIM_NAMES.forEachIndexed { index, name ->
            val choice = button("تعتيم $name") {
                prefs.edit().putInt("wall_dim", index).apply()
                showLooks(1)
            }
            if (index == prefs.getInt("wall_dim", 1)) choice.background = shape(col(look.surface), col(look.accent))
            dims.addView(choice, cellParams(1f, 6))
        }
        grid.addView(dims, rowParams(dp(40)))

        fun card(kind: Int, name: String, preview: View?, onClick: () -> Unit): View {
            val box = FrameLayout(this)
            if (preview != null) box.addView(preview)
            val title = TextView(this).apply {
                text = if (kind == chosen) "✓ $name" else name
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.parseColor("#55000000"))
            }
            box.addView(title)
            // The sheet on top takes the tap, whatever is drawn under it.
            val touch = View(this)
            if (kind == chosen) {
                touch.background = GradientDrawable().apply { setStroke(dp(4), col(look.accent)) }
            }
            touch.setOnClickListener { onClick() }
            box.addView(touch)
            return box
        }

        fun choose(kind: Int) {
            prefs.edit().putInt("wall", kind).apply()
            showLooks(1)
        }

        val cards = mutableListOf(
            card(0, "🚫 من غير خلفية", null) { choose(0) },
            card(-1, "📷 صورة من موبايلك", null) { pickPhoto() }
        )
        WALL_NAMES.forEachIndexed { index, name ->
            cards.add(card(index + 1, name, WallpaperView(this, index + 1)) { choose(index + 1) })
        }
        addPairs(grid, cards, 150)
    }

    private fun pickPhoto() {
        val pick = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(pick, 55)
        } catch (_: Exception) {
            showText("مش قادر أفتح الصور", "مفيش برنامج صور على الموبايل يفتحها.")
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != 55 || resultCode != RESULT_OK || uri == null) return
        Thread {
            val saved = saveWallpaperPhoto(this, uri)
            ui.post {
                if (saved) {
                    prefs.edit().putInt("wall", -1).putInt("wall_stamp", prefs.getInt("wall_stamp", 0) + 1).apply()
                    showLooks(1)
                } else {
                    showText("مش قادر أفتح الصورة", "جرب صورة تانية.")
                }
            }
        }.start()
    }

    private fun syncTimer() {
        if (!::timerRow.isInitialized) return
        val left = EqualizerService.sleepLeftMs()
        if (left <= 0L) {
            timerRow.visibility = View.GONE
            return
        }
        timerRow.visibility = View.VISIBLE
        val total = (left + 999L) / 1000L
        val hours = total / 3600L
        val rest = String.format(Locale.US, "%02d:%02d", (total % 3600L) / 60L, total % 60L)
        timerText.text = "⏰ باقي " + if (hours > 0L) "$hours:$rest" else rest
    }

    private fun addTime() {
        startEq(serviceIntent().putExtra(EqualizerService.EXTRA_SLEEP_ADD, 10))
        ui.postDelayed({ syncTimer() }, 200L)
    }

    private fun showSleepTimer() {
        var minutes = prefs.getInt("sleep_minutes", 30)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(4))
        }
        val label = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        fun showMinutes() {
            val h = minutes / 60
            val m = minutes % 60
            label.text = when {
                h == 0 -> "بعد $m دقيقة"
                m == 0 -> "بعد $h ساعة"
                else -> "بعد $h ساعة و $m دقيقة"
            }
        }
        // 5 minutes to 3 hours, in steps of 5.
        val bar = SeekBar(this).apply {
            max = 35
            progress = minutes / 5 - 1
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    minutes = (progress + 1) * 5
                    showMinutes()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        showMinutes()
        box.addView(label)
        box.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)))

        val group = RadioGroup(this)
        val ids = listOf("وقف الأغاني والبرنامج", "وقف الأغاني بس", "وقف البرنامج بس").map { name ->
            val choice = RadioButton(this).apply {
                id = View.generateViewId()
                text = name
                textSize = 15f
                setTextColor(Color.WHITE)
                buttonTintList = ColorStateList.valueOf(Color.WHITE)
            }
            group.addView(choice)
            choice.id
        }
        group.check(ids[prefs.getInt("sleep_mode", 0).coerceIn(0, 2)])
        box.addView(group)

        val builder = darkDialog()
            .setTitle("⏰ مؤقت النوم")
            .setView(box)
            .setPositiveButton("ابدأ") { _, _ ->
                val mode = ids.indexOf(group.checkedRadioButtonId).coerceAtLeast(0)
                prefs.edit().putInt("sleep_minutes", minutes).putInt("sleep_mode", mode).apply()
                startEq(
                    serviceIntent()
                        .putExtra(EqualizerService.EXTRA_SLEEP_MINUTES, minutes)
                        .putExtra(EqualizerService.EXTRA_SLEEP_MODE, mode)
                )
                syncPower()
                ui.postDelayed({ syncTimer() }, 200L)
            }
            .setNegativeButton("رجوع", null)
        if (EqualizerService.sleepLeftMs() > 0L) {
            builder.setNeutralButton("إلغاء المؤقت") { _, _ ->
                startEq(serviceIntent().putExtra(EqualizerService.EXTRA_SLEEP_MINUTES, 0))
                ui.postDelayed({ syncTimer() }, 200L)
            }
        }
        builder.show()?.setOnDismissListener { if (openedFor("timer")) finish() }
    }

    private fun loadGames(): MutableList<Game> {
        val list = mutableListOf<Game>()
        try {
            val arr = JSONArray(prefs.getString("games", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(Game(o.optString("pkg", ""), o.optString("preset", "مسطح"), o.optInt("bass", 50), o.optInt("boost", 0)))
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun saveGames(games: List<Game>) {
        val arr = JSONArray()
        games.forEach {
            arr.put(JSONObject().put("pkg", it.pkg).put("preset", it.preset).put("bass", it.bass).put("boost", it.boost))
        }
        prefs.edit().putString("games", arr.toString()).apply()
    }

    private fun appName(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    private fun closeGames() {
        gamesPage?.let { frame.removeView(it) }
        gamesPage = null
    }

    @Suppress("DEPRECATION", "MissingSuperCall")
    override fun onBackPressed() {
        when {
            effectsPage != null -> closeEffects()
            looksPage != null -> leaveLooks()
            gamesPage != null -> leaveGames()
            else -> super.onBackPressed()
        }
    }

    private fun showGames() {
        closeGames()
        val games = loadGames()
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(look.bg))
            setPadding(dp(12), dp(8), dp(12), dp(12))
            setOnClickListener { }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "🎮 ألعابي"
            textSize = 22f
            setTextColor(col(look.text))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(button("رجوع") { leaveGames() }, LinearLayout.LayoutParams(dp(80), dp(40)))
        page.addView(header, rowParams(LinearLayout.LayoutParams.WRAP_CONTENT))
        page.addView(button("+ إضافة لعبة") { pickApp() }, rowParams(dp(48)))

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (games.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "لسه مفيش ألعاب. دوس إضافة لعبة واختارها من موبايلك."
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(col(look.text))
            })
        }
        games.forEach { game ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = shape(col(look.surface), col(look.line), 16)
                setPadding(dp(10), dp(8), dp(10), dp(10))
            }
            card.addView(TextView(this).apply {
                text = appName(game.pkg)
                textSize = 17f
                setTextColor(col(look.text))
            })
            card.addView(TextView(this).apply {
                text = "${shownName(game.preset)}  |  بيس ${game.bass}%  |  صوت ${game.boost}%"
                textSize = 12f
                setTextColor(col(look.accent))
                setPadding(0, dp(2), 0, dp(8))
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(button("▶ جهّز والعب") { prepareGame(game) }, cellParams(2f, 8))
            row.addView(button("إعدادات") { editGame(game) }, cellParams(1f, 8))
            row.addView(button("حذف") {
                saveGames(loadGames().filter { it.pkg != game.pkg })
                showGames()
            }, cellParams(1f, 0))
            card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)))
            list.addView(card, rowParams(LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val scroll = ScrollView(this)
        scroll.addView(list)
        page.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        gamesPage = page
        frame.addView(page)
    }

    private fun pickApp() {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(main, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != packageName }
            .map { it to appName(it) }
            .sortedBy { it.second.lowercase() }
        darkDialog()
            .setTitle("اختار اللعبة")
            .setItems(apps.map { it.second }.toTypedArray()) { _, which ->
                val pkg = apps[which].first
                val games = loadGames()
                if (games.none { it.pkg == pkg }) {
                    val game = Game(pkg, activePresetName, bassStrength / 10, boostPercent)
                    games.add(game)
                    saveGames(games)
                    showGames()
                    editGame(game)
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun editGame(game: Game) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(4))
        }
        var preset = game.preset
        var bass = game.bass
        var boost = game.boost
        val presetChoice = Button(this).apply {
            text = "النمط:  ${shownName(preset)}  ▾"
            isAllCaps = false
        }
        presetChoice.setOnClickListener {
            val names = presets.map { shownName(it.name) }.toTypedArray()
            darkDialog()
                .setTitle("اختار النمط")
                .setItems(names) { _, which ->
                    preset = presets[which].name
                    presetChoice.text = "النمط:  ${shownName(preset)}  ▾"
                }
                .show()
        }
        box.addView(presetChoice)

        fun bar(label: String, start: Int, onValue: (Int) -> Unit) {
            val title = TextView(this).apply {
                text = "$label: $start%"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
            }
            val seek = SeekBar(this).apply {
                max = 100
                progress = start
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        onValue(progress)
                        title.text = "$label: $progress%"
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            box.addView(title)
            box.addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)))
        }
        bar("البيس", bass) { bass = it }
        bar("تعلية الصوت", boost) { boost = it }

        darkDialog()
            .setTitle(appName(game.pkg))
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                val games = loadGames()
                games.filter { it.pkg == game.pkg }.forEach {
                    it.preset = preset
                    it.bass = bass
                    it.boost = boost
                }
                saveGames(games)
                showGames()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun prepareGame(game: Game) {
        val memory = ActivityManager.MemoryInfo()
        (getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(memory)
        val battery = (getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val gb = 1024.0 * 1024.0 * 1024.0

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        box.addView(TextView(this).apply {
            text = "الرام الفاضية: ${String.format(Locale.US, "%.1f", memory.availMem / gb)} من " +
                "${String.format(Locale.US, "%.1f", memory.totalMem / gb)} جيجا\n" +
                "البطارية: $battery%\n\n" +
                "للتنظيف: افتح التطبيقات الأخيرة ودوس \"مسح الكل\" قبل ما تبدأ."
            textSize = 15f
            setTextColor(Color.WHITE)
        })
        val quiet = CheckBox(this).apply {
            text = "شغّل عدم الإزعاج"
            isChecked = prefs.getBoolean("game_quiet", true)
            buttonTintList = ColorStateList.valueOf(Color.WHITE)
            setTextColor(Color.WHITE)
        }
        box.addView(quiet)

        darkDialog()
            .setTitle("جاهز: ${appName(game.pkg)}")
            .setView(box)
            .setPositiveButton("ابدأ اللعبة") { _, _ ->
                prefs.edit().putBoolean("game_quiet", quiet.isChecked).apply()
                launchGame(game, quiet.isChecked)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun launchGame(game: Game, quiet: Boolean) {
        val launch = packageManager.getLaunchIntentForPackage(game.pkg)
        if (launch == null) {
            showText("مش لاقي اللعبة", "شكلها اتمسحت من الموبايل.")
            return
        }
        if (quiet) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (!manager.isNotificationPolicyAccessGranted) {
                showText("محتاج إذن مرة واحدة", "فعّل AboGad EQ في الشاشة اللي هتفتح، وارجع دوس ابدأ تاني.")
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                return
            }
            if (!prefs.contains("dnd_before")) {
                prefs.edit().putInt("dnd_before", manager.currentInterruptionFilter).apply()
            }
            manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        }

        // Use the game's own sound settings.
        presets.find { it.name == game.preset }?.let { selectPreset(it) }
        bassStrength = game.bass * 10
        boostPercent = game.boost
        setBassUi(game.bass)
        setBoostUi(game.boost)
        prefs.edit().putInt("fx_bass", bassStrength).putInt("boost_pct", boostPercent).apply()
        startEq(serviceIntent())
        syncPower()
        closeGames()
        startActivity(launch)
    }

    // Coming back to the app turns "do not disturb" back to how it was.
    private fun restoreDoNotDisturb() {
        if (!prefs.contains("dnd_before")) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.isNotificationPolicyAccessGranted) {
            manager.setInterruptionFilter(prefs.getInt("dnd_before", NotificationManager.INTERRUPTION_FILTER_ALL))
        }
        prefs.edit().remove("dnd_before").apply()
    }

    private fun sharePreset() {
        val labels = arrayOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
        val bands = sliders.bands()
        val lines = labels.indices.joinToString("\n") { "${labels[it]}Hz: ${formatDb(bands[it])}" }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "نمطي على AboGad EQ: ${shownName(activePresetName)}\n$lines")
        }
        startActivity(Intent.createChooser(send, "مشاركة"))
    }

    private fun showSaveDialog() {
        val input = EditText(this).apply {
            hint = "مثال: سماعتي"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        darkDialog()
            .setTitle("حفظ نمط جديد")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                var name = input.text.toString().trim().ifEmpty { "نمطي" }
                // Never overwrite a built-in preset or the automatic "Custom" one.
                if (name.equals("Custom", true) || name == "مخصص" || presets.any { !it.isCustom && it.name.equals(name, true) }) {
                    name = "$name (2)"
                }
                val preset = EqPreset10(name, sliders.bands().toList(), isCustom = true)
                presets.removeAll { it.isCustom && it.name.equals(name, true) }
                presets.add(0, preset)
                saveCustomPresets()
                selectPreset(preset)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun confirmDelete() {
        val name = activePresetName
        darkDialog()
            .setTitle("حذف النمط")
            .setMessage("تحذف \"$name\"؟")
            .setPositiveButton("حذف") { _, _ ->
                presets.removeAll { it.isCustom && it.name == name }
                saveCustomPresets()
                selectPreset(flat())
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun saveCustomPresets() {
        val arr = JSONArray()
        presets.filter { it.isCustom && it.name != "Custom" }.forEach { preset ->
            val bands = JSONArray()
            preset.bandsDb.forEach { bands.put(it.toDouble()) }
            arr.put(JSONObject().put("name", preset.name).put("bandsDb", bands))
        }
        prefs.edit().putString("custom_presets_json", arr.toString()).apply()
    }

    private fun readPresets(arr: JSONArray, isCustom: Boolean): List<EqPreset10> {
        val list = mutableListOf<EqPreset10>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val bandsArr = obj.optJSONArray("bandsDb") ?: continue
            val bands = List(BAND_COUNT) { bandsArr.optDouble(it, 0.0).toFloat() }
            list.add(EqPreset10(obj.optString("name", "Preset ${i + 1}"), bands, isCustom))
        }
        return list
    }

    private fun loadAllPresets(): List<EqPreset10> {
        val result = mutableListOf<EqPreset10>()

        parseBands(prefs.getString("custom_bands_csv", null))?.let {
            result.add(EqPreset10("Custom", it, isCustom = true))
        }
        try {
            prefs.getString("custom_presets_json", null)?.let { raw ->
                result.addAll(readPresets(JSONArray(raw), true).filter { !it.name.equals("Custom", true) })
            }
        } catch (_: Exception) {
        }

        return result + defaultPresets()
    }

    private fun defaultPresets() = listOf(
        EqPreset10("مسطح", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
        EqPreset10("ببجي - خطوات الأقدام", listOf(1f, 2f, 1.5f, 0f, 2.5f, 4.5f, 5.5f, 6f, 5f, 3.5f)),
        EqPreset10("ببجي - احترافي", listOf(-2f, -1f, 0f, 0.5f, 2.5f, 4.5f, 6f, 7f, 6f, 4f)),
        EqPreset10("ببجي - ضرب النار والاتجاه", listOf(-3f, -2f, -0.5f, 1f, 3f, 5f, 6.5f, 7.5f, 7f, 5.5f)),
        EqPreset10("فري فاير", listOf(0f, 0.5f, 0f, 0.5f, 2f, 4f, 6f, 6.5f, 5f, 3f)),
        EqPreset10("كول أوف ديوتي", listOf(-1f, 0f, 0f, 1f, 2f, 4.5f, 6.5f, 6f, 4.5f, 3f)),
        EqPreset10("فورتنايت", listOf(-2f, -1f, 0f, 0f, 2f, 4f, 5.5f, 7f, 6f, 4f)),
        EqPreset10("بيس - ملعب الكورة", listOf(4f, 4.5f, 5f, 4f, 2.5f, 3.5f, 4f, 3f, 2f, 1.5f)),
        EqPreset10("سباق عربيات", listOf(7f, 6f, 4.5f, 2f, 0f, 1f, 2.5f, 3.5f, 3f, 2f)),
        EqPreset10("تعليق المباريات", listOf(-2f, -1.5f, 0f, 2.5f, 5f, 6.5f, 6f, 4f, 1.5f, -1f)),
        EqPreset10("بيس قوي", listOf(7.5f, 6.5f, 5f, 3f, 1f, 0f, 0.5f, 1f, 1.5f, 1f)),
        EqPreset10("بيس عميق", listOf(9.5f, 8.5f, 5.5f, 2f, 0f, -0.5f, 0.5f, 1.5f, 2f, 1.5f)),
        EqPreset10("بيس جامد جداً", listOf(11f, 10f, 7f, 3f, 0f, 0f, 1f, 2f, 2f, 2f)),
        EqPreset10("دق العربية", listOf(10f, 9f, 6f, 1f, -1f, 0f, 1.5f, 3f, 4f, 3f)),
        EqPreset10("مهرجانات", listOf(9f, 8f, 5f, 1.5f, 0f, 2f, 3.5f, 4.5f, 5f, 4f)),
        EqPreset10("شعبي", listOf(5f, 4f, 2.5f, 1.5f, 2.5f, 3.5f, 4f, 3.5f, 3f, 2f)),
        EqPreset10("راي", listOf(6f, 5f, 2.5f, 0.5f, 1.5f, 3f, 3.5f, 4f, 4f, 3f)),
        EqPreset10("طرب", listOf(3f, 2.5f, 2f, 2.5f, 3f, 3.5f, 3f, 2f, 1.5f, 1f)),
        EqPreset10("أغاني عربي", listOf(4f, 3f, 1.5f, 0f, 1.5f, 3f, 3.5f, 3f, 3f, 2.5f)),
        EqPreset10("خليجي", listOf(5f, 4.5f, 3f, 1f, 1f, 2.5f, 3f, 2.5f, 3f, 2.5f)),
        EqPreset10("قرآن", listOf(-3f, -2f, 0f, 2f, 3.5f, 4f, 3.5f, 2f, 0f, -1f)),
        EqPreset10("أناشيد", listOf(-1f, 0f, 1f, 2f, 3.5f, 4f, 3.5f, 2.5f, 2f, 1f)),
        EqPreset10("أفلام سينما", listOf(5f, 4.5f, 3f, 1.5f, 0.5f, 0f, 0.5f, 1.5f, 2f, 1.5f)),
        EqPreset10("أفلام أكشن", listOf(8f, 7f, 4.5f, 1.5f, 1f, 2.5f, 3.5f, 4.5f, 5f, 3.5f)),
        EqPreset10("أفلام رعب", listOf(7f, 6f, 3f, 0f, -1f, 1f, 3f, 5f, 6f, 5f)),
        EqPreset10("مسلسلات - كلام واضح", listOf(-3f, -2f, -0.5f, 2f, 4.5f, 6f, 6.5f, 5f, 2.5f, 0.5f)),
        EqPreset10("يوتيوب", listOf(1f, 1f, 0.5f, 1f, 2.5f, 3.5f, 4f, 3f, 2f, 1.5f)),
        EqPreset10("بودكاست وراديو", listOf(-4f, -3f, 0f, 3f, 4f, 4.5f, 3.5f, 2f, 0f, -2f)),
        EqPreset10("مكالمات - صوت واضح", listOf(-6f, -4f, -1f, 2f, 4f, 5f, 5f, 3f, 0f, -2f)),
        EqPreset10("صوت المغني", listOf(-2f, -1.5f, 0f, 2f, 4.5f, 5.5f, 5f, 3.5f, 2f, 1f)),
        EqPreset10("روك", listOf(4.5f, 3.5f, 1.5f, -0.5f, -1f, 1f, 3f, 4.5f, 5f, 4.5f)),
        EqPreset10("ميتال", listOf(5f, 4f, 2f, -1f, -2f, 0f, 3f, 5f, 6f, 5f)),
        EqPreset10("بوب", listOf(2.5f, 3f, 2f, 1f, 2.5f, 4f, 4.5f, 4f, 3.5f, 3f)),
        EqPreset10("راب وتراب", listOf(8f, 7f, 4f, 1f, -0.5f, 1f, 2.5f, 4.5f, 5.5f, 4f)),
        EqPreset10("حفلات ودي جي", listOf(7f, 6f, 3.5f, 0f, -1.5f, 0.5f, 3f, 5f, 6f, 5.5f)),
        EqPreset10("ريمكس", listOf(8f, 6.5f, 3f, 0f, -1f, 1f, 3f, 4.5f, 6f, 6f)),
        EqPreset10("جاز", listOf(3f, 2.5f, 1.5f, 2f, 2.5f, 2f, 2.5f, 3f, 3.5f, 3f)),
        EqPreset10("كلاسيك", listOf(3.5f, 3f, 2f, 1f, 1.5f, 2f, 2.5f, 3.5f, 4.5f, 4f)),
        EqPreset10("هادي - عزف", listOf(2f, 2.5f, 2f, 1.5f, 2.5f, 3f, 3.5f, 3f, 2.5f, 2f)),
        EqPreset10("روقان", listOf(4f, 3.5f, 2.5f, 1.5f, 1f, 0.5f, -0.5f, -1.5f, -2.5f, -3.5f)),
        EqPreset10("وقت النوم", listOf(1.5f, 1f, 0.5f, 0f, 1f, 1.5f, 0.5f, -2f, -4f, -5.5f)),
        EqPreset10("بالليل", listOf(2f, 1.5f, 0.5f, 0f, 1.5f, 2f, 1f, -1f, -2.5f, -3.5f)),
        EqPreset10("صوت حاد ونقي", listOf(-2.5f, -1.5f, -0.5f, 0f, 1f, 2.5f, 4f, 5.5f, 6.5f, 7f)),
        EqPreset10("سماعة صغيرة", listOf(6f, 5f, 4f, 2f, 1f, 1f, 2f, 3f, 4f, 3f)),
        EqPreset10("سماعة الموبايل", listOf(0f, 1f, 3f, 3f, 2f, 2f, 3f, 4f, 3f, 2f)),
        EqPreset10("سماعة بلوتوث", listOf(5f, 4f, 2f, 0f, 0f, 1f, 2f, 3f, 4f, 3.5f))
    )

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }

    class EqualizerService : Service() {
        // Audio calls run on their own thread so the buttons never wait for them.
        private lateinit var audioThread: HandlerThread
        private lateinit var audio: Handler

        private var equalizer: Equalizer? = null
        private var dynamics: DynamicsProcessing? = null
        private var bassBoost: BassBoost? = null
        private var loudness: LoudnessEnhancer? = null

        private var currentBands = FloatArray(BAND_COUNT)
        private var currentBass = 500
        private var currentBoost = 0

        private val main = Handler(Looper.getMainLooper())
        private var sleepMode = 0
        private var volumeBeforeFade = -1

        private fun audioManager() = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        private fun setMusicVolume(value: Int) {
            try {
                audioManager().setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
            } catch (_: Exception) {
            }
        }

        private fun rememberOff() {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("was_on", false).apply()
        }

        private fun restoreVolume() {
            if (volumeBeforeFade >= 0) setMusicVolume(volumeBeforeFade)
            volumeBeforeFade = -1
        }

        private val sleepTick = object : Runnable {
            override fun run() {
                if (sleepEndAt == 0L) return
                val left = sleepLeftMs()
                if (left <= 0L) {
                    finishSleep()
                    return
                }
                // Lower the volume step by step during the last 10 seconds.
                if (sleepMode != 2 && left <= 10_000L) {
                    if (volumeBeforeFade < 0) {
                        volumeBeforeFade = audioManager().getStreamVolume(AudioManager.STREAM_MUSIC)
                    }
                    setMusicVolume(((volumeBeforeFade * left + 9_999L) / 10_000L).toInt())
                }
                main.postDelayed(this, 1000L)
            }
        }

        // Runs after the player has paused, so the old volume is not heard.
        private val afterPause = Runnable {
            restoreVolume()
            if (sleepMode == 0) {
                rememberOff()
                running = false
                stopSelf()
            }
        }

        private fun finishSleep() {
            sleepEndAt = 0L
            if (sleepMode == 2) {
                rememberOff()
                running = false
                stopSelf()
                return
            }
            // Taking audio focus pauses the music player.
            @Suppress("DEPRECATION")
            audioManager().requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            main.postDelayed(afterPause, 1500L)
            if (sleepMode == 1) showNotification()
        }

        private fun handleSleep(intent: Intent) {
            var left = -1L
            if (intent.hasExtra(EXTRA_SLEEP_MINUTES)) {
                left = intent.getIntExtra(EXTRA_SLEEP_MINUTES, 0) * 60_000L
                sleepMode = intent.getIntExtra(EXTRA_SLEEP_MODE, sleepMode)
            } else if (intent.hasExtra(EXTRA_SLEEP_ADD) && sleepEndAt != 0L) {
                left = sleepLeftMs() + intent.getIntExtra(EXTRA_SLEEP_ADD, 0) * 60_000L
            }
            if (left < 0L) return
            main.removeCallbacks(sleepTick)
            main.removeCallbacks(afterPause)
            restoreVolume()
            sleepEndAt = if (left > 0L) SystemClock.elapsedRealtime() + left else 0L
            if (left > 0L) main.post(sleepTick)
            showNotification()
        }

        private fun showNotification() {
            getSystemService(NotificationManager::class.java).notify(1, buildNotification())
        }

        private var ready = false
        private var receiverRegistered = false

        private val bandFreqsHz = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        // Upper edge of each of the ten bands.
        private val bandCutoffsHz = floatArrayOf(
            45f, 90f, 180f, 355f, 710f, 1400f, 2800f, 5600f, 11300f, 20000f
        )

        private val rebind = Runnable {
            releaseEffects()
            applyAll()
        }

        private val routeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                audio.removeCallbacks(rebind)
                audio.postDelayed(rebind, 700L)
            }
        }

        override fun onCreate() {
            super.onCreate()
            running = true
            startForeground(1, buildNotification())
            audioThread = HandlerThread("eq-audio")
            audioThread.start()
            audio = Handler(audioThread.looper)
            registerRouteReceiver()
        }

        private fun registerRouteReceiver() {
            try {
                val filter = IntentFilter().apply {
                    addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                    addAction(Intent.ACTION_HEADSET_PLUG)
                    addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                    addAction("android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(routeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    registerReceiver(routeReceiver, filter)
                }
                receiverRegistered = true
            } catch (_: Exception) {
                receiverRegistered = false
            }
        }

        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            if (intent?.action == ACTION_STOP) {
                rememberOff()
                running = false
                stopSelf()
                return START_NOT_STICKY
            }
            running = true
            if (intent != null) handleSleep(intent)
            val saved = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // intent is null when Android restarts the service: use the saved settings.
            val bands = intent?.getFloatArrayExtra(EXTRA_BANDS_DB)
                ?: parseBands(saved.getString("bands_csv", null))?.toFloatArray()
                ?: FloatArray(BAND_COUNT)
            val bass = if (intent != null && intent.hasExtra(EXTRA_BASS_STRENGTH)) intent.getIntExtra(EXTRA_BASS_STRENGTH, 0) else saved.getInt("fx_bass", 500)
            val boost = if (intent != null && intent.hasExtra(EXTRA_BOOST_MB)) intent.getIntExtra(EXTRA_BOOST_MB, 0) else boostMb(saved.getInt("boost_pct", 0))
            audio.post {
                currentBoost = boost
                currentBands = bands
                currentBass = bass
                applyAll()
            }
            return START_STICKY
        }

        private var bluetoothClean = false

        private fun onBluetooth(): Boolean = try {
            audioManager().getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        } catch (_: Exception) {
            false
        }

        private fun applyAll() {
            bluetoothClean = onBluetooth() &&
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("bt_clean", true)
            if (!ready) setupEffects()
            applyBands()
            applyExtras()
        }

        private fun setupEffects() {
            // Android 9+: a real ten-band equalizer. Otherwise the phone's own equalizer.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val config = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        1,
                        true, BAND_COUNT,
                        false, 0,
                        false, 0,
                        true
                    ).build()
                    dynamics = DynamicsProcessing(0, 0, config)
                } catch (_: Exception) {
                    dynamics = null
                }
            }
            if (dynamics == null) {
                try { equalizer = Equalizer(0, 0) } catch (_: Exception) {}
            }
            try { bassBoost = BassBoost(0, 0) } catch (_: Exception) {}
            try { loudness = LoudnessEnhancer(0) } catch (_: Exception) {}
            ready = true
        }

        private fun applyBands() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dynamics?.let { dp ->
                    try {
                        val eq = DynamicsProcessing.Eq(true, true, BAND_COUNT)
                        for (i in 0 until BAND_COUNT) {
                            eq.setBand(i, DynamicsProcessing.EqBand(true, bandCutoffsHz[i], currentBands[i]))
                        }
                        dp.setPreEqAllChannelsTo(eq)
                        // Over Bluetooth leave room for the raised bands, so nothing overloads.
                        var gain = currentBoost / 100f
                        if (bluetoothClean) gain -= maxOf(0f, currentBands.maxOrNull() ?: 0f) * 0.7f
                        dp.setInputGainAllChannelsTo(gain)
                        // Holds the peaks just under full volume so they do not crackle.
                        dp.setLimiterAllChannelsTo(
                            DynamicsProcessing.Limiter(
                                true, true, 0, 1f, if (bluetoothClean) 150f else 60f,
                                if (bluetoothClean) 20f else 50f, if (bluetoothClean) -3f else -1f, 0f
                            )
                        )
                        dp.enabled = true
                    } catch (_: Exception) {
                    }
                }
            }
            equalizer?.let { eq ->
                try {
                    val range = eq.bandLevelRange
                    for (i in 0 until eq.numberOfBands.toInt()) {
                        val hz = eq.getCenterFreq(i.toShort()) / 1000
                        var nearest = 0
                        for (j in bandFreqsHz.indices) {
                            if (kotlin.math.abs(hz - bandFreqsHz[j]) < kotlin.math.abs(hz - bandFreqsHz[nearest])) {
                                nearest = j
                            }
                        }
                        val level = (currentBands[nearest] * 100f).toInt()
                            .coerceIn(range[0].toInt(), range[1].toInt())
                        eq.setBandLevel(i.toShort(), level.toShort())
                    }
                    eq.enabled = true
                } catch (_: Exception) {
                }
            }
        }

        private fun applyExtras() {
            try {
                bassBoost?.let {
                    val strength = if (bluetoothClean) currentBass / 2 else currentBass
                    if (currentBass > 0 && it.strengthSupported) it.setStrength(strength.toShort())
                    it.enabled = currentBass > 0
                }
            } catch (_: Exception) {
            }
            try {
                // Only used on phones without the engine above.
                loudness?.let {
                    it.setTargetGain(currentBoost)
                    it.enabled = currentBoost > 0 && dynamics == null
                }
            } catch (_: Exception) {
            }
        }

        private fun releaseEffects() {
            try { equalizer?.release() } catch (_: Exception) {}
            try { dynamics?.release() } catch (_: Exception) {}
            try { bassBoost?.release() } catch (_: Exception) {}
            try { loudness?.release() } catch (_: Exception) {}
            equalizer = null
            dynamics = null
            bassBoost = null
            loudness = null
            ready = false
        }

        private fun buildNotification(): Notification {
            val channelId = "abogad_eq_channel"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    channelId,
                    "AboGad Equalizer",
                    NotificationManager.IMPORTANCE_LOW
                )
                getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, channelId)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }
            val open = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE
            )
            val stop = PendingIntent.getService(
                this, 1,
                Intent(this, EqualizerService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE
            )
            @Suppress("DEPRECATION")
            val stopAction = Notification.Action.Builder(android.R.drawable.ic_media_pause, "إيقاف", stop).build()
            // The notification counts down by itself.
            val left = sleepLeftMs()
            if (left > 0L) {
                builder.setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setShowWhen(true)
                    .setWhen(System.currentTimeMillis() + left)
            }
            return builder
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(stopAction)
                .setContentTitle("AboGad EQ")
                .setContentText("الإكولايزر شغال")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }

        override fun onDestroy() {
            running = false
            main.removeCallbacks(sleepTick)
            main.removeCallbacks(afterPause)
            restoreVolume()
            sleepEndAt = 0L
            if (receiverRegistered) {
                try { unregisterReceiver(routeReceiver) } catch (_: Exception) {}
                receiverRegistered = false
            }
            audio.removeCallbacksAndMessages(null)
            audio.post { releaseEffects() }
            audioThread.quitSafely()
            super.onDestroy()
        }

        override fun onBind(intent: Intent?): IBinder? = null

        companion object {
            @Volatile
            var running = false

            /** When the sleep timer ends (time since the phone started), 0 if off. */
            @Volatile
            var sleepEndAt = 0L

            fun sleepLeftMs(): Long =
                if (sleepEndAt == 0L) 0L else maxOf(0L, sleepEndAt - SystemClock.elapsedRealtime())

            const val EXTRA_SLEEP_MODE = "extra_sleep_mode"
            const val EXTRA_SLEEP_ADD = "extra_sleep_add"
            const val EXTRA_BANDS_DB = "extra_bands_db"
            const val EXTRA_BASS_STRENGTH = "extra_bass_strength"
            const val EXTRA_BOOST_MB = "extra_boost_mb"
            const val EXTRA_SLEEP_MINUTES = "extra_sleep_minutes"
            const val ACTION_STOP = "com.example.equalizer.STOP"
        }
    }
}
