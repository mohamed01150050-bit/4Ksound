package com.example.equalizer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.widget.Button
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

    private lateinit var statusText: TextView
    private val seekBars = mutableListOf<SeekBar>()
    private val valueTexts = mutableListOf<TextView>()
    private var isUpdatingSliders = false
    private var presets: List<EqPreset10> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        presets = loadPresets()
        val savedBands = loadSavedBands() ?: presets.firstOrNull()?.bandsDb ?: List(10) { 0f }

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 80, 40, 64)
        }

        val title = TextView(this).apply {
            text = "AboGad EQ (10-Band)"
            textSize = 26f
        }

        statusText = TextView(this).apply {
            text = "Status: Ready"
            setPadding(0, 12, 0, 20)
        }

        val startBtn = Button(this).apply {
            text = "Start Equalizer Service"
            setOnClickListener { sendEqStateToService(startServiceFirst = true) }
        }

        val stopBtn = Button(this).apply {
            text = "Stop Service"
            setOnClickListener {
                stopService(Intent(this@MainActivity, EqualizerService::class.java))
                statusText.text = "Status: Service stopped"
            }
        }

        val presetsLabel = TextView(this).apply {
            text = "Presets"
            textSize = 18f
            setPadding(0, 28, 0, 10)
        }

        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        presets.forEach { preset ->
            val btn = Button(this).apply {
                text = preset.name
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply { marginEnd = 8 }
                setOnClickListener {
                    applyBandsToUi(preset.bandsDb)
                    saveBands(preset.bandsDb)
                    sendEqStateToService(startServiceFirst = true)
                }
            }
            presetsRow.addView(btn)
        }

        root.addView(title)
        root.addView(statusText)
        root.addView(startBtn)
        root.addView(stopBtn)
        root.addView(presetsLabel)
        root.addView(presetsRow)

        for (i in bandLabels.indices) {
            val initialDb = savedBands.getOrElse(i) { 0f }
            val tv = TextView(this).apply {
                text = "${bandLabels[i]}: ${formatDb(initialDb)} dB"
                setPadding(0, 20, 0, 4)
            }
            val sb = SeekBar(this).apply {
                max = 240 // -12.0 dB to +12.0 dB
                progress = dbToProgress(initialDb)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser || isUpdatingSliders) return
                        val db = progressToDb(progress)
                        tv.text = "${bandLabels[i]}: ${formatDb(db)} dB"
                        val current = currentBandsFromUi()
                        saveBands(current)
                        sendEqStateToService(startServiceFirst = false)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            valueTexts.add(tv)
            seekBars.add(sb)
            root.addView(tv)
            root.addView(sb)
        }

        scroll.addView(root)
        setContentView(scroll)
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

    private fun currentBandsFromUi(): FloatArray {
        return FloatArray(bandLabels.size) { i -> progressToDb(seekBars[i].progress) }
    }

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
            statusText.text = "Status: Applied (10 bands)"
        } else {
            try {
                startService(intent)
                statusText.text = "Status: Updated (10 bands)"
            } catch (_: Exception) {
                statusText.text = "Status: Start service first"
            }
        }
    }

    private fun saveBands(bands: List<Float>) {
        val prefs = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("bands_csv", bands.joinToString(",") { formatDb(it) }).apply()
    }

    private fun saveBands(bands: FloatArray) {
        saveBands(bands.toList())
    }

    private fun loadSavedBands(): List<Float>? {
        val prefs = getSharedPreferences("abogad_eq_prefs", Context.MODE_PRIVATE)
        val csv = prefs.getString("bands_csv", null) ?: return null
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
                    val b = obj.optDouble("bassDb", 0.0).toFloat()
                    val m = obj.optDouble("midDb", 0.0).toFloat()
                    val t = obj.optDouble("trebleDb", 0.0).toFloat()
                    listOf(b, b, b, b, m, m, m, t, t, t)
                }
                list.add(EqPreset10(name, bands))
            }
            if (list.isEmpty()) defaultPresets() else list
        } catch (_: Exception) {
            defaultPresets()
        }
    }

    private fun defaultPresets() = listOf(
        EqPreset10("PUBG Footsteps", listOf(1f, 2f, 1.5f, 0f, 2.5f, 4.5f, 5.5f, 6f, 5f, 3.5f)),
        EqPreset10("Cinema Warm", listOf(5f, 4.5f, 3f, 1.5f, 0.5f, 0f, 0.5f, 1.5f, 2f, 1.5f)),
        EqPreset10("Flat", List(10) { 0f })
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
                val manager = getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(channel)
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
