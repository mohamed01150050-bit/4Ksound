package com.example.equalizer

import android.Manifest
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

data class EqPreset10(
    val name: String,
    val bandsDb: List<Float>,
    val isCustom: Boolean = false
)

class MainActivity : AppCompatActivity() {

    private val bandLabels = listOf(
        "31Hz", "62Hz", "125Hz", "250Hz", "500Hz",
        "1kHz", "2kHz", "4kHz", "8kHz", "16kHz"
    )

    private val bgColor = Color.parseColor("#0F172A")
    private val cardColor = Color.parseColor("#1E293B")
    private val textPrimary = Color.parseColor("#F8FAFC")
    private val textSecondary = Color.parseColor("#94A3B8")
    private val accentCyan = Color.parseColor("#38BDF8")
    private val accentGreen = Color.parseColor("#22C55E")
    private val accentAmber = Color.parseColor("#F59E0B")
    private val accentRed = Color.parseColor("#EF4444")
    private val accentIndigo = Color.parseColor("#818CF8")

    private lateinit var statusText: TextView
    private lateinit var presetsLabel: TextView
    private lateinit var presetsRow: LinearLayout
    private val seekBars = mutableListOf<SeekBar>()
    private val valueTexts = mutableListOf<TextView>()
    private val presetButtons = mutableListOf<Pair<String, Button>>()

