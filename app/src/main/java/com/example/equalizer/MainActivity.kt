package com.example.equalizer

import android.Manifest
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
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

data class EqPreset10(
    val name: String,
    val bandsDb: List<Float>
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
    private val seekBars = mutableListOf<SeekBar>()
    private val valueTexts = mutableListOf<TextView>()
    private val presetButtons = mutableListOf<Pair<String, Button>>()
    private var activePresetName: String? = null
    private var isUpdatingSliders = false
    private var presets: List<EqPreset10> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        presets = loadPresets()
        val savedBands = loadSavedBands() ?: presets.firstOrNull()?.bandsDb ?: List(10) { 0f }
        activePresetName = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
            .getString("active_preset", presets.firstOrNull()?.name)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgColor)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 72, 36, 64)
            setBackgroundColor(bgColor)
        }

        val title = TextView(this).apply {
            text = "AboGad EQ (10-Band)"
            textSize = 26f
            setTextColor(textPrimary)
        }

        statusText = TextView(this).apply {
            text = "Status: Ready"
            textSize = 14f
            setTextColor(accentCyan)
            setPadding(0, 10, 0, 22)
        }

        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val startBtn = Button(this).apply {
            text = "Start Service"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 10
            }
            background = pillDrawable(accentGreen, accentGreen)
            setTextColor(Color.parseColor("#052E16"))
            setOnClickListener { sendEqStateToService(startServiceFirst = true) }
        }

        val stopBtn = Button(this).apply {
            text = "Stop"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.65f)
            background = pillDrawable(cardColor, accentRed)
            setTextColor(accentRed)
            setOnClickListener {
                stopService(Intent(this@MainActivity, EqualizerService::class.java))
                statusText.text = "Status: Service stopped"
                statusText.setTextColor(accentRed)
            }
        }

        controlsRow.addView(startBtn)
        controlsRow.addView(stopBtn)

        val presetsLabel = TextView(this).apply {
            text = "Presets (${presets.size})"
            textSize = 18f
            setTextColor(textPrimary)
            setPadding(0, 28, 0, 12)
        }

        val presetsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        presets.forEach { preset ->
            val btn = Button(this).apply {
                text = preset.name
                isAllCaps = false
                setPadding(36, 18, 36, 18)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 12 }
                setOnClickListener {
                    activePresetName = preset.name
                    getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
                        .edit().putString("active_preset", preset.name).apply()
                    applyBandsToUi(preset.bandsDb)
                    saveBands(preset.bandsDb)
                    refreshPresetStyles()
                    sendEqStateToService(startServiceFirst = true)
                }
            }
            presetButtons.add(preset.name to btn)
            presetsRow.addView(btn)
        }
        presetsScroll.addView(presetsRow)
        refreshPresetStyles()

        root.addView(title)
        root.addView(statusText)
        root.addView(controlsRow)
        root.addView(presetsLabel)
        root.addView(presetsScroll)

        for (i in bandLabels.indices) {
            val bandColor = when {
                i < 3 -> accentAmber
                i < 7 -> accentCyan
                else -> accentIndigo
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 18, 24, 18)
                background = cardDrawable(cardColor, bandColor)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 14 }
            }

            val initialDb = savedBands.getOrElse(i) { 0f }
            val tv = TextView(this).apply {
                text = "${bandLabels[i]}: ${formatDb(initialDb)} dB"
                textSize = 14f
                setTextColor(textPrimary)
            }

            val sb = SeekBar(this).apply {
                max = 240
                progress = dbToProgress(initialDb)
                progressTintList = ColorStateList.valueOf(bandColor)
                thumbTintList = ColorStateList.valueOf(textPrimary)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 8 }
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

            card.addView(tv)
            card.addView(sb)
            valueTexts.add(tv)
            seekBars.add(sb)
            root.addView(card)
        }

        scroll.addView(root)
        setContentView(scroll)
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
        setStroke(2, stroke)
    }

    private fun cardDrawable(fill: Int, accent: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = 28f
        setStroke(2, Color.argb(90, Color.red(accent), Color.green(accent), Color.blue(accent)))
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

    private fun loadPresets(): List<EqPreset10> {
        return try {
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
                list.add(EqPreset10(name, bands))
            }
            if (list.isEmpty()) defaultPresets() else list
        } catch (_: Exception) {
            defaultPresets()
        }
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
