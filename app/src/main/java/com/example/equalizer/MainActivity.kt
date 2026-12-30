package com.example.equalizer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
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

data class EqPreset(
    val name: String,
    val bassDb: Float,
    val midDb: Float,
    val trebleDb: Float
)

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var bassValueText: TextView
    private lateinit var midValueText: TextView
    private lateinit var trebleValueText: TextView
    private lateinit var bassSeek: SeekBar
    private lateinit var midSeek: SeekBar
    private lateinit var trebleSeek: SeekBar

    private var isUpdatingSliders = false
    private var presets: List<EqPreset> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()

        presets = loadPresets()

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 80, 40, 64)
        }

        val title = TextView(this).apply {
            text = "AboGad EQ"
            textSize = 26f
        }

        statusText = TextView(this).apply {
            text = "Status: Ready (service stopped)"
            setPadding(0, 12, 0, 24)
        }

        val startBtn = Button(this).apply {
            text = "Start Equalizer Service"
            setOnClickListener {
                sendEqStateToService(startServiceFirst = true)
            }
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
            setPadding(0, 32, 0, 12)
        }

        val presetsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        presets.forEach { preset ->
            val btn = Button(this).apply {
                text = preset.name
                val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = 8
                }
                layoutParams = params
                setOnClickListener {
                    applyPresetToUi(preset)
                    sendEqStateToService(startServiceFirst = true)
                }
            }
            presetsRow.addView(btn)
        }

        bassValueText = TextView(this).apply {
            text = "Bass: 0.0 dB"
            setPadding(0, 32, 0, 6)
        }
        bassSeek = createDbSeekBar(0f) { db ->
            bassValueText.text = "Bass: ${formatDb(db)} dB"
            if (!isUpdatingSliders) sendEqStateToService(startServiceFirst = false)
        }

        midValueText = TextView(this).apply {
            text = "Mid: 0.0 dB"
            setPadding(0, 20, 0, 6)
        }
        midSeek = createDbSeekBar(0f) { db ->
            midValueText.text = "Mid: ${formatDb(db)} dB"
            if (!isUpdatingSliders) sendEqStateToService(startServiceFirst = false)
        }

        trebleValueText = TextView(this).apply {
            text = "Treble: 0.0 dB"
            setPadding(0, 20, 0, 6)
        }
        trebleSeek = createDbSeekBar(0f) { db ->
            trebleValueText.text = "Treble: ${formatDb(db)} dB"
            if (!isUpdatingSliders) sendEqStateToService(startServiceFirst = false)
        }

        root.addView(title)
        root.addView(statusText)
        root.addView(startBtn)
        root.addView(stopBtn)
        root.addView(presetsLabel)
        root.addView(presetsRow)
        root.addView(bassValueText)
        root.addView(bassSeek)
        root.addView(midValueText)
        root.addView(midSeek)
        root.addView(trebleValueText)
        root.addView(trebleSeek)

        scroll.addView(root)
        setContentView(scroll)

        presets.firstOrNull()?.let { applyPresetToUi(it) }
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

    private fun createDbSeekBar(initialDb: Float, onChanged: (Float) -> Unit): SeekBar {
        return SeekBar(this).apply {
            max = 240 // -12.0 dB to +12.0 dB in 0.1 dB steps
            progress = dbToProgress(initialDb)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        onChanged(progressToDb(progress))
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
    }

    private fun applyPresetToUi(preset: EqPreset) {
        isUpdatingSliders = true
        bassSeek.progress = dbToProgress(preset.bassDb)
        midSeek.progress = dbToProgress(preset.midDb)
        trebleSeek.progress = dbToProgress(preset.trebleDb)
        bassValueText.text = "Bass: ${formatDb(preset.bassDb)} dB"
        midValueText.text = "Mid: ${formatDb(preset.midDb)} dB"
        trebleValueText.text = "Treble: ${formatDb(preset.trebleDb)} dB"
        isUpdatingSliders = false
    }

    private fun sendEqStateToService(startServiceFirst: Boolean) {
        val bassDb = progressToDb(bassSeek.progress)
        val midDb = progressToDb(midSeek.progress)
        val trebleDb = progressToDb(trebleSeek.progress)

        val intent = Intent(this, EqualizerService::class.java).apply {
            action = EqualizerService.ACTION_APPLY_EQ
            putExtra(EqualizerService.EXTRA_BASS_DB, bassDb)
            putExtra(EqualizerService.EXTRA_MID_DB, midDb)
            putExtra(EqualizerService.EXTRA_TREBLE_DB, trebleDb)
        }

        if (startServiceFirst) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            statusText.text = "Status: Applied (B:${formatDb(bassDb)} M:${formatDb(midDb)} T:${formatDb(trebleDb)})"
        } else {
            try {
                startService(intent)
                statusText.text = "Status: Updated (B:${formatDb(bassDb)} M:${formatDb(midDb)} T:${formatDb(trebleDb)})"
            } catch (_: Exception) {
                statusText.text = "Status: Start service first"
            }
        }
    }

    private fun loadPresets(): List<EqPreset> {
        return try {
            val raw = assets.open("eq_presets.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).getJSONArray("presets")
            val list = mutableListOf<EqPreset>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    EqPreset(
                        name = obj.optString("name", "Preset ${i + 1}"),
                        bassDb = obj.optDouble("bassDb", 0.0).toFloat(),
                        midDb = obj.optDouble("midDb", 0.0).toFloat(),
                        trebleDb = obj.optDouble("trebleDb", 0.0).toFloat()
                    )
                )
            }
            if (list.isEmpty()) defaultPresets() else list
        } catch (_: Exception) {
            defaultPresets()
        }
    }

    private fun defaultPresets() = listOf(
        EqPreset("PUBG Footsteps", 2.0f, 4.5f, 6.0f),
        EqPreset("Cinema Warm", 5.0f, 1.0f, 2.5f),
        EqPreset("Flat", 0.0f, 0.0f, 0.0f)
    )

    private fun dbToProgress(db: Float): Int = ((db.coerceIn(-12f, 12f) + 12f) * 10f).toInt()
    private fun progressToDb(progress: Int): Float = (progress / 10f) - 12f
    private fun formatDb(db: Float): String = String.format("%.1f", db)

    class EqualizerService : Service() {
        private var equalizer: Equalizer? = null
        private var dynamics: DynamicsProcessing? = null

        private var currentBassDb = 0f
        private var currentMidDb = 0f
        private var currentTrebleDb = 0f

        override fun onCreate() {
            super.onCreate()
            startForeground(1, buildNotification())
            setupAudioEffects()
        }

        override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            if (intent != null) {
                currentBassDb = intent.getFloatExtra(EXTRA_BASS_DB, currentBassDb)
                currentMidDb = intent.getFloatExtra(EXTRA_MID_DB, currentMidDb)
                currentTrebleDb = intent.getFloatExtra(EXTRA_TREBLE_DB, currentTrebleDb)
                applyEqBands(currentBassDb, currentMidDb, currentTrebleDb)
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

        private fun applyEqBands(bassDb: Float, midDb: Float, trebleDb: Float) {
            val eq = equalizer ?: return
            try {
                val bands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val minLevel = range[0].toInt()
                val maxLevel = range[1].toInt()

                for (i in 0 until bands) {
                    val freqHz = eq.getCenterFreq(i.toShort()) / 1000
                    val targetDb = when {
                        freqHz < 250 -> bassDb
                        freqHz < 2500 -> midDb
                        else -> trebleDb
                    }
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
                .setContentText("Audio equalizer running in background")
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
            const val EXTRA_BASS_DB = "extra_bass_db"
            const val EXTRA_MID_DB = "extra_mid_db"
            const val EXTRA_TREBLE_DB = "extra_treble_db"
        }
    }
}