    private var activePresetName: String? = null
    private var isUpdatingSliders = false
    private var presets: MutableList<EqPreset10> = mutableListOf()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        presets = loadAllPresets().toMutableList()
        val prefs = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
        val savedBands = loadSavedBands() ?: presets.firstOrNull()?.bandsDb ?: List(10) { 0f }
        activePresetName = prefs.getString("active_preset", presets.firstOrNull()?.name)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgColor)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(42), dp(12), dp(20))
            setBackgroundColor(bgColor)
        }

        val title = TextView(this).apply {
            text = "AboGad EQ (10-Band)"
            textSize = 22f
            setTextColor(textPrimary)
        }

        statusText = TextView(this).apply {
            text = "Status: Ready"
            textSize = 12f
            setTextColor(accentCyan)
            setPadding(0, dp(2), 0, dp(8))
        }

        fun ctrlBtn(label: String, fill: Int, stroke: Int, textCol: Int, onClick: () -> Unit) =
            Button(this).apply {
                text = label
                textSize = 12f
                isAllCaps = false
                background = pillDrawable(fill, stroke)
                setTextColor(textCol)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(42)
                ).apply { bottomMargin = dp(6) }
                setOnClickListener { onClick() }
            }

        val startBtn = ctrlBtn("START SERVICE", accentGreen, accentGreen, Color.parseColor("#052E16")) {
            sendEqStateToService(startServiceFirst = true)
        }
        val saveCustomBtn = ctrlBtn("SAVE CUSTOM PRESET", cardColor, accentCyan, accentCyan) {
            showSavePresetDialog()
        }
        val resetBtn = ctrlBtn("RESET (0 dB)", cardColor, accentAmber, accentAmber) {
            val flat = List(10) { 0f }
            activePresetName = "Flat"
            prefs.edit().putString("active_preset", "Flat").apply()
            applyBandsToUi(flat)
            saveBands(flat)
            refreshPresetStyles()
            sendEqStateToService(startServiceFirst = true)
        }
        val stopBtn = ctrlBtn("STOP SERVICE", cardColor, accentRed, accentRed) {
            stopService(Intent(this@MainActivity, EqualizerService::class.java))
            statusText.text = "Status: Service stopped"
            statusText.setTextColor(accentRed)
        }

        presetsLabel = TextView(this).apply {
            text = "Presets (${presets.size})"
            textSize = 14f
            setTextColor(textPrimary)
            setPadding(0, dp(6), 0, dp(6))
        }

        presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        root.addView(title)
        root.addView(statusText)
        root.addView(startBtn)
        root.addView(saveCustomBtn)
        root.addView(resetBtn)
        root.addView(stopBtn)
        root.addView(presetsLabel)
        root.addView(presetsRow)

        for (i in bandLabels.indices) {
            val bandColor = when {
                i < 3 -> accentAmber
                i < 7 -> accentCyan
                else -> accentIndigo
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = cardDrawable(cardColor, bandColor)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val initialDb = savedBands.getOrElse(i) { 0f }
            val tv = TextView(this).apply {
                text = "${bandLabels[i]}: ${formatDb(initialDb)} dB"
                textSize = 12f
                setTextColor(textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val minusBtn = Button(this).apply {
                text = "▼"
                textSize = 11f
                setPadding(0, 0, 0, 0)
                background = pillDrawable(bgColor, bandColor)
                setTextColor(bandColor)
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(28)).apply { marginEnd = dp(6) }
                setOnClickListener { stepBand(i, -0.5f) }
            }

            val plusBtn = Button(this).apply {
                text = "▲"
                textSize = 11f
                setPadding(0, 0, 0, 0)
                background = pillDrawable(bgColor, bandColor)
                setTextColor(bandColor)
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(28))
                setOnClickListener { stepBand(i, +0.5f) }
            }

            topRow.addView(tv)
            topRow.addView(minusBtn)
            topRow.addView(plusBtn)

            val sb = SeekBar(this).apply {
                max = 240
                progress = dbToProgress(initialDb)
                progressTintList = ColorStateList.valueOf(bandColor)
                thumbTintList = ColorStateList.valueOf(textPrimary)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(24)
                ).apply { topMargin = dp(2) }
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser || isUpdatingSliders) return
                        val db = progressToDb(progress)
                        tv.text = "${bandLabels[i]}: ${formatDb(db)} dB"
                        activePresetName = "Custom"
                        refreshPresetStyles()
                        val current = currentBandsFromUi()
                        saveBands(current)
                        sendEqStateToService(startServiceFirst = false)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }

            card.addView(topRow)
            card.addView(sb)
            valueTexts.add(tv)
            seekBars.add(sb)
            root.addView(card)
        }

        rebuildPresetButtons()
        scroll.addView(root)
        setContentView(scroll)
    }

    private fun stepBand(index: Int, deltaDb: Float) {
        val currentDb = progressToDb(seekBars[index].progress)
        val nextDb = (currentDb + deltaDb).coerceIn(-12f, 12f)
        isUpdatingSliders = true
        seekBars[index].progress = dbToProgress(nextDb)
        valueTexts[index].text = "${bandLabels[index]}: ${formatDb(nextDb)} dB"
        isUpdatingSliders = false

        activePresetName = "Custom"
        refreshPresetStyles()
        val current = currentBandsFromUi()
        saveBands(current)
        sendEqStateToService(startServiceFirst = false)
    }

    private fun showSavePresetDialog() {
        val input = EditText(this).apply {
            hint = "مثال: سماعتي - رومات"
            setTextColor(textPrimary)
            setHintTextColor(textSecondary)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        AlertDialog.Builder(this)
            .setTitle("حفظ بروفيل جديد")
            .setMessage("اكتب الاسم اللي تحبه للإعدادات الحالية:")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "My EQ" }
                val bands = currentBandsFromUi().toList()
                val existingIndex = presets.indexOfFirst { it.name.equals(name, ignoreCase = true) }
                val newPreset = EqPreset10(name, bands, isCustom = true)
                if (existingIndex >= 0) {
                    presets[existingIndex] = newPreset
                } else {
                    presets.add(0, newPreset)
                }
                saveCustomPresets(presets.filter { it.isCustom })
                activePresetName = name
                getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
                    .edit().putString("active_preset", name).apply()
                saveBands(bands)
                rebuildPresetButtons()
                sendEqStateToService(startServiceFirst = true)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun rebuildPresetButtons() {
        presetsRow.removeAllViews()
        presetButtons.clear()
        presetsLabel.text = "Presets (${presets.size})"

        var currentRow: LinearLayout? = null

        presets.forEachIndexed { index, preset ->
            if (index % 2 == 0) {
                currentRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }
                presetsRow.addView(currentRow)
            }

            val btn = Button(this).apply {
                text = if (preset.isCustom) "${preset.name} ★" else preset.name
                isAllCaps = false
                textSize = 12f
                maxLines = 1
                setPadding(dp(8), dp(4), dp(8), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    dp(38),
                    1f
                ).apply {
                    if (index % 2 == 0) marginEnd = dp(6)
                }
                setOnClickListener {
                    activePresetName = preset.name
                    getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
                        .edit().putString("active_preset", preset.name).apply()
                    applyBandsToUi(preset.bandsDb)
                    saveBands(preset.bandsDb)
                    refreshPresetStyles()
                    sendEqStateToService(startServiceFirst = true)
                }
                if (preset.isCustom) {
                    setOnLongClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("حذف البروفيل")
                            .setMessage("تحذف \"${preset.name}\"؟")
                            .setPositiveButton("حذف") { _, _ ->
                                presets.removeAll { it.isCustom && it.name == preset.name }
                                saveCustomPresets(presets.filter { it.isCustom })
                                if (activePresetName == preset.name) {
                                    activePresetName = presets.firstOrNull()?.name
                                }
                                rebuildPresetButtons()
                            }
                            .setNegativeButton("إلغاء", null)
                            .show()
                        true
                    }
                }
            }
            presetButtons.add(preset.name to btn)
            currentRow?.addView(btn)
        }
        refreshPresetStyles()
    }

    private fun refreshPresetStyles() {
        presetButtons.forEach { (name, btn) ->
            val selected = name == activePresetName
            if (selected) {
                btn.background = pillDrawable(accentCyan, accentCyan)
                btn.setTextColor(Color.parseColor("#082F49"))
            } else {
                btn.background = pillDrawable(cardColor, Color.parseColor("#334155"))
                btn.setTextColor(textSecondary)
            }
        }
    }

    private fun pillDrawable(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = 999f
        setStroke(dp(1), stroke)
    }

    private fun cardDrawable(fill: Int, accent: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(14).toFloat()
        setStroke(dp(1), Color.argb(90, Color.red(accent), Color.green(accent), Color.blue(accent)))
    }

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

    private fun currentBandsFromUi(): FloatArray =
        FloatArray(bandLabels.size) { i -> progressToDb(seekBars[i].progress) }

    private fun applyBandsToUi(bands: List<Float>) {
        isUpdatingSliders = true
        for (i in bandLabels.indices) {
            val db = bands.getOrElse(i) { 0f }.coerceIn(-12f, 12f)
            seekBars[i].progress = dbToProgress(db)
            valueTexts[i].text = "${bandLabels[i]}: ${formatDb(db)} dB"
        }
        isUpdatingSliders = false
    }

    private fun sendEqStateToService(startServiceFirst: Boolean) {
        val bands = currentBandsFromUi()
        val intent = Intent(this, EqualizerService::class.java).apply {
            action = EqualizerService.ACTION_APPLY_EQ
            putExtra(EqualizerService.EXTRA_BANDS_DB, bands)
        }

        if (startServiceFirst) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            statusText.text = "Status: Applied (${activePresetName ?: "Custom"})"
            statusText.setTextColor(accentGreen)
        } else {
            try {
                startService(intent)
                statusText.text = "Status: Updated (Custom)"
                statusText.setTextColor(accentCyan)
            } catch (_: Exception) {
                statusText.text = "Status: Start service first"
                statusText.setTextColor(accentAmber)
            }
        }
    }

    private fun saveBands(bands: List<Float>) {
        getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .edit().putString("bands_csv", bands.joinToString(",") { formatDb(it) }).apply()
    }

    private fun saveBands(bands: FloatArray) = saveBands(bands.toList())

    private fun loadSavedBands(): List<Float>? {
        val csv = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .getString("bands_csv", null) ?: return null
        val parts = csv.split(",")
        if (parts.size != bandLabels.size) return null
        return parts.mapNotNull { it.toFloatOrNull() }.takeIf { it.size == bandLabels.size }
    }

    private fun saveCustomPresets(customs: List<EqPreset10>) {
        val arr = JSONArray()
        customs.forEach { preset ->
            val obj = JSONObject().apply {
                put("name", preset.name)
                put("bandsDb", JSONArray(preset.bandsDb))
            }
            arr.put(obj)
        }
        getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .edit().putString("custom_presets_json", arr.toString()).apply()
    }

    private fun loadCustomPresets(): List<EqPreset10> {
        val raw = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .getString("custom_presets_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<EqPreset10>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name", "Custom ${i + 1}")
                val bandsArr = obj.optJSONArray("bandsDb") ?: continue
                val bands = List(bandLabels.size) { idx -> bandsArr.optDouble(idx, 0.0).toFloat() }
                list.add(EqPreset10(name, bands, isCustom = true))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadAllPresets(): List<EqPreset10> {
        val base = try {
            val raw = assets.open("eq_presets.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).getJSONArray("presets")
            val list = mutableListOf<EqPreset10>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name", "Preset ${i + 1}")
                val bandsArr = obj.optJSONArray("bandsDb")
                val bands = if (bandsArr != null && bandsArr.length() == bandLabels.size) {
                    List(bandLabels.size) { idx -> bandsArr.optDouble(idx, 0.0).toFloat() }
                } else {
                    List(bandLabels.size) { 0f }
                }
                list.add(EqPreset10(name, bands, isCustom = false))
            }
            if (list.isEmpty()) defaultPresets() else list
        } catch (_: Exception) {
            defaultPresets()
        }
        return loadCustomPresets() + base
    }

    private fun defaultPresets() = listOf(
        EqPreset10("Flat", List(10) { 0f }),
        EqPreset10("PUBG Footsteps", listOf(1f, 2f, 1.5f, 0f, 2.5f, 4.5f, 5.5f, 6f, 5f, 3.5f)),
        EqPreset10("Cinema Warm", listOf(5f, 4.5f, 3f, 1.5f, 0.5f, 0f, 0.5f, 1.5f, 2f, 1.5f)),
        EqPreset10("Bass Boost", listOf(7.5f, 6.5f, 5f, 3f, 1f, 0f, 0.5f, 1f, 1.5f, 1f)),
        EqPreset10("Vocal Clarity", listOf(-2f, -1.5f, 0f, 2f, 4.5f, 5.5f, 5f, 3.5f, 2f, 1f)),
        EqPreset10("Rock", listOf(4.5f, 3.5f, 1.5f, -0.5f, -1f, 1f, 3f, 4.5f, 5f, 4.5f)),
        EqPreset10("Night Mode", listOf(2f, 1.5f, 0.5f, 0f, 1.5f, 2f, 1f, -1f, -2.5f, -3.5f)),
        EqPreset10("Treble Crisp", listOf(-2.5f, -1.5f, -0.5f, 0f, 1f, 2.5f, 4f, 5.5f, 6.5f, 7f))
    )

    private fun dbToProgress(db: Float): Int = ((db.coerceIn(-12f, 12f) + 12f) * 10f).toInt()
    private fun progressToDb(progress: Int): Float = (progress / 10f) - 12f
    private fun formatDb(db: Float): String = String.format("%.1f", db)

    class EqualizerService : Service() {
        private var equalizer: Equalizer? = null
        private var dynamics: DynamicsProcessing? = null
        private var currentBands = FloatArray(10) { 0f }

        private val bandFreqsHz = intArrayOf(
            31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000
        )

        override fun onCreate() {
            super.onCreate()
            startForeground(1, buildNotification())
            setupAudioEffects()
        }

        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            val bands = intent?.getFloatArrayExtra(EXTRA_BANDS_DB)
            if (bands != null && bands.size == bandFreqsHz.size) {
                currentBands = bands
                applyEqBands(currentBands)
            }
            return START_STICKY
        }

        private fun setupAudioEffects() {
            try {
                equalizer = Equalizer(0, 0).apply { enabled = true }
            } catch (_: Exception) {
                equalizer = null
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val config = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        1,
                        true, 3,
                        true, 3,
                        true, 3,
                        false
                    ).build()
                    dynamics = DynamicsProcessing(0, 0, config).apply { enabled = true }
                } catch (_: Exception) {
                    dynamics = null
                }
            }
        }

        private fun applyEqBands(bandsDb: FloatArray) {
            val eq = equalizer ?: return
            try {
                val hwBands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val minLevel = range[0].toInt()
                val maxLevel = range[1].toInt()

                for (i in 0 until hwBands) {
                    val hwFreqHz = eq.getCenterFreq(i.toShort()) / 1000
                    var nearestIdx = 0
                    var bestDiff = Int.MAX_VALUE
                    for (j in bandFreqsHz.indices) {
                        val diff = kotlin.math.abs(hwFreqHz - bandFreqsHz[j])
                        if (diff < bestDiff) {
                            bestDiff = diff
                            nearestIdx = j
                        }
                    }
                    val targetDb = bandsDb[nearestIdx]
                    val levelMb = (targetDb * 100f).toInt().coerceIn(minLevel, maxLevel)
                    eq.setBandLevel(i.toShort(), levelMb.toShort())
                }
                eq.enabled = true
            } catch (_: Exception) {
            }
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
                .setContentTitle("AboGad EQ Active")
                .setContentText("10-band audio equalizer running")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build()
        }

        override fun onDestroy() {
            equalizer?.release()
            dynamics?.release()
            super.onDestroy()
        }

        override fun onBind(intent: Intent?): IBinder? = null

        companion object {
            const val ACTION_APPLY_EQ = "com.example.equalizer.APPLY_EQ"
            const val EXTRA_BANDS_DB = "extra_bands_db"
        }
    }
}
