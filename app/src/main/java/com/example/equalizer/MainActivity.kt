package com.example.equalizer

import android.Manifest
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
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

private const val PREFS = "abogad_eq_prefs"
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

/** All ten sliders are drawn by this one light view. */
class EqSlidersView(context: Context) : View(context) {

    private val labels = arrayOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    private val values = FloatArray(BAND_COUNT)
    private val density = resources.displayMetrics.density
    private val green = Color.parseColor("#22C55E")

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A2A2A")
        strokeWidth = 6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(trackPaint).apply { color = green }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
    }
    private val zeroPaint = Paint().apply {
        color = Color.parseColor("#555555")
        strokeWidth = density
    }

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

    override fun onDraw(canvas: Canvas) {
        val colWidth = width / BAND_COUNT.toFloat()
        val zeroY = yFor(0f)
        canvas.drawLine(0f, zeroY, width.toFloat(), zeroY, zeroPaint)
        for (i in 0 until BAND_COUNT) {
            val x = colWidth * i + colWidth / 2f
            val y = yFor(values[i])
            canvas.drawLine(x, trackTop(), x, trackBottom(), trackPaint)
            canvas.drawLine(x, zeroY, x, y, fillPaint)
            canvas.drawCircle(x, y, 11f * density, thumbPaint)
            canvas.drawText(formatDb(values[i]), x, 14f * density, textPaint)
            canvas.drawText(labels[i], x, height - 8f * density, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeBand = (event.x / (width / BAND_COUNT.toFloat())).toInt().coerceIn(0, BAND_COUNT - 1)
                parent?.requestDisallowInterceptTouchEvent(true)
                updateFromTouch(event.y)
            }
            MotionEvent.ACTION_MOVE -> updateFromTouch(event.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeBand >= 0) onDragFinished?.invoke()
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

    private val colorBlack = Color.parseColor("#000000")
    private val colorSurface = Color.parseColor("#151515")
    private val colorWhite = Color.parseColor("#FFFFFF")
    private val colorGreen = Color.parseColor("#22C55E")
    private val colorGrey = Color.parseColor("#3A3A3A")

    private lateinit var statusText: TextView
    private lateinit var powerBtn: Button
    private lateinit var presetBtn: Button
    private lateinit var deleteBtn: Button
    private lateinit var sliders: EqSlidersView

    private var presets: MutableList<EqPreset10> = mutableListOf()
    private var activePresetName: String = "مسطح"

    private var bassStrength = 500

    private var lastSendTime = 0L

    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        presets = loadAllPresets().toMutableList()
        activePresetName = prefs.getString("active_preset", null) ?: "مسطح"
        // A name saved by an older version no longer exists: show it as custom.
        if (presets.none { it.name == activePresetName }) activePresetName = "Custom"
        bassStrength = prefs.getInt("fx_bass", 500)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "AboGad EQ"
            textSize = 22f
            setTextColor(colorWhite)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        statusText = TextView(this).apply { textSize = 13f }
        header.addView(statusText)
        root.addView(header, rowParams(LinearLayout.LayoutParams.WRAP_CONTENT))

        powerBtn = button("") { togglePower() }
        powerBtn.textSize = 18f
        root.addView(powerBtn, rowParams(dp(56)))

        val bassBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colorSurface, colorGrey, 16)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val bassText = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(colorWhite)
        }
        fun showBass() {
            bassText.text = "البيس: ${bassStrength / 10}%"
        }
        val bassBar = SeekBar(this).apply {
            max = 100
            progress = bassStrength / 10
            progressTintList = ColorStateList.valueOf(colorGreen)
            thumbTintList = ColorStateList.valueOf(colorGreen)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    bassStrength = progress * 10
                    showBass()
                    sendThrottled()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    prefs.edit().putInt("fx_bass", bassStrength).apply()
                    sendIfRunning()
                }
            })
        }
        showBass()
        bassBox.addView(bassText)
        bassBox.addView(bassBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)))
        root.addView(bassBox, rowParams(LinearLayout.LayoutParams.WRAP_CONTENT))

        presetBtn = button("") { showPresetList() }
        presetBtn.textSize = 16f
        root.addView(presetBtn, rowParams(dp(48)))

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("حفظ") { showSaveDialog() }, cellParams(1f, 8))
        actions.addView(button("تصفير") { selectPreset(EqPreset10("مسطح", List(BAND_COUNT) { 0f })) }, cellParams(1f, 0))
        deleteBtn = button("حذف") { confirmDelete() }
        actions.addView(deleteBtn, cellParams(1f, 0).apply { marginStart = dp(8) })
        root.addView(actions, rowParams(dp(44)))

        sliders = EqSlidersView(this)
        sliders.background = rounded(colorSurface, colorGrey, 16)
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

        val frame = FrameLayout(this).apply {
            setBackgroundColor(colorBlack)
            fitsSystemWindows = true
        }
        frame.addView(root)
        setContentView(frame)
        syncPresetButton()
    }

    override fun onResume() {
        super.onResume()
        syncPower()
    }

    private fun rowParams(height: Int) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height).apply {
            bottomMargin = dp(10)
        }

    private fun cellParams(weight: Float, marginEndDp: Int) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            marginEnd = dp(marginEndDp)
        }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        stateListAnimator = null
        setPadding(dp(4), 0, dp(4), 0)
        background = rounded(colorSurface, colorGrey, 24)
        setTextColor(colorWhite)
        setOnClickListener { onClick() }
    }

    private fun rounded(fill: Int, stroke: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun style(btn: Button, active: Boolean) {
        btn.background = rounded(if (active) colorGreen else colorSurface, if (active) colorGreen else colorGrey, 24)
        btn.setTextColor(if (active) colorBlack else colorWhite)
    }

    private fun togglePower() {
        if (EqualizerService.running) {
            stopService(Intent(this, EqualizerService::class.java))
            EqualizerService.running = false
        } else {
            val intent = serviceIntent()
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
                else startService(intent)
                EqualizerService.running = true
            } catch (_: Exception) {
                EqualizerService.running = false
            }
        }
        syncPower()
    }

    private fun syncPower() {
        val on = EqualizerService.running
        powerBtn.text = if (on) "إيقاف" else "تشغيل"
        style(powerBtn, !on)
        statusText.text = if (on) "● شغال" else "○ واقف"
        statusText.setTextColor(if (on) colorGreen else Color.LTGRAY)
    }

    // While dragging, send at most about 16 updates a second.
    private fun sendThrottled() {
        val now = SystemClock.uptimeMillis()
        if (now - lastSendTime > 60) {
            lastSendTime = now
            sendIfRunning()
        }
    }

    private fun serviceIntent() = Intent(this, EqualizerService::class.java).apply {
        putExtra(EqualizerService.EXTRA_BANDS_DB, sliders.bands())
        putExtra(EqualizerService.EXTRA_BASS_STRENGTH, bassStrength)
    }

    private fun sendIfRunning() {
        if (!EqualizerService.running) return
        try {
            startService(serviceIntent())
        } catch (_: Exception) {
        }
    }

    private fun syncPresetButton() {
        val shown = if (activePresetName == "Custom") "مخصص" else activePresetName
        presetBtn.text = "النمط:  $shown  ▾"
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

    private fun showPresetList() {
        val names = presets.map {
            when {
                it.name == "Custom" -> "مخصص ★"
                it.isCustom -> "${it.name} ★"
                else -> it.name
            }
        }.toTypedArray()
        val checked = presets.indexOfFirst { it.name == activePresetName }
        darkDialog()
            .setTitle("اختار النمط")
            .setSingleChoiceItems(names, checked) { dialog, which ->
                selectPreset(presets[which])
                dialog.dismiss()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showSaveDialog() {
        val input = EditText(this).apply {
            hint = "مثال: سماعتي"
            setTextColor(colorWhite)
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
                selectPreset(EqPreset10("مسطح", List(BAND_COUNT) { 0f }))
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

        private var currentBands = FloatArray(BAND_COUNT)
        private var currentBass = 500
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
            val saved = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // intent is null when Android restarts the service: use the saved settings.
            val bands = intent?.getFloatArrayExtra(EXTRA_BANDS_DB)
                ?: parseBands(saved.getString("bands_csv", null))?.toFloatArray()
                ?: FloatArray(BAND_COUNT)
            val bass = intent?.getIntExtra(EXTRA_BASS_STRENGTH, 0) ?: saved.getInt("fx_bass", 500)
            audio.post {
                currentBands = bands
                currentBass = bass
                applyAll()
            }
            return START_STICKY
        }

        private fun applyAll() {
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
                        false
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
                    if (currentBass > 0 && it.strengthSupported) it.setStrength(currentBass.toShort())
                    it.enabled = currentBass > 0
                }
            } catch (_: Exception) {
            }
        }

        private fun releaseEffects() {
            try { equalizer?.release() } catch (_: Exception) {}
            try { dynamics?.release() } catch (_: Exception) {}
            try { bassBoost?.release() } catch (_: Exception) {}
            equalizer = null
            dynamics = null
            bassBoost = null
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
            return builder
                .setContentTitle("AboGad EQ")
                .setContentText("الإكولايزر شغال")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }

        override fun onDestroy() {
            running = false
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
            const val EXTRA_BANDS_DB = "extra_bands_db"
            const val EXTRA_BASS_STRENGTH = "extra_bass_strength"
        }
    }
}
